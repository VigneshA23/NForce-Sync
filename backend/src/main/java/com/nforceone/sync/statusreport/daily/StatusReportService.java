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
        List<Long> pocIds = capability.pocViewProjectIds(user, today);          // SYNC-922: a project kept in any status is shown; only an ACTIVE one can be filed
        Set<Long> filing = new HashSet<>(capability.pocProjectIds(user, today));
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
            // SYNC-785: the strip colours only the last 28 days up to today, so a holiday outside it (a future one, an older one) would
            // show as a plain day. Every Sync holiday of the months the calendar can show goes along so the page can colour them all.
            LocalDate calendarFrom = (from.isAfter(today) ? today : from).withDayOfMonth(1);   // the calendar's Previous walks back to this month
            List<LocalDate> calendarHolidays = holidayDates(calendarFrom, today.withDayOfMonth(today.lengthOfMonth())).stream().sorted().toList();
            strips.add(new ProjectStrip(pid, project.getName(), filing.contains(pid), from, strip.days(), strip.missing(), strip.nextRequired(), calendarHolidays));
        }
        boolean workingDay = DailyReportCalendar.isWorkingDay(today, holidayDates(today, today));
        return new Board(today, workingDay, strips, store.counts(user.getId(), projectId));
    }

    @Transactional(readOnly = true)
    public List<ReportRow> list(String email, Long projectId, String query) {
        store.requireSchema();
        AppUser user = actor(email);
        LocalDate today = clock.today();
        List<Long> pocIds = capability.pocViewProjectIds(user, today);
        if (projectId != null) {
            Project project = projects.findById(projectId).orElse(null);
            // a project the caller has no standing on: refused, and the answer is the same whether or not it exists
            if (project == null || !policy.canRead(user, project, -1L)) throw forbidden(StatusReportPolicy.CANNOT_SEE);
        }
        Set<Long> pocSet = new HashSet<>(capability.pocProjectIds(user, today));   // editing needs filing validity
        Map<Long, Project> projectCache = new java.util.HashMap<>();
        Map<Long, String> names = new java.util.HashMap<>();
        return store.list(user.getId(), pocIds, projectId, query).stream().map(r -> {
            boolean mine = r.ownerId() == user.getId();
            // the project's current POC may edit a draft or a sent-back report, whoever started it (a previous POC's work carries on)
            boolean editable = pocSet.contains(r.projectId()) && ("DRAFT".equals(r.state()) || "SENT_BACK".equals(r.state()));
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
        policy.requireCanRead(user, project, r.ownerId(), r.approverId());   // outsiders: 403 whatever the state, so the state cannot be probed (SYNC-773: the stored approver is not an outsider)
        // A draft is private to its owner and the filing POC: to the Team Lead, PM and Admins it does not exist (404).
        if (!policy.canRead(user, project, r.ownerId(), r.state(), r.approverId())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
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

    /** "Daily-Report-Alpha-Platform-24-11-2026.xlsx": letters, digits and dashes only, so it is safe in a header and on any file system. */
    static String excelFilename(String projectName, String date, long id) {
        String project = projectName == null ? "" : projectName.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (project.length() > 40) project = project.substring(0, 40).replaceAll("-+$", "");
        String day = date != null && date.matches("\\d{4}-\\d{2}-\\d{2}") ? DailyReportRules.dmy(date) : "report-" + id;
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
        List<RuleIssue> issues = new ArrayList<>(date == null ? List.of() : ruleIssues(user, project, date, excludeId));
        issues.addAll(sprintIssues(project, body.sprint()));
        return new RulesCheck(issues.isEmpty(), issues, today);
    }

    /* ---------------------------------------------------------------------------------------------- writes */

    public SaveResult create(String email, DailyReportBody body) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        body = withPlannedSprint(project, withPeople(body, user, project));
        refuseUnstorable(body);
        LocalDate date = DailyReportValidator.parseDate(body.date());
        if (date != null) supersedeOrphanOrRefuse(user, project, date, null);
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
        r = takeOver(user, project, r);
        if (body.projectId() != null && body.projectId() != r.projectId()) {
            throw StatusReportRejection.unprocessable("PROJECT_FIXED", "A report cannot be moved to another project. Create a new report instead.");
        }
        if (body.expectedVersion() == null) {
            throw StatusReportRejection.unprocessable("VERSION_REQUIRED", "expectedVersion is required.");
        }
        DailyReportBody normalized = withPlannedSprint(project, withPeople(withProject(body, r.projectId()), user, project));
        refuseUnstorable(normalized);
        LocalDate date = DailyReportValidator.parseDate(normalized.date());
        if (date != null) supersedeOrphanOrRefuse(user, project, date, id);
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

    /** "Clone": a fresh Draft with all the content of a saved report and no date (see {@link DailyReportContent#cloneOf}). The source is not touched. */
    public SaveResult copy(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport source = load(id);
        Project project = projects.findById(source.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        policy.requireFilingPoc(user, project);
        policy.requireCanRead(user, project, source.ownerId());
        if (!policy.canRead(user, project, source.ownerId(), source.state())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
        DailyReportBody copy = withPeople(DailyReportContent.cloneOf(withProject(source.body(), source.projectId())), user, project);
        long newId = store.insert(project.getId(), user.getId(), DailyReportContent.title(project.getName(), null), copy, DailyReportContent.hash(copy));
        store.addEvent(project.getId(), newId, user.getId(), "CLONE", null, "from report " + id);
        return new SaveResult(newId, 0, DailyReportValidator.validate(copy));
    }

    public void submit(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireEditable(r);
        r = takeOver(user, project, r);
        // SYNC-923: a rejected report must be changed before it goes back for approval
        if ("SENT_BACK".equals(r.state()) && RejectedContent.unchangedSinceRejection(store, id, r.body())) {
            throw StatusReportRejection.conflict(RejectedContent.CODE, RejectedContent.MESSAGE);
        }

        // The sprint comes first: with no plan (or an unplanned number) the sprint dates cannot be valid, so say that rather than "dates required".
        List<RuleIssue> sprintRules = sprintIssues(project, r.body().sprint());
        if (!sprintRules.isEmpty()) throw StatusReportRejection.rules(sprintRules);

        // The approver is fixed here: a later change of Team Lead does not move a pending report.
        // A resubmission is routed like a first submit, whoever sent the report back (a report the PM rejected after escalation goes back
        // to the Team Lead first); markSubmitted below restarts the clock and clears the escalation.
        AppUser approver = policy.approverFor(project, user.getId());
        if (approver == null) {
            throw StatusReportRejection.conflict("NO_APPROVER", "This project has no active Team Lead or Project Manager who can approve the report. Ask an administrator to fix the project.");
        }
        // "Prepared by" and "Reviewed by" are the people on the report, so they are set again now, from the approver just chosen.
        DailyReportBody stamped = withPlannedSprint(project, r.body().withPeople(user.getFullName(), approver.getFullName()));
        if (!java.util.Objects.equals(stamped.preparedBy(), r.body().preparedBy()) || !java.util.Objects.equals(stamped.reviewedBy(), r.body().reviewedBy())
                || !java.util.Objects.equals(stamped.sprintStart(), r.body().sprintStart()) || !java.util.Objects.equals(stamped.sprintEnd(), r.body().sprintEnd())) {
            if (!store.update(id, r.version(), r.title(), stamped, DailyReportContent.hash(stamped))) {
                throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
            }
            r = load(id);
        }

        List<DailyReportIssue> issues = DailyReportValidator.validate(r.body());
        if (!issues.isEmpty()) throw StatusReportRejection.validation(issues);

        LocalDate date = DailyReportValidator.parseDate(r.body().date());
        List<RuleIssue> rules = new ArrayList<>(ruleIssues(user, project, date, id));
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
        int submission = store.countEvents(id, "SUBMIT") + 1;   // 1 = the first submit; above 1 the report was sent back and is back again
        store.addEvent(project.getId(), id, user.getId(), "SUBMIT", null, r.title() + " (approver: " + approver.getFullName() + ")");
        // Told to the reviewers only AFTER this transaction commits (StatusReportNotifier); a rolled-back submit tells nobody.
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.SUBMITTED, id, project.getId(), user.getId(), user.getFullName(),
                r.ownerId(), r.ownerName(), r.title(), null, approver.getId()).withSubmission(submission));
    }

    /**
     * The POC takes back a submitted report that nobody has decided yet: SUBMITTED -> DRAFT, so it can be edited and submitted again.
     * Only the project's current filing POC may (403 otherwise); an approved or sent-back report cannot be withdrawn (409). The
     * submit time, approver and any escalation are cleared. Recorded as a WITHDRAW event and the approver is told after the commit.
     */
    public void withdraw(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireWithdrawable(r);
        String approverName = r.approverId() == null ? null : nameOf(r.approverId());
        if (!store.markWithdrawn(id, r.version())) {
            throw StatusReportRejection.conflict("ALREADY_DECIDED", "This report was decided or changed just now, so it can no longer be withdrawn. Reload it.");
        }
        store.addEvent(project.getId(), id, user.getId(), "WITHDRAW", null, r.title() + (approverName == null ? "" : " (was with " + approverName + ")"));
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.WITHDRAWN, id, project.getId(), user.getId(), user.getFullName(),
                r.ownerId(), r.ownerName(), r.title(), null, r.approverId()));
    }

    private static void requireWithdrawable(StoredReport r) {
        if (r.superseded()) throw StatusReportRejection.conflict("SUPERSEDED", "This report was replaced by a newer report for the same day and is read-only.");
        if (!"SUBMITTED".equals(r.state())) {
            throw StatusReportRejection.conflict("BAD_STATE", "APPROVED".equals(r.state()) ? "This report is approved and cannot be withdrawn."
                    : "SENT_BACK".equals(r.state()) ? "This report was sent back, so you can edit it and submit it again." : "Only a submitted report can be withdrawn.");
        }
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

    /**
     * For a report that exists: the caller must be the project's valid filing POC. Whoever started the report does not matter: when the
     * POC changes, the new POC is responsible for what the previous one left (see {@link #takeOver}).
     */
    private Project ownFilingProject(AppUser user, StoredReport r) {
        Project project = projects.findById(r.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        policy.requireFilingPoc(user, project);
        return project;
    }

    /**
     * The current POC saving or submitting a report another person started becomes its owner, so it is filed, prepared and (once
     * submitted) answered for by them, and nobody ends up approving what they filed. Viewing alone changes nothing. Recorded as an event.
     */
    private StoredReport takeOver(AppUser user, Project project, StoredReport r) {
        if (r.ownerId() == user.getId()) return r;
        if (!store.reassignOwner(r.id(), user.getId())) return r;
        store.addEvent(project.getId(), r.id(), user.getId(), "TAKEOVER", null, "from " + r.ownerName());
        return load(r.id());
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

    /**
     * The sprint dates are the Project Manager's, never the POC's: they are set from the project's sprint plan for the typed sprint number,
     * and left empty when the number is not planned (or there is no plan), whatever a client sent for them.
     */
    private DailyReportBody withPlannedSprint(Project project, DailyReportBody b) {
        Integer number = DailyReportValidator.parseSprint(b.sprint());
        DailyReportDtos.Sprint planned = number == null ? null
                : store.sprintPlan(project.getId()).stream().filter(s -> s.number() == number).findFirst().orElse(null);
        String start = planned == null ? null : planned.startDate().toString();
        String end = planned == null ? null : planned.endDate().toString();
        return new DailyReportBody(b.projectId(), b.sprint(), start, end, b.date(), b.preparedBy(), b.reviewedBy(), b.status(),
                b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), b.expectedVersion());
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

    public static final String SPRINT_PLAN_MISSING_MESSAGE = "Sprint details have not been configured for this project. "
            + "Please contact your Project Manager to configure the sprint details before submitting your daily status report.";

    /** SYNC-755: a project whose Project Manager has not set up any sprint cannot have a daily report submitted ({@code sprint_plan_missing}). */
    List<RuleIssue> sprintPlanMissing(Project project) {
        return store.sprintPlan(project.getId()).isEmpty() ? List.of(RuleIssue.of("sprint_plan_missing", SPRINT_PLAN_MISSING_MESSAGE)) : List.of();
    }

    /**
     * Submit needs a sprint plan ({@link #sprintPlanMissing}), and the sprint number must be one the Project Manager planned
     * ({@code sprint_unknown}); both are a 409 that refuses the SUBMIT, while a draft may still be saved. A sprint field that is not a
     * number is the validator's business, not this rule's.
     */
    List<RuleIssue> sprintIssues(Project project, String sprint) {
        List<RuleIssue> noPlan = sprintPlanMissing(project);
        if (!noPlan.isEmpty()) return noPlan;
        Integer number = DailyReportValidator.parseSprint(sprint);
        if (number == null) return List.of();
        List<DailyReportDtos.Sprint> plan = store.sprintPlan(project.getId());
        if (plan.stream().anyMatch(p -> p.number() == number)) return List.of();
        String planned = plan.stream().map(p -> String.valueOf(p.number())).collect(Collectors.joining(", "));
        return List.of(RuleIssue.of("sprint_unknown", "Sprint " + number + " has not been added to the sprint plan for " + project.getName()
                + " (planned: " + planned + "). Please request your Project Manager to add it."));
    }

    /**
     * Runs the day rules for {@code date}: not in the future, not before reporting started, a working day, and not already held by another
     * report. Any owed day may be filed in any order: earlier days that are still unfiled do not block it.
     */
    private List<RuleIssue> ruleIssues(AppUser user, Project project, LocalDate date, Long excludeId) {
        LocalDate today = clock.today();
        LocalDate from = reportingFrom(project, today);
        Set<LocalDate> hol = holidayDates(from.isBefore(date) ? from : date, date);
        DailyReportCalendar.Filed holder = store.liveHolder(project.getId(), date, excludeId).orElse(null);
        return DailyReportRules.check(date, today, from, hol, holder, user.getId());
    }

    /**
     * Runs the day rules for a dated save. A day already held by another live report (whoever started it, a previous POC included)
     * is a duplicate: the POC opens that report instead of starting another.
     */
    private void supersedeOrphanOrRefuse(AppUser user, Project project, LocalDate date, Long selfId) {
        List<RuleIssue> rules = ruleIssues(user, project, date, selfId);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);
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
        else if (!poc) reason = "NOT_POC";   // the project's current POC may edit it, whoever started it
        String approver = "SUBMITTED".equals(r.state()) && r.approverId() != null ? nameOf(r.approverId()) : null;
        boolean canWithdraw = poc && !r.superseded() && "SUBMITTED".equals(r.state());   // the project's current POC, while nobody has decided it
        return new Report(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), mine, r.state(), r.title(), r.version(),
                r.superseded(), reason == null, reason, r.body(), r.reviewComment(), r.submittedAt(), r.decidedAt(), decidedByName(r), clock.zone().getId(), r.updatedAt(),
                stage(r.state(), r.escalatedAt() != null, isPm(project, r.approverId())), approver, canWithdraw);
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
