package com.nforceone.sync.project;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.dto.AllocationDto;
import com.nforceone.sync.project.dto.CreateAllocationRequest;
import com.nforceone.sync.project.dto.EmployeeRefDto;
import com.nforceone.sync.project.dto.UpdateAllocationRequest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.nforceone.sync.statusreport.PocAutoClearer;
import com.nforceone.sync.statusreport.PocChangeReason;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@Transactional
public class AllocationService {

    /** UI convention throughout the app, so a message quotes dates the way the PM sees them. */
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** No row to exclude from the overlap check — a create has no id of its own yet. */
    private static final long NOTHING_TO_EXCLUDE = -1L;

    private final AllocationRepository allocationRepository;
    private final ProjectRepository projectRepository;
    private final AppUserRepository appUserRepository;
    private final PmScopeService pmScopeService;
    private final PocAutoClearer pocAutoClearer;

    @PersistenceContext
    private EntityManager entityManager;

    public AllocationService(AllocationRepository allocationRepository,
                             ProjectRepository projectRepository,
                             AppUserRepository appUserRepository,
                             PmScopeService pmScopeService,
                             PocAutoClearer pocAutoClearer) {
        this.allocationRepository = allocationRepository;
        this.projectRepository = projectRepository;
        this.appUserRepository = appUserRepository;
        this.pmScopeService = pmScopeService;
        this.pocAutoClearer = pocAutoClearer;
    }

    @Transactional(readOnly = true)
    public List<AllocationDto> listAll(Long projectId) {
        return listAll(projectId, null);
    }

    /**
     * {@code teamLeadId} is a Super Admin-only read override (Super Admin Reportee Views
     * enhancement) — narrows the list to allocations on projects this specific Team Lead leads
     * (Project.lead), for the "Team Lead Views → Resource Allocation" reportee page. Ignored
     * whenever {@code projectId} is also given (that filter already narrows it further). With no
     * filter at all, {@link #listAll(Long)} already returns every allocation org-wide to any PM
     * or Super Admin caller today, so adding this narrower filter option introduces no new data
     * exposure — it only lets the caller see LESS than the existing unfiltered default.
     */
    @Transactional(readOnly = true)
    public List<AllocationDto> listAll(Long projectId, Long teamLeadId) {
        List<Allocation> allocations;
        if (projectId != null) {
            allocations = allocationRepository.findByProjectIdWithRefs(projectId);
        } else if (teamLeadId != null) {
            allocations = allocationRepository.findByProjectLeadIdWithRefs(teamLeadId);
        } else {
            allocations = allocationRepository.findAllWithRefsOrderByEffectiveFromDesc();
        }
        return allocations.stream()
                .map(AllocationDto::from)
                .toList();
    }

