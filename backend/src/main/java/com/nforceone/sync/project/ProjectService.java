package com.nforceone.sync.project;

import com.nforceone.sync.approval2.EodProjectApprovalRepository;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.org.ProjectType;
import com.nforceone.sync.org.ProjectTypeRepository;
import com.nforceone.sync.project.dto.CreateProjectRequest;
import com.nforceone.sync.project.dto.EmployeeRefDto;
import com.nforceone.sync.project.dto.ProjectDto;
import com.nforceone.sync.project.dto.ProjectFullDto;
import com.nforceone.sync.project.dto.UpdateProjectRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.nforceone.sync.statusreport.PocAutoClearer;
import com.nforceone.sync.statusreport.ProjectLeadChanged;
import com.nforceone.sync.statusreport.ProjectPmChanged;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Service
@Transactional
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final AllocationRepository allocationRepository;
    private final AppUserRepository appUserRepository;
    private final ProjectTypeRepository projectTypeRepository;
    private final EodProjectApprovalRepository pieceRepository;
    private final PmScopeService pmScopeService;
    private final PocAutoClearer pocAutoClearer;
    private final ApplicationEventPublisher events;
    private final ProjectRecordDates recordDates;     // null in a hand-built service: the end-date check is then skipped

    public ProjectService(ProjectRepository projectRepository,
                          AllocationRepository allocationRepository,
                          AppUserRepository appUserRepository,
                          ProjectTypeRepository projectTypeRepository,
                          EodProjectApprovalRepository pieceRepository,
                          PmScopeService pmScopeService,
                          PocAutoClearer pocAutoClearer,
                          ApplicationEventPublisher events) {
        this(projectRepository, allocationRepository, appUserRepository, projectTypeRepository, pieceRepository, pmScopeService, pocAutoClearer, events, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ProjectService(ProjectRepository projectRepository,
                          AllocationRepository allocationRepository,
                          AppUserRepository appUserRepository,
                          ProjectTypeRepository projectTypeRepository,
                          EodProjectApprovalRepository pieceRepository,
                          PmScopeService pmScopeService,
                          PocAutoClearer pocAutoClearer,
                          ApplicationEventPublisher events,
                          ProjectRecordDates recordDates) {
        this.recordDates = recordDates;
        this.projectRepository = projectRepository;
        this.allocationRepository = allocationRepository;
        this.appUserRepository = appUserRepository;
        this.projectTypeRepository = projectTypeRepository;
        this.pieceRepository = pieceRepository;
        this.pmScopeService = pmScopeService;
        this.pocAutoClearer = pocAutoClearer;
        this.events = events;
    }

    /**
     * The projects the signed-in user can book EOD time against on {@code onDate} — i.e. their own
     * allocations, not every project in the org. Scoped by date so an EOD backdated to before an
     * allocation started does not offer a project the person was not on yet.
     */
    @Transactional(readOnly = true)
    public List<ProjectDto> listMine(String actingEmail, LocalDate onDate) {
        AppUser actor = appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));

        return projectRepository
                .findAllocatedToEmployeeOnDate(actor.getId(), onDate, Project.Status.ACTIVE)
                .stream()
                .map(ProjectDto::from)
                .toList();
    }

    /**
     * The project list for {@code actor}: ADMIN / SUPERADMIN see every project; anyone else only the
     * projects he is PM of (PmScopeService), so another PM's project is never listed to him.
     */
    @Transactional(readOnly = true)
    public List<ProjectFullDto> listAll(String actingEmail) {
        AppUser actor = appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));
        List<Project> projects;
        if (actor.getRole() == AppUser.Role.ADMIN || actor.getRole() == AppUser.Role.SUPERADMIN) {
            projects = projectRepository.findAllWithPmOrderByNameAsc();
        } else {
            pmScopeService.requirePmScope(actor);
            projects = pmScopeService.scopedProjects(actor);
        }
        return projects.stream()
                .map(p -> ProjectFullDto.from(p, (int) allocationRepository.countByProjectIdAndEmployeeRole(p.getId(), AppUser.Role.EMPLOYEE)))
                .toList();
    }

    /**
     * Users assignable as a project's Team Lead: any active user, any role (Employee, PM, Admin,
     * Super Admin). The only per-project rule is that the same person cannot be both the Team Lead
     * and the PM of the SAME project — that would put them on both sides of their own escalation.
     */
    @Transactional(readOnly = true)
    public List<EmployeeRefDto> listAssignableLeads() {
        return appUserRepository
                .findByStatusAndDeletedAtIsNullOrderByFullNameAsc(AppUser.Status.ACTIVE)
                .stream()
                .map(EmployeeRefDto::from)
                .toList();
    }

    /**
     * Users assignable as a project's overseeing PM: any active user, any role — chosen by an Admin
     * at project creation, with only one per-project restriction: they cannot also be the project's
     * Team Lead (see {@link #requireLeadAndPmDistinct}).
     */
    @Transactional(readOnly = true)
    public List<EmployeeRefDto> listAssignableProjectManagers() {
        return appUserRepository
                .findByStatusAndDeletedAtIsNullOrderByFullNameAsc(AppUser.Status.ACTIVE)
                .stream()
                .map(EmployeeRefDto::from)
                .toList();
    }

    public ProjectFullDto create(CreateProjectRequest req) {
        return create(req, null);
    }

    /** {@code actingEmail} is the signed-in creator; it is only used so that they are never sent the Team Lead notification (null = unknown). */
    public ProjectFullDto create(CreateProjectRequest req, String actingEmail) {
        if (projectRepository.existsByCode(req.code())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A project with this code already exists");
        }

        ProjectType projectType = resolveProjectType(req.projectTypeId(), null);
        String client = resolveClient(projectType, req.client());
        requireDateOrder(req.startDate(), req.endDate());

        Project project = new Project();
        project.setCode(req.code());
        project.setName(req.name());
        project.setClient(client);
        project.setProjectType(projectType);
        project.setStatus(Project.Status.ACTIVE);
        project.setLead(resolveLead(req.leadId(), null));
        project.setPm(resolvePm(req.pmId(), null));
        requireLeadAndPmDistinct(project.getLead(), project.getPm());
        project.setStartDate(req.startDate());
        project.setEndDate(req.endDate());
        project.setCreatedAt(OffsetDateTime.now());

        Project saved = projectRepository.save(project);
        publishLeadAssigned(saved, null, actingEmail);
        // SYNC-892: the Project Manager chosen at creation is told too (a new project has no POC yet)
        AppUser creator = actingEmail == null ? null : appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail).orElse(null);
        events.publishEvent(new ProjectPmChanged(saved.getId(), saved.getCode(), saved.getName(),
                saved.getPm().getId(), creator == null ? null : creator.getId(), null));
        return ProjectFullDto.from(saved, 0);
    }

    public ProjectFullDto update(Long id, UpdateProjectRequest req) {
        return update(id, req, null);
    }

    /**
     * Edits a project. {@code actingEmail} is the signed-in editor; it is only used so that the person who made the edit is never
     * sent a notification about it (null = unknown). This method records no audit row of its own, so it does not record who closed
     * a project either.
     *
     * <p>Status Report POC (Story 3): closing the project (COMPLETED or INACTIVE) no longer clears its POC (SYNC-922); changing the Project Manager leaves the POC alone and tells the new PM, after the commit.
     */
    public ProjectFullDto update(Long id, UpdateProjectRequest req, String actingEmail) {
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));

        Project.Status status;
        try {
            status = Project.Status.valueOf(req.status());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid status: " + req.status());
        }

        if (projectRepository.existsByCodeAndIdNot(req.code(), id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A project with this code already exists");
        }

        ProjectType projectType = resolveProjectType(req.projectTypeId(), project.getProjectType());
        String client = resolveClient(projectType, req.client());
        requireDateOrder(req.startDate(), req.endDate());

        if (status == Project.Status.COMPLETED && req.endDate() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "End Date is required when status is Completed");
        }

        requireEndDateNotBeforeRecords(id, project.getEndDate(), req.endDate());

        // Block closing a project while any EOD pieces are still awaiting approval.
        if ((status == Project.Status.COMPLETED || status == Project.Status.INACTIVE)
                && project.getStatus() != status) {
            long pending = pieceRepository.countPendingByProjectId(id);
            if (pending > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Cannot close this project: " + pending + " pending EOD approval"
                        + (pending == 1 ? "" : "s") + " must be resolved first.");
            }
        }

        project.setCode(req.code());
        project.setName(req.name());
        project.setClient(client);
        project.setProjectType(projectType);
        project.setStatus(endedStatus(reopenedStatus(project.getStatus(), status, project.getEndDate(), req.endDate()), req.endDate()));
        AppUser previousLead = project.getLead();
        AppUser previousPm = project.getPm();
        project.setLead(resolveLead(req.leadId(), previousLead));
        project.setPm(resolvePm(req.pmId(), previousPm));
        // Grandfathered pairs (neither side changed) are left alone so an unrelated edit still saves.
        boolean assignmentChanged = (previousLead == null || !previousLead.getId().equals(project.getLead().getId()))
                || (previousPm == null || !previousPm.getId().equals(project.getPm().getId()));
        if (assignmentChanged) {
            requireLeadAndPmDistinct(project.getLead(), project.getPm());
        }
        project.setStartDate(req.startDate());
        project.setEndDate(req.endDate());

        Project saved = projectRepository.save(project);
        ProjectFullDto result = ProjectFullDto.from(saved, (int) allocationRepository.countByProjectIdAndEmployeeRole(saved.getId(), AppUser.Role.EMPLOYEE));

        // Status Report POC (Story 3). Everything is read from the entity FIRST: clearing a POC flushes and detaches what this
        // method loaded, so the clear is the last thing that happens.
        boolean pmChanged = previousPm == null || !previousPm.getId().equals(saved.getPm().getId());
        if (previousLead == null || !previousLead.getId().equals(saved.getLead().getId())) {
            publishLeadAssigned(saved, previousLead, actingEmail);
        }
        if (pmChanged) {
            Long pocId = saved.getStatusReportPocId();
            String pocName = pocId == null ? null : appUserRepository.findById(pocId).map(AppUser::getFullName).orElse(null);
            AppUser actor = actingEmail == null ? null : appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail).orElse(null);
            events.publishEvent(new ProjectPmChanged(saved.getId(), saved.getCode(), saved.getName(),
                    saved.getPm().getId(), actor == null ? null : actor.getId(), pocName,
                    previousPm == null ? null : previousPm.getId()));
        }
        // SYNC-922: closing (or pausing) a project leaves its POC as it is; the POC can still read the reports, and only filing stops.
        return result;
    }

    /**
     * Assigns a new Team Lead to a project via the explicit lead-assignment endpoint.
     * Validation:
     *   1. Candidate may hold any role (Employee, PM, Admin, Super Admin).
     *   2. Candidate must not already be this project's PM (same-person check, per project).
     *   3. Candidate must have an active allocation on this project today.
     * Each rule returns a specific 400 naming the failure.
     */
    public ProjectFullDto assignLead(Long projectId, Long leadId) {
        return assignLead(projectId, leadId, null);
    }

    public ProjectFullDto assignLead(Long projectId, Long leadId, String actingEmail) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
        AppUser candidate = appUserRepository.findById(leadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "User not found: " + leadId));

        if (project.getPm() != null && project.getPm().getId().equals(leadId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    candidate.getFullName() + " is already this project's PM and cannot also be its Team Lead.");
        }

        long active = allocationRepository.countActiveByEmployeeIdAndProjectId(leadId, projectId, LocalDate.now());
        if (active == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    candidate.getFullName() + " is not actively allocated to this project. "
                    + "Allocate them first, then assign as Team Lead.");
        }

        AppUser previousLead = project.getLead();
        boolean changed = previousLead == null || !previousLead.getId().equals(leadId);
        project.setLead(candidate);
        Project saved = projectRepository.save(project);
        if (changed) {
            publishLeadAssigned(saved, previousLead, actingEmail);
        }
        return ProjectFullDto.from(saved, (int) allocationRepository.countByProjectIdAndEmployeeRole(saved.getId(), AppUser.Role.EMPLOYEE));
    }

    /** SYNC-890/891: tells (after the commit) the Team Lead the project now has; the person who made the change is never told. */
    private void publishLeadAssigned(Project saved, AppUser previousLead, String actingEmail) {
        if (saved.getLead() == null && previousLead == null) {
            return;
        }
        AppUser actor = actingEmail == null ? null : appUserRepository.findByEmailAndDeletedAtIsNull(actingEmail).orElse(null);
        events.publishEvent(new ProjectLeadChanged(saved.getId(), saved.getCode(), saved.getName(),
                saved.getLead() == null ? null : saved.getLead().getId(), actor == null ? null : actor.getId(),
                previousLead == null ? null : previousLead.getId()));
    }

    /** Clears the Team Lead; the project falls back to PM-as-approver per existing routing. */
    public ProjectFullDto clearLead(Long projectId) {
        return clearLead(projectId, null);
    }

    /** SYNC-916: the Team Lead who is removed is told (unless they made the change themselves). */
    public ProjectFullDto clearLead(Long projectId, String actingEmail) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
        AppUser previousLead = project.getLead();
        project.setLead(null);
        Project saved = projectRepository.save(project);
        if (previousLead != null) {
            publishLeadAssigned(saved, previousLead, actingEmail);
        }
        return ProjectFullDto.from(saved, (int) allocationRepository.countByProjectIdAndEmployeeRole(saved.getId(), AppUser.Role.EMPLOYEE));
    }

    /**
     * Resolves the project's Team Lead. Any active user, of any role, may lead a project.
     * An unchanged current holder is accepted as-is so editing an unrelated field cannot force
     * reassignment.
     */
    private AppUser resolveLead(Long leadId, AppUser currentHolder) {
        AppUser lead = appUserRepository.findById(leadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Team Lead not found"));

        boolean unchanged = currentHolder != null && currentHolder.getId().equals(lead.getId());
        if (unchanged) {
            return lead;
        }

        if (lead.getStatus() != AppUser.Status.ACTIVE || lead.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Team Lead must be an active user");
        }
        return lead;
    }

    /** One person cannot be both the Team Lead and the PM of the same project. */
    private static void requireLeadAndPmDistinct(AppUser lead, AppUser pm) {
        if (lead != null && pm != null && lead.getId().equals(pm.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    lead.getFullName() + " cannot be both the Team Lead and the Project Manager of the same project.");
        }
    }

    /**
     * Resolves the overseeing Project Manager: any active user, any role — chosen by an Admin at
     * project creation, with no role restriction (unlike Team Lead, overseeing a project is not tied
     * to a delivery role). Grandfathers an unchanged current holder so an unrelated edit cannot
     * silently move oversight, and so a legacy/inactive holder left over from before does not break
     * saving the rest of the form. The one per-project restriction — cannot also be this project's
     * Team Lead — is enforced separately by {@link #requireLeadAndPmDistinct}.
     */
    private AppUser resolvePm(Long pmId, AppUser currentHolder) {
        AppUser manager = appUserRepository.findById(pmId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Project Manager not found"));

        if (currentHolder != null && currentHolder.getId().equals(manager.getId())) {
            return manager;
        }
        if (manager.getStatus() != AppUser.Status.ACTIVE || manager.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Project Manager must be an active user");
        }
        return manager;
    }

    private ProjectType resolveProjectType(Long projectTypeId, ProjectType current) {
        if (current != null && current.getId().equals(projectTypeId)) {
            return current;
        }
        ProjectType type = projectTypeRepository.findById(projectTypeId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Project type not found"));
        if (!type.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That project type is inactive");
        }
        return type;
    }

    private String resolveClient(ProjectType type, String client) {
        if (!type.isRequiresClient()) {
            return null;
        }
        if (client == null || client.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Client name is required for client projects");
        }
        return client.trim();
    }

    /**
     * SYNC-925: a new or changed end date may not be earlier than a day the project already has a Daily status report or an EOD for.
     * An end date that is unchanged is not re-checked, so an unrelated edit of an older project still saves.
     */
    private void requireEndDateNotBeforeRecords(Long projectId, LocalDate current, LocalDate proposed) {
        if (recordDates == null || proposed == null || proposed.equals(current)) return;
        LocalDate report = recordDates.latestStatusReportDate(projectId).filter(d -> d.isAfter(proposed)).orElse(null);
        LocalDate eod = recordDates.latestEodDate(projectId).filter(d -> d.isAfter(proposed)).orElse(null);
        if (report == null && eod == null) return;
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
        String what = (report != null ? "a Daily status report dated " + report.format(f) : "")
                + (report != null && eod != null ? " and " : "")
                + (eod != null ? "an EOD dated " + eod.format(f) : "");
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "End Date cannot be " + proposed.format(f) + ": this project already has " + what + ". Choose an end date on or after the latest record.");
    }

    private com.nforceone.sync.config.BusinessClock clock;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setClock(com.nforceone.sync.config.BusinessClock clock) {
        this.clock = clock;
    }

    /**
     * SYNC-924: an Active or On Hold project whose end date is today or already past is saved as Completed straight away, not left for
     * the scheduler. (A project built without a clock, as in hand-made unit tests, is left as it is.)
     */
    /**
     * SYNC-924: a Completed project whose end date had passed and is now moved to a LATER date is Active again — the Edit form still
     * carries the old Completed, which would otherwise be saved straight back. Only when the end date actually changed to a future date
     * and the status was not changed in the same save (an Admin who picks a status deliberately keeps it).
     */
    Project.Status reopenedStatus(Project.Status current, Project.Status requested, LocalDate oldEnd, LocalDate newEnd) {
        if (clock == null || current != Project.Status.COMPLETED || requested != Project.Status.COMPLETED) return requested;
        LocalDate today = clock.today();
        boolean hadEnded = oldEnd != null && !oldEnd.isAfter(today);
        boolean movedToFuture = newEnd != null && newEnd.isAfter(today) && !newEnd.equals(oldEnd);
        return hadEnded && movedToFuture ? Project.Status.ACTIVE : requested;
    }

    Project.Status endedStatus(Project.Status status, LocalDate endDate) {
        if (clock == null || endDate == null) return status;
        boolean open = status == Project.Status.ACTIVE || status == Project.Status.ON_HOLD;
        return open && !endDate.isAfter(clock.today()) ? Project.Status.COMPLETED : status;
    }

    private void requireDateOrder(LocalDate startDate, LocalDate endDate) {
        if (endDate != null && !endDate.isAfter(startDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "End Date must be after Start Date");
        }
    }
}
