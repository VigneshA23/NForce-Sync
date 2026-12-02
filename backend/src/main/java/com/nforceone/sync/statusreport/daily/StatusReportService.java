package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Context;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ExcelFile;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ProjectStrip;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Report;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReportRow;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.RulesCheck;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.SaveResult;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import com.nforceone.sync.statusreport.daily.StatusReportStore.StoredReport;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Daily Report: board, list, one report, and create / edit / copy / delete / submit. Phase 1 (filing). Approve, send back,
 * the reviewer queue, excuses and notifications are Phase 2; withdraw is deferred.
 *
 * <p><b>State machine</b> (one live report per project per day):
 * <pre>
 *   (none) --create/copy--> DRAFT --save--> DRAFT
 *   DRAFT | SENT_BACK --submit--> SUBMITTED          (approve -> APPROVED / send back -> SENT_BACK come in Phase 2)
 *   DRAFT | SENT_BACK --delete--> gone
 * </pre>
 * Every transition is a guarded UPDATE (state, version, not superseded) that answers 409 when it matched nothing.
 *
 * <p><b>Who</b>: only the project's valid filing POC creates, edits, saves, copies, submits or deletes ({@link StatusReportPolicy});
 * everybody else gets 403 before anything else is looked at. A report keeps its original owner; edit and submit also need the
 * caller to BE that owner, so after a POC change the old POC's draft is read-only and the new POC files the day again (which
 * supersedes the orphan).
 *
 * <p><b>Time</b>: every date rule uses {@link BusinessClock#today()}, never the JVM's date. Nothing here reads the database clock.
 *
 * <p>Calls the store inside the service transaction; the store is plain JDBC over V121.
 */
@Service
@Transactional
public class StatusReportService {

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final HolidayRepository holidays;
    private final BusinessClock clock;
    private final StatusReportPolicy policy;
    private final PocCapabilityService capability;
    private final StatusReportStore store;
    private final ReportingWindow window;
    private final ApplicationEventPublisher events;

    public StatusReportService(AppUserRepository users, ProjectRepository projects, HolidayRepository holidays, BusinessClock clock,
                               StatusReportPolicy policy, PocCapabilityService capability, StatusReportStore store,
                               ReportingWindow window, ApplicationEventPublisher events) {
        this.users = users;
        this.projects = projects;
        this.holidays = holidays;
        this.clock = clock;
        this.policy = policy;
        this.capability = capability;
        this.store = store;
        this.window = window;
        this.events = events;
    }

    /* ----------------------------------------------------------------------------------------------- reads */

    @Transactional(readOnly = true)
    public Board board(String email, Long projectId) {
        store.requireSchema();
        AppUser user = actor(email);
        LocalDate today = clock.today();
        List<Long> pocIds = capability.pocProjectIds(user, today);
        if (pocIds.isEmpty() || (projectId != null && !pocIds.contains(projectId))) {
            throw forbidden(StatusReportPolicy.NOT_POC);
        }
        List<Long> wanted = projectId != null ? List.of(projectId) : pocIds;
        List<ProjectStrip> strips = new ArrayList<>();
        for (Long pid : wanted) {
            Project project = projects.findById(pid).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
            LocalDate from = reportingFrom(project, today);
            Set<LocalDate> hol = holidayDates(from, today);
            Set<LocalDate> excused = from.isAfter(today) ? Set.of() : store.excusedDates(pid, from, today);
            Map<LocalDate, DailyReportCalendar.Filed> filed = from.isAfter(today) ? Map.of() : store.liveStates(pid, from, today);
            DailyReportCalendar.Strip strip = DailyReportCalendar.build(today, from, hol, excused, filed, user.getId());
            strips.add(new ProjectStrip(pid, project.getName(), true, from, strip.days(), strip.missing(), strip.nextRequired()));
        }
        boolean workingDay = DailyReportCalendar.isWorkingDay(today, holidayDates(today, today));
        return new Board(today, workingDay, strips, store.counts(user.getId(), projectId));
    }

    @Transactional(readOnly = true)
    public List<ReportRow> list(String email, Long projectId, String query) {
        store.requireSchema();
        AppUser user = actor(email);
        LocalDate today = clock.today();
        List<Long> pocIds = capability.pocProjectIds(user, today);
        if (projectId != null) {
            Project project = projects.findById(projectId).orElse(null);
            // a project the caller has no standing on: refused, and the answer is the same whether or not it exists
            if (project == null || !policy.canRead(user, project, -1L)) throw forbidden(StatusReportPolicy.CANNOT_SEE);
        }
        Set<Long> pocSet = new HashSet<>(pocIds);
        Map<Long, Project> projectCache = new java.util.HashMap<>();
        Map<Long, String> names = new java.util.HashMap<>();
        return store.list(user.getId(), pocIds, projectId, query).stream().map(r -> {
            boolean mine = r.ownerId() == user.getId();
            boolean editable = mine && pocSet.contains(r.projectId()) && ("DRAFT".equals(r.state()) || "SENT_BACK".equals(r.state()));
            Project p = projectCache.computeIfAbsent(r.projectId(), pid -> projects.findById(pid).orElse(null));
            String stage = stage(r.state(), r.escalatedAt() != null, isPm(p, r.approverId()));
            String approver = "SUBMITTED".equals(r.state()) && r.approverId() != null
                    ? names.computeIfAbsent(r.approverId(), this::nameOf) : null;
            boolean rejected = "SENT_BACK".equals(r.state());
            return new ReportRow(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), mine, r.state(), r.periodDate(),
                    r.title(), r.updatedAt(), editable, stage, approver, r.decidedByName(), rejected || "APPROVED".equals(r.state()) ? r.reviewComment() : null);
        }).toList();
    }

    @Transactional(readOnly = true)
    public Report get(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = projects.findById(r.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.CANNOT_SEE));
        policy.requireCanRead(user, project, r.ownerId());   // outsiders: 403 whatever the state, so the state cannot be probed
        // A draft is private to its owner and the filing POC: to the Team Lead, PM and Admins it does not exist (404).
        if (!policy.canRead(user, project, r.ownerId(), r.state())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
        return toDto(r, user, project);
    }

    /**
     * The report as an Excel file. Whoever may open the report may download it, no more: a draft only for its owner and the filing POC
     * (everybody else is answered exactly as {@link #get} answers them), a submitted report also for the Team Lead, PM and Admins.
     */
    @Transactional(readOnly = true)
    public ExcelFile excel(String email, long id) {
        Report r = get(email, id);
        return new ExcelFile(excelFilename(r.projectName(), r.body().date(), id), DailyReportExcel.render(r.body(), r.projectName()));
    }

    /** "Daily-Report-Alpha-Platform-2026-11-24.xlsx": letters, digits and dashes only, so it is safe in a header and on any file system. */
    static String excelFilename(String projectName, String date, long id) {
        String project = projectName == null ? "" : projectName.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (project.length() > 40) project = project.substring(0, 40).replaceAll("-+$", "");
        String day = date != null && date.matches("\\d{4}-\\d{2}-\\d{2}") ? date : "report-" + id;
        return "Daily-Report-" + (project.isEmpty() ? "Project" : project) + "-" + day + ".xlsx";
    }

    /** What the form fills in by itself for one of the caller's projects: both names, and the sprint plan. */
    @Transactional(readOnly = true)
    public Context context(String email, Long projectId) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, projectId);
        DailyReportBody people = withPeople(new DailyReportBody(project.getId(), null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null), user, project);
        return new Context(project.getId(), project.getName(), people.preparedBy(), people.reviewedBy(), store.sprintPlan(project.getId()));
    }

    @Transactional(readOnly = true)
    public RulesCheck rulesCheck(String email, DailyReportBody body, Long excludeId) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        LocalDate date = DailyReportValidator.parseDate(body.date());
        LocalDate today = clock.today();
        if (date == null) return new RulesCheck(true, List.of(), today);
        List<RuleIssue> issues = ruleIssues(user, project, date, excludeId, false);
        return new RulesCheck(issues.isEmpty(), issues, today);
    }

    /* ---------------------------------------------------------------------------------------------- writes */

    public SaveResult create(String email, DailyReportBody body) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        body = withPeople(body, user, project);
        refuseUnstorable(body);
        LocalDate date = DailyReportValidator.parseDate(body.date());
        if (date != null) supersedeOrphanOrRefuse(user, project, date, null, false);
        long id;
        try {
            id = store.insert(project.getId(), user.getId(), DailyReportContent.title(project.getName(), iso(date)), body, DailyReportContent.hash(body));
        } catch (DuplicateKeyException e) {
            throw duplicateDay(date);
        }
        store.addEvent(project.getId(), id, user.getId(), "CREATE", null, iso(date));
        return new SaveResult(id, 0, DailyReportValidator.validate(body));
    }

    public SaveResult update(String email, long id, DailyReportBody body) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireEditable(r);
        if (body.projectId() != null && body.projectId() != r.projectId()) {
            throw StatusReportRejection.unprocessable("PROJECT_FIXED", "A report cannot be moved to another project. Create a new report instead.");
        }
        if (body.expectedVersion() == null) {
            throw StatusReportRejection.unprocessable("VERSION_REQUIRED", "expectedVersion is required.");
        }
        DailyReportBody normalized = withPeople(withProject(body, r.projectId()), user, project);
        refuseUnstorable(normalized);
        LocalDate date = DailyReportValidator.parseDate(normalized.date());
        if (date != null) supersedeOrphanOrRefuse(user, project, date, id, date.equals(r.periodDate()));
        boolean saved;
        try {
            saved = store.update(id, body.expectedVersion().intValue(), DailyReportContent.title(project.getName(), iso(date)), normalized,
                    DailyReportContent.hash(normalized));
        } catch (DuplicateKeyException e) {
            throw duplicateDay(date);
        }
        if (!saved) throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
        return new SaveResult(id, body.expectedVersion().intValue() + 1, DailyReportValidator.validate(normalized));
    }

    public void delete(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireEditable(r);
        if (!store.delete(id)) throw StatusReportRejection.conflict("BAD_STATE", "Only a draft or a sent-back report can be deleted.");
        store.addEvent(project.getId(), null, user.getId(), "DELETE", null, r.title());
    }

    /** "Use as new": a fresh Draft from a saved report, with the time-specific fields cleared. The source is not touched. */
    public SaveResult copy(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport source = load(id);
        Project project = projects.findById(source.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        policy.requireFilingPoc(user, project);
        policy.requireCanRead(user, project, source.ownerId());
        if (!policy.canRead(user, project, source.ownerId(), source.state())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
        DailyReportBody copy = withPeople(DailyReportContent.copyForReuse(withProject(source.body(), source.projectId())), user, project);
        long newId = store.insert(project.getId(), user.getId(), DailyReportContent.title(project.getName(), null), copy, DailyReportContent.hash(copy));
        store.addEvent(project.getId(), newId, user.getId(), "COPY", null, "from report " + id);
        return new SaveResult(newId, 0, DailyReportValidator.validate(copy));
    }

    public void submit(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireEditable(r);

        // The approver is fixed here: a later change of Team Lead does not move a pending report.
        AppUser approver = policy.approverFor(project, user.getId());
        if (approver == null) {
            throw StatusReportRejection.conflict("NO_APPROVER", "This project has no active Team Lead or Project Manager who can approve the report. Ask an administrator to fix the project.");
        }
        // "Prepared by" and "Reviewed by" are the people on the report, so they are set again now, from the approver just chosen.
        DailyReportBody stamped = r.body().withPeople(user.getFullName(), approver.getFullName());
        if (!java.util.Objects.equals(stamped.preparedBy(), r.body().preparedBy()) || !java.util.Objects.equals(stamped.reviewedBy(), r.body().reviewedBy())) {
            if (!store.update(id, r.version(), r.title(), stamped, DailyReportContent.hash(stamped))) {
                throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
            }
            r = load(id);
        }

        List<DailyReportIssue> issues = DailyReportValidator.validate(r.body());
        if (!issues.isEmpty()) throw StatusReportRejection.validation(issues);

        LocalDate date = DailyReportValidator.parseDate(r.body().date());
        List<RuleIssue> rules = ruleIssues(user, project, date, id, false);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);

        // Identical content: see DailyReportContent. Only LIVE, SUBMITTED / APPROVED reports of this project count.
        String hash = DailyReportContent.hash(r.body());
        var same = store.sameContent(project.getId(), hash, id);
        if (same.isPresent()) {
            throw StatusReportRejection.conflict("DUPLICATE_CONTENT", "This report has exactly the same content as \"" + same.get().title()
                    + "\" (" + same.get().ownerName() + "). Update it with this day's real information before submitting.", same.get().id());
        }
        if (!store.markSubmitted(id, r.version(), approver.getId())) {
            throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
        }
        store.addEvent(project.getId(), id, user.getId(), "SUBMIT", null, r.title() + " (approver: " + approver.getFullName() + ")");
        // Told to the reviewers only AFTER this transaction commits (StatusReportNotifier); a rolled-back submit tells nobody.
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.SUBMITTED, id, project.getId(), user.getId(), user.getFullName(),
                r.ownerId(), r.ownerName(), r.title(), null, approver.getId()));
    }

    /* --------------------------------------------------------------------------------------------- helpers */

    private AppUser actor(String email) {
        return users.findByEmailAndDeletedAtIsNull(email).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
    }

    private static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }

    /** The project the body names, after the one gate that comes first: the caller must be its valid filing POC (403). */
    private Project filingProject(AppUser user, Long projectId) {
        Project project = projectId == null ? null : projects.findById(projectId).orElse(null);
        if (project == null) {
            if (projectId == null) throw StatusReportRejection.validation(List.of(
                    new DailyReportIssue("details.project", DailyReportValidator.S_DETAILS, "Project", "Project is required", false)));
            throw forbidden(StatusReportPolicy.NOT_POC); // same answer for an unknown id: it cannot be used to probe
        }
        policy.requireFilingPoc(user, project);
        return project;
    }

    /** A DAILY report by id; a Weekly report's id is "not found" here (the Weekly service has its own endpoints), so the two never mix. */
    private StoredReport load(long id) {
        return store.find(id).filter(r -> "DAILY".equals(r.reportType()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found"));
    }

    /** For a report that exists: the caller must be the project's valid filing POC AND the report's owner. */
    private Project ownFilingProject(AppUser user, StoredReport r) {
        Project project = projects.findById(r.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        policy.requireFilingPoc(user, project);
        if (r.ownerId() != user.getId()) throw forbidden(StatusReportPolicy.NOT_POC);
        return project;
    }

    private static void requireEditable(StoredReport r) {
        if (r.superseded()) throw StatusReportRejection.conflict("SUPERSEDED", "This report was replaced by a newer report for the same day and is read-only.");
        if (!"DRAFT".equals(r.state()) && !"SENT_BACK".equals(r.state())) {
            throw StatusReportRejection.conflict("BAD_STATE", "APPROVED".equals(r.state())
                    ? "This report is approved and can no longer be changed."
                    : "This report is waiting for approval and cannot be changed.");
        }
    }

    private static void refuseUnstorable(DailyReportBody body) {
        List<DailyReportIssue> format = DailyReportValidator.formatIssues(body);
        if (!format.isEmpty()) throw StatusReportRejection.validation(format);
    }

    /**
     * Prepared by is the caller and Reviewed by the person who will review the report (see {@link StatusReportPolicy#approverFor}):
     * both are the server's to set, so what a client sends for them is ignored. Reviewed by stays empty when the project has nobody
     * who can review it (the submit is refused for that).
     */
    private DailyReportBody withPeople(DailyReportBody b, AppUser user, Project project) {
        AppUser reviewer = policy.approverFor(project, user.getId());
        return b.withPeople(user.getFullName(), reviewer == null ? null : reviewer.getFullName());
    }

    private static DailyReportBody withProject(DailyReportBody b, long projectId) {
        return new DailyReportBody(projectId, b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(), b.status(),
                b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), b.expectedVersion());
    }

    private static String iso(LocalDate d) {
        return d == null ? null : d.toString();
    }

    private static StatusReportRejection duplicateDay(LocalDate date) {
        return StatusReportRejection.rules(List.of(new RuleIssue("duplicate",
                "A daily report for " + (date == null ? "this day" : DailyReportRules.describe(date)) + " already exists. Open that report instead of creating another.", null, null)));
    }

    /** The first day owed: see {@link ReportingWindow}. */
    LocalDate reportingFrom(Project project, LocalDate today) {
        return window.from(project, today);
    }

    private Set<LocalDate> holidayDates(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) return Set.of();
        return holidays.findByHolidayDateBetween(from, to).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
    }

    /** Runs the day rules for {@code date}; {@code quick} skips "earlier days first". */
    private List<RuleIssue> ruleIssues(AppUser user, Project project, LocalDate date, Long excludeId, boolean quick) {
        LocalDate today = clock.today();
        LocalDate from = reportingFrom(project, today);
        LocalDate until = date.isBefore(today) ? date : today;
        Set<LocalDate> hol = holidayDates(from.isBefore(date) ? from : date, date);
        Set<LocalDate> excused = from.isAfter(until) ? Set.of() : store.excusedDates(project.getId(), from, until);
        Map<LocalDate, DailyReportCalendar.Filed> before = from.isAfter(date.minusDays(1)) ? Map.of() : store.liveStates(project.getId(), from, date.minusDays(1));
        DailyReportCalendar.Filed holder = store.liveHolder(project.getId(), date, excludeId).orElse(null);
        return DailyReportRules.check(date, today, from, hol, excused, before, holder, user.getId(), quick);
    }

    /** Runs the rules for a dated save; if the only thing holding the day is an orphan, supersedes it. */
    private void supersedeOrphanOrRefuse(AppUser user, Project project, LocalDate date, Long selfId, boolean unchangedDay) {
        List<RuleIssue> rules = ruleIssues(user, project, date, selfId, unchangedDay);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);
        DailyReportCalendar.Filed holder = store.liveHolder(project.getId(), date, selfId).orElse(null);
        if (holder != null) { // by the rules above it can only be an orphan (previous POC's Draft / Sent back)
            store.supersede(holder.id());
            store.addEvent(project.getId(), holder.id(), user.getId(), "SUPERSEDE", null, "replaced for " + date);
        }
    }

    /** Who approved or sent the report back (null while it is undecided): the reviewer's full name as it is now. */
    private String decidedByName(StoredReport r) {
        return r.decidedBy() == null ? null : users.findById(r.decidedBy()).map(AppUser::getFullName).orElse(null);
    }

    private Report toDto(StoredReport r, AppUser user, Project project) {
        boolean mine = r.ownerId() == user.getId();
        boolean poc = policy.isFilingPoc(user, project);
        String reason = null;
        if (r.superseded()) reason = "SUPERSEDED";
        else if (!"DRAFT".equals(r.state()) && !"SENT_BACK".equals(r.state())) reason = "LOCKED";
        else if (!mine) reason = "NOT_OWNER";
        else if (!poc) reason = "NOT_POC";
        String approver = "SUBMITTED".equals(r.state()) && r.approverId() != null ? nameOf(r.approverId()) : null;
        return new Report(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), mine, r.state(), r.title(), r.version(),
                r.superseded(), reason == null, reason, r.body(), r.reviewComment(), r.submittedAt(), r.decidedAt(), decidedByName(r), clock.zone().getId(), r.updatedAt(),
                stage(r.state(), r.escalatedAt() != null, isPm(project, r.approverId())), approver);
    }

    /**
     * The word for a report's place in the approval: DRAFT, PENDING_TL (waiting for the Team Lead), PENDING_PM (the PM decides it, because
     * the Team Lead filed it), ESCALATED_PM (waited past the limit, now with the PM too), APPROVED, or REJECTED (sent back).
     */
    static String stage(String state, boolean escalated, boolean approverIsPm) {
        return switch (state) {
            case "APPROVED" -> "APPROVED";
            case "SENT_BACK" -> "REJECTED";
            case "SUBMITTED" -> escalated ? "ESCALATED_PM" : approverIsPm ? "PENDING_PM" : "PENDING_TL";
            default -> "DRAFT";
        };
    }

    private static boolean isPm(Project project, Long approverId) {
        return project != null && approverId != null && project.getPm() != null && project.getPm().getId().equals(approverId);
    }

    private String nameOf(long userId) {
        return users.findById(userId).map(AppUser::getFullName).orElse(null);
    }
}