    /**
     * Caller-scoped read of allocations. ADMIN / SUPERADMIN get the unscoped org-wide behaviour of
     * {@link #listAll(Long, Long)}; anyone else is a project manager (by role or assignment) and sees only
     * allocations on projects he is PM of — a project outside his portfolio is a 403 even when asked for by
     * id, and with no project given he gets his own projects' allocations rather than the whole org.
     */
    @Transactional(readOnly = true)
    public List<AllocationDto> listAllAs(String actingEmail, Long projectId, Long teamLeadId) {
        AppUser actor = appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));
        if (actor.getRole() == AppUser.Role.ADMIN || actor.getRole() == AppUser.Role.SUPERADMIN) {
            return listAll(projectId, teamLeadId);
        }
        pmScopeService.requirePmScope(actor);
        if (projectId != null) {
            pmScopeService.requireProjectInScope(actor, projectId);
            return listAll(projectId, null);
        }
        return pmScopeService.scopedProjects(actor).stream()
                .flatMap(p -> allocationRepository.findByProjectIdWithRefs(p.getId()).stream())
                .map(AllocationDto::from)
                .toList();
    }

    /** Any active user may be allocated to a project. */
    @Transactional(readOnly = true)
    public List<EmployeeRefDto> listAssignableEmployees() {
        return appUserRepository
                .findByStatusAndDeletedAtIsNullOrderByFullNameAsc(AppUser.Status.ACTIVE)
                .stream()
                .map(EmployeeRefDto::from)
                .toList();
    }

    /** Assigns one employee to one project for a date range. */
    public AllocationDto create(CreateAllocationRequest req) {
        AppUser employee = appUserRepository.findById(req.employeeId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found"));
        Project project = projectRepository.findById(req.projectId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));

        requireProjectActive(project);
        requirePctValid(req.allocationPct());
        requireDateOrder(req.effectiveFrom(), req.effectiveTo());
        requireNotBeforeProjectStart(project, req.effectiveFrom());
        requireNotBeforeJoiningDate(employee, req.effectiveFrom());
        // Serializes create/update for this employee for the rest of the transaction, so two
        // concurrent requests can never both read the same "current total" and both pass the
        // capacity check below — see requireWithinCapacity's javadoc.
        lockEmployeeAllocations(employee.getId());
        requireNoOverlap(employee, project, req.effectiveFrom(), req.effectiveTo(), NOTHING_TO_EXCLUDE);
        requireWithinCapacity(employee, req.effectiveFrom(), req.effectiveTo(),
                req.allocationPct(), NOTHING_TO_EXCLUDE);

        Allocation allocation = new Allocation();
        allocation.setEmployee(employee);
        allocation.setProject(project);
        allocation.setEffectiveFrom(req.effectiveFrom());
        allocation.setEffectiveTo(req.effectiveTo());
        allocation.setAllocationPct(req.allocationPct());
        allocation.setCreatedAt(OffsetDateTime.now());

        return AllocationDto.from(saveGuarded(allocation));
    }

    /**
     * Edits an allocation in place — always the same row, whatever changes. The employee is never
     * reassigned. The project changes only when the request carries a different {@code projectId}, and
     * then it is the row's own project that is repointed (same id, dates and share unless also edited):
     * the whole allocation period moves to the new project, past dates included, and no row is ended or
     * created. Everything is validated against the project the row will hold afterwards — ACTIVE status,
     * project start date, duplicate overlap, and the employee's capacity (excluding this row, which is
     * being replaced rather than stacked on itself).
     */
    public AllocationDto update(Long id, UpdateAllocationRequest req) {
        return update(id, req, null);
    }

    /**
     * As above, and (Story 3) if this edit leaves the person the Status Report POC of the project the row was on without any row
     * covering today (the dates were pulled in, or the row was moved to another project), that POC is cleared in this same
     * transaction, audited with {@code actingEmail} (the Admin) as the actor. A percentage-only edit keeps a covering row and
     * clears nothing.
     */
    public AllocationDto update(Long id, UpdateAllocationRequest req, String actingEmail) {
        Allocation allocation = allocationRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Allocation not found"));
        AppUser employee = allocation.getEmployee();
        Long employeeId = employee.getId();
        Long originalProjectId = allocation.getProject().getId();

        requirePctValid(req.allocationPct());
        requireDateOrder(req.effectiveFrom(), req.effectiveTo());

        Project project = allocation.getProject();
        boolean projectChanging = req.projectId() != null && !req.projectId().equals(project.getId());
        if (projectChanging) {
            Project target = projectRepository.findById(req.projectId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
            requireNotTeamLeadOf(employee, project);
            requireProjectActive(target);
            project = target;
        }

        requireNotBeforeProjectStart(project, req.effectiveFrom());
        // Only when the start date is being changed: a row already on file keeps its date, so unrelated edits (share, end date) are not blocked.
        if (!req.effectiveFrom().equals(allocation.getEffectiveFrom())) {
            requireNotBeforeJoiningDate(employee, req.effectiveFrom());
        }
        lockEmployeeAllocations(employee.getId());
        // Excludes itself, so re-sending a row's own dates is not a conflict with itself.
        requireNoOverlap(employee, project, req.effectiveFrom(), req.effectiveTo(), allocation.getId());
        requireWithinCapacity(employee, req.effectiveFrom(), req.effectiveTo(),
                req.allocationPct(), allocation.getId());

        allocation.setProject(project);
        allocation.setEffectiveFrom(req.effectiveFrom());
        allocation.setEffectiveTo(req.effectiveTo());
        allocation.setAllocationPct(req.allocationPct());

        AllocationDto result = AllocationDto.from(saveGuarded(allocation));
        // LAST: clearing a POC flushes and detaches everything this method loaded, so the result is built first.
        pocAutoClearer.onAllocationChanged(employeeId, originalProjectId, PocChangeReason.ALLOCATION_REMOVED, actorOf(actingEmail));
        return result;
    }

    /**
     * Moving an allocation away from a project whose Team Lead is this employee would leave the
     * project with a lead who is no longer allocated to it — the state ProjectService#assignLead
     * refuses to create. Blocked outright rather than silently changing who approves that project's
     * EOD entries; the admin reassigns or clears the lead first.
     */
    private void requireNotTeamLeadOf(AppUser employee, Project project) {
        AppUser lead = project.getLead();
        if (lead != null && lead.getId().equals(employee.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "%s is the Team Lead of %s. Assign another Team Lead (or clear it) before moving this allocation."
                            .formatted(employee.getFullName(), project.getCode()));
        }
    }

    public void delete(Long id) {
        delete(id, null);
    }

    /**
     * Deletes an allocation. Story 3: if that leaves the person the Status Report POC of the project without any other row
     * covering today, the POC is cleared in this same transaction and audited with {@code actingEmail} (the Admin) as the actor.
     */
    public void delete(Long id, String actingEmail) {
        Allocation allocation = allocationRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Allocation not found"));
        Long employeeId = allocation.getEmployee().getId();
        Long projectId = allocation.getProject().getId();
        allocationRepository.delete(allocation);
        pocAutoClearer.onAllocationChanged(employeeId, projectId, PocChangeReason.ALLOCATION_REMOVED, actorOf(actingEmail));
    }

    /** The signed-in user who made the change, for the audit row; null (the system) when there is none. */
    private AppUser actorOf(String actingEmail) {
        return actingEmail == null ? null : appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail).orElse(null);
    }

    /** A null end date leaves the assignment open-ended; a present one may not precede the start. */
    private void requireDateOrder(LocalDate effectiveFrom, LocalDate effectiveTo) {
        if (effectiveTo != null && effectiveTo.isBefore(effectiveFrom)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Effective To cannot be earlier than Effective From");
        }
    }

    /**
     * An employee cannot be allocated to a project before that project officially starts. A null
     * project start date leaves this unconstrained rather than blocking every allocation to it.
     *
     * <p>Checked on both create and update — unlike {@link #requireAllocatableToEmployee}, this rule
     * targets the date being set, not the employee/project pairing, so it applies whenever Effective
     * From changes (an edit that moves the start date earlier can reintroduce this problem).
     */
    private void requireNotBeforeProjectStart(Project project, LocalDate effectiveFrom) {
        LocalDate projectStart = project.getStartDate();
        if (projectStart != null && effectiveFrom.isBefore(projectStart)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Effective From date cannot be earlier than the project start date.");
        }
    }

    /** An employee cannot be allocated before officially joining. A null joining date leaves this unconstrained, as with the project start. */
    private void requireNotBeforeJoiningDate(AppUser employee, LocalDate effectiveFrom) {
        LocalDate joined = employee.getJoiningDate();
        if (joined != null && effectiveFrom.isBefore(joined)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Project allocation start date cannot be earlier than the employee's joining date.");
        }
    }

    private void requireProjectActive(Project project) {
        if (project.getStatus() != Project.Status.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    project.getCode() + " is " + project.getStatus()
                            + " — only ACTIVE projects can be allocated.");
        }
    }

    /**
     * Capacity share must be a whole multiple of 10 between 10 and 100. Enforced here rather than
     * with {@code @Min}/{@code @Max} on the request records so every rejection — bounds or
     * multiple-of-10 alike — reads as the same one message, and so the same rule applies
     * identically to a direct API call as to the form (bean validation alone cannot express
     * "multiple of 10" without a custom constraint annotation this codebase doesn't otherwise need).
     */
    private void requirePctValid(Integer allocationPct) {
        if (allocationPct == null || allocationPct < 10 || allocationPct > 100 || allocationPct % 10 != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Allocation must be between 10% and 100% and must be a multiple of 10.");
        }
    }

    /**
     * Serializes every create/update for one employee for the remainder of this transaction, via a
     * Postgres transaction-scoped advisory lock (auto-released on commit/rollback — never leaked).
     *
     * <p>{@link #requireWithinCapacity} is a read-then-decide check: without this lock, two
     * concurrent requests for the same employee (e.g. two different PMs, or one submitted twice)
     * could each read the same pre-update total, each individually pass, and together push the
     * employee over 100% — the DB has no row to lock yet for a brand-new allocation, and no CHECK
     * constraint can express "the SUM of these rows" across rows. Locking on the employee id closes
     * that window for both create (nothing to lock via the row itself) and update alike.
     */
    private void lockEmployeeAllocations(Long employeeId) {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:id)")
                .setParameter("id", employeeId)
                .getSingleResult();
    }

    /**
     * An employee's allocation percentages, summed across every allocation (any project) whose
     * window overlaps the one being created/edited, must never exceed 100 once the new/edited share
     * is added. Only allocations that actually overlap the requested window count toward this — a
     * since-ended or not-yet-started allocation on some other project does not compete for the same
     * capacity, matching the same date-overlap idiom {@link #requireNoOverlap} already uses.
     *
     * <p>On edit, {@code excludeId} drops the row being edited from "existing" — it is being
     * replaced by {@code newPct}, not stacked on top of itself.
     */
    private void requireWithinCapacity(AppUser employee, LocalDate effectiveFrom, LocalDate effectiveTo,
                                       int newPct, Long excludeId) {
        List<Allocation> overlapping = allocationRepository.findOverlappingForEmployee(
                employee.getId(), effectiveFrom,
                effectiveTo != null ? effectiveTo : Allocation.OPEN_ENDED,
                Allocation.OPEN_ENDED, excludeId);
        int existingTotal = overlapping.stream().mapToInt(Allocation::getAllocationPct).sum();
        int total = existingTotal + newPct;
        if (total > 100) {
            int available = Math.max(0, 100 - existingTotal);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Cannot allocate %d%%. %s already has %d%% allocated for this period — only %d%% is available."
                            .formatted(newPct, employee.getFullName(), existingTotal, available));
        }
    }

    /**
     * One employee may not hold two allocations to the same project over overlapping dates.
     * Non-overlapping re-assignment stays legal — leaving a project and rejoining later is two
     * rows, which is how that history should read.
     *
     * <p>The clashing row is fetched rather than merely counted so the message can quote the window
     * the PM has to work around; "already assigned" alone leaves them guessing which dates to pick.
     */
    private void requireNoOverlap(AppUser employee, Project project,
                                  LocalDate effectiveFrom, LocalDate effectiveTo, Long excludeId) {
        List<Allocation> clashes = allocationRepository.findOverlapping(
                employee.getId(), project.getId(),
                effectiveFrom, effectiveTo != null ? effectiveTo : Allocation.OPEN_ENDED,
                Allocation.OPEN_ENDED, excludeId);
        if (clashes.isEmpty()) {
            return;
        }

        Allocation clash = clashes.get(0);
        String window = clash.getEffectiveTo() != null
                ? "from %s to %s".formatted(DMY.format(clash.getEffectiveFrom()),
                                            DMY.format(clash.getEffectiveTo()))
                : "from %s onwards (no end date)".formatted(DMY.format(clash.getEffectiveFrom()));

        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "%s is already allocated to %s %s. Choose dates outside that window."
                        .formatted(employee.getFullName(), project.getCode(), window));
    }

    /**
     * {@code saveAndFlush}, not {@code save}: the insert must hit the database inside this method so
     * the {@code allocation_no_overlap} constraint (V54) is caught here. Two concurrent requests can
     * both clear {@link #requireNoOverlap}; without this the loser would surface as a raw 500.
     */
    private Allocation saveGuarded(Allocation allocation) {
        try {
            return allocationRepository.saveAndFlush(allocation);
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This employee was just allocated to that project by someone else — "
                            + "reload and try again");
        }
    }
}
