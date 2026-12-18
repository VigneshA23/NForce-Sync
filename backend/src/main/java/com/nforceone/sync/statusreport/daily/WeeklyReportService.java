package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.RulesCheck;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.SaveResult;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import com.nforceone.sync.statusreport.daily.StatusReportStore.StoredReport;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Generated;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.ProjectStrip;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Report;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Row;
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
 * The Weekly Report: board, list, one report, and create / edit / copy / delete / submit. Same table as the Daily Report
 * ({@code report_type = 'WEEKLY'}, V122); same states, same reviewers, same approve / send-back flow ({@link StatusReportReviewService}).
 *
 * <p><b>Decided rules</b> (see docs/follow-ups/status-report-weekly-submission-plan.md): the validator copies the daily rules and
 * requires only the summary ({@link WeeklyReportValidator}); a week may be submitted from its last working day, "late" after the
 * following Monday; weeks are independent (nothing blocks a later week); a missed week is owed only when a working day in it is not
 * a holiday or excused; the POC may file any owed week from the first owed week onward, however far back ({@link WeeklyReportRules}).
 *
 * <p><b>Who files</b>: the project's valid filing POC only, exactly as for daily. NO system role is exempt: Admin and Super Admin are
 * read-only on reports, so an Admin who is not the POC gets 403 on create, save, copy, delete and submit (an Admin who IS the assigned
 * POC files as any POC; POC is a project role). Edit, save, delete and submit also need the caller to BE the report's owner; a
 * Draft / Sent-back report left by someone who is no longer the POC is an orphan that the next filer supersedes, exactly as for daily.
 *
 * <p><b>Time</b>: every date uses {@link BusinessClock}, never the JVM's. A Daily report's id is "not found" here and the other way round.
 */
@Service
@Transactional
public class WeeklyReportService {

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final HolidayRepository holidays;
    private final BusinessClock clock;
    private final StatusReportPolicy policy;
    private final PocCapabilityService capability;
    private final StatusReportStore store;
    private final ReportingWindow window;
    private final WeeklySettings settings;
    private final ApplicationEventPublisher events;

    public WeeklyReportService(AppUserRepository users, ProjectRepository projects, HolidayRepository holidays, BusinessClock clock,
                               StatusReportPolicy policy, PocCapabilityService capability, StatusReportStore store, ReportingWindow window,
                               WeeklySettings settings, ApplicationEventPublisher events) {
        this.users = users;
        this.projects = projects;
        this.holidays = holidays;
        this.clock = clock;
        this.policy = policy;
        this.capability = capability;
        this.store = store;
        this.window = window;
        this.settings = settings;
        this.events = events;
    }

    /** "Weekly - Sync - 2026-11-23 to 2026-11-27", or "Weekly - Sync" while the week is not chosen yet. */
    public static String title(String projectName, LocalDate monday) {
        return monday == null ? "Weekly - " + projectName : "Weekly - " + projectName + " - " + DailyReportRules.dmy(monday) + " to " + DailyReportRules.dmy(monday.plusDays(4));
    }

    /* ----------------------------------------------------------------------------------------------- reads */

    @Transactional(readOnly = true)
    public Board board(String email, Long projectId) {
        store.requireSchema();
        AppUser user = actor(email);
        LocalDate today = clock.today();
        List<Long> pocIds = capability.pocViewProjectIds(user, today);          // SYNC-922: view-only for a project that is not ACTIVE
        Set<Long> filing = new HashSet<>(capability.pocProjectIds(user, today));
        List<Long> wanted;
        if (projectId != null) {
            if (!pocIds.contains(projectId)) throw forbidden(StatusReportPolicy.NOT_POC);
            wanted = List.of(projectId);
        } else {
            if (pocIds.isEmpty()) throw forbidden(StatusReportPolicy.NOT_POC); // only a filing POC has a board
            wanted = pocIds;
        }
        LocalDate thisWeek = WeeklySettings.mondayOf(today);
        List<ProjectStrip> strips = new ArrayList<>();
        for (Long pid : wanted) {
            Project project = projects.findById(pid).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
            LocalDate firstOwed = settings.firstOwedMonday(window.from(project, today));
            WeeklyReportCalendar.Strip strip;
            if (firstOwed.isAfter(thisWeek)) {
                strip = new WeeklyReportCalendar.Strip(List.of(), List.of(), null);
            } else {
                Set<LocalDate> hol = holidayDates(firstOwed, thisWeek.plusDays(4));
                Set<LocalDate> excused = store.excusedDates(pid, firstOwed, thisWeek.plusDays(4));
                Map<LocalDate, DailyReportCalendar.Filed> filed = store.weeklyStates(pid, firstOwed, thisWeek);
                strip = WeeklyReportCalendar.build(today, firstOwed, hol, excused, filed, pocId(project));
            }
            strips.add(new ProjectStrip(pid, project.getName(), filing.contains(pid), firstOwed, strip.weeks(), strip.missing(), strip.nextRequired()));
        }
        return new Board(today, thisWeek, strips, store.weeklyCounts(user.getId(), projectId));
    }

    @Transactional(readOnly = true)
    public List<Row> list(String email, Long projectId, String query) {
        store.requireSchema();
        AppUser user = actor(email);
        LocalDate today = clock.today();
        List<Long> pocIds = capability.pocViewProjectIds(user, today);
        if (projectId != null) {
            Project project = projects.findById(projectId).orElse(null);
            if (project == null || !policy.canRead(user, project, -1L)) throw forbidden(StatusReportPolicy.CANNOT_SEE);
        }
        Set<Long> pocSet = new HashSet<>(capability.pocProjectIds(user, today));
        return store.weeklyList(user.getId(), pocIds, projectId, query).stream().map(r -> {
            boolean mine = r.ownerId() == user.getId();
            boolean editable = mine && pocSet.contains(r.projectId()) &&("DRAFT".equals(r.state()) || "SENT_BACK".equals(r.state()));
            return new Row(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), mine, r.state(),
                    r.periodDate() == null ? null : r.periodDate().minusDays(4), r.periodDate(), r.title(), r.updatedAt(), editable);
        }).toList();
    }

    @Transactional(readOnly = true)
    public Report get(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = projects.findById(r.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.CANNOT_SEE));
        policy.requireCanRead(user, project, r.ownerId());
        return toDto(r, user, project);
    }

    @Transactional(readOnly = true)
    public RulesCheck rulesCheck(String email, DailyReportBody body, Long excludeId) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        LocalDate monday = DailyReportValidator.parseDate(body.date());
        LocalDate today = clock.today();
        if (monday == null) return new RulesCheck(true, List.of(), today);
        List<RuleIssue> issues = ruleIssues(user, project, monday, excludeId, false);
        return new RulesCheck(issues.isEmpty(), issues, today);
    }

    /**
     * "Generate": the starting text of a weekly report, merged from the week's APPROVED daily reports ({@link WeeklyReportGenerator}).
     * Only the project's filing POC may ask. The week must pass the ordinary week rules (a Monday, not in the future, owed, not held
     * by another report; {@code excludeId} is the draft being edited), and every working day of it that is owed (not a holiday, not
     * excused) must have an approved daily report, whoever filed it. Otherwise nothing is generated and each day that is not ready is
     * named (409 RULES, code {@code week_not_ready}). Nothing is saved.
     */
    @Transactional(readOnly = true)
    public Generated generate(String email, DailyReportBody body, Long excludeId) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        LocalDate monday = DailyReportValidator.parseDate(body.date());
        if (monday == null) throw StatusReportRejection.rules(List.of(RuleIssue.of("not_monday", "Pick the Monday that starts the week.")));
        List<RuleIssue> rules = ruleIssues(user, project, monday, excludeId, false);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);

        LocalDate friday = monday.plusDays(4);
        Set<LocalDate> hol = holidayDates(monday, friday);
        Set<LocalDate> excused = store.excusedDates(project.getId(), monday, friday);
        Map<LocalDate, DailyReportCalendar.Filed> filed = store.liveStates(project.getId(), monday, friday);
        List<RuleIssue> notReady = new ArrayList<>();
        List<WeeklyReportGenerator.Day> days = new ArrayList<>();
        for (LocalDate d = monday; !d.isAfter(friday); d = d.plusDays(1)) {
            if (hol.contains(d) || excused.contains(d)) continue;   // nothing is owed for that day
            DailyReportCalendar.Filed f = filed.get(d);
            String day = DailyReportRules.describe(d);
            if (f == null) notReady.add(RuleIssue.of("week_not_ready", day + ": no daily report was filed for this day."));
            else if (!"APPROVED".equals(f.state())) notReady.add(RuleIssue.of("week_not_ready", day + ": the daily report " + notApproved(f.state()) + "."));
            else days.add(new WeeklyReportGenerator.Day(d, store.find(f.id()).orElseThrow(() -> forbidden(StatusReportPolicy.CANNOT_SEE)).body()));
        }
        if (!notReady.isEmpty()) throw StatusReportRejection.rules(notReady);
        return new Generated(stamped(WeeklyReportGenerator.generate(project.getId(), monday, days), user, project, monday), days.stream().map(WeeklyReportGenerator.Day::date).toList());
    }

    private static String notApproved(String state) {
        return switch (state) {
            case "SUBMITTED" -> "is waiting for approval";
            case "SENT_BACK" -> "was rejected and is not approved yet";
            default -> "is still a draft";
        };
    }

    /* ---------------------------------------------------------------------------------------------- writes */

    public SaveResult create(String email, DailyReportBody body) {
        store.requireSchema();
        AppUser user = actor(email);
        Project project = filingProject(user, body.projectId());
        LocalDate monday = DailyReportValidator.parseDate(body.date());
        body = stamped(body, user, project, monday);
        refuseUnstorable(body);
        if (monday != null) supersedeOrphanOrRefuse(user, project, monday, null);
        long id;
        try {
            id = store.insertWeekly(project.getId(), user.getId(), title(project.getName(), monday), body, DailyReportContent.hash(body));
        } catch (DuplicateKeyException e) {
            throw duplicateWeek(monday);
        }
        store.addEvent(project.getId(), id, user.getId(), "CREATE", null, "weekly " + monday);
        return new SaveResult(id, 0, WeeklyReportValidator.validate(body));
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
        LocalDate monday = DailyReportValidator.parseDate(body.date());
        DailyReportBody normalized = stamped(withProject(body, r.projectId()), user, project, monday);
        refuseUnstorable(normalized);
        if (monday != null) supersedeOrphanOrRefuse(user, project, monday, id);
        boolean saved;
        try {
            saved = store.updateWeekly(id, body.expectedVersion().intValue(), title(project.getName(), monday), normalized, DailyReportContent.hash(normalized));
        } catch (DuplicateKeyException e) {
            throw duplicateWeek(monday);
        }
        if (!saved) throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
        return new SaveResult(id, body.expectedVersion().intValue() + 1, WeeklyReportValidator.validate(normalized));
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

    /** "Use as new": a fresh Draft from a saved weekly report, with the week, status and the time-specific text cleared. The source is not touched. */
    public SaveResult copy(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport source = load(id);
        Project project = projects.findById(source.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        requireCanFile(user, project);
        policy.requireCanRead(user, project, source.ownerId());
        DailyReportBody copy = stamped(DailyReportContent.copyForReuse(withProject(source.body(), source.projectId())), user, project, null);
        long newId = store.insertWeekly(project.getId(), user.getId(), title(project.getName(), null), copy, DailyReportContent.hash(copy));
        store.addEvent(project.getId(), newId, user.getId(), "COPY", null, "from report " + id);
        return new SaveResult(newId, 0, WeeklyReportValidator.validate(copy));
    }

    public void submit(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        requireEditable(r);
        // SYNC-923: a rejected week must be changed before it goes back for approval
        if ("SENT_BACK".equals(r.state()) && RejectedContent.unchangedSinceRejection(store, id, r.body())) {
            throw StatusReportRejection.conflict(RejectedContent.CODE, RejectedContent.MESSAGE);
        }

        List<DailyReportIssue> issues = WeeklyReportValidator.validate(r.body());
        if (!issues.isEmpty()) throw StatusReportRejection.validation(issues);

        LocalDate monday = DailyReportValidator.parseDate(r.body().date());
        List<RuleIssue> rules = ruleIssues(user, project, monday, id, true);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);

        var same = store.weeklySameContent(project.getId(), DailyReportContent.hash(r.body()), id);
        if (same.isPresent()) {
            throw StatusReportRejection.conflict("DUPLICATE_CONTENT", "This report has exactly the same content as \"" + same.get().title()
                    + "\" (" + same.get().ownerName() + "). Update it with this week's real information before submitting.", same.get().id());
        }
        // Same routing as a Daily report: the approver is fixed here (the project's Team Lead, or the PM when the POC is the Team Lead).
        // A resubmission is routed the same way, whoever sent the week back, and markSubmitted restarts the escalation clock.
        AppUser approver = policy.approverFor(project, user.getId());
        if (approver == null) {
            throw StatusReportRejection.conflict("NO_APPROVER", "This project has no active Team Lead or Project Manager who can approve the report. Ask an administrator to fix the project.");
        }
        // "Prepared by", "Reviewed by" and the sprints are the server's: set again now, from the approver just chosen and the current plan.
        DailyReportBody stampedBody = stamped(r.body(), user, project, monday);
        if (!java.util.Objects.equals(stampedBody.preparedBy(), r.body().preparedBy()) || !java.util.Objects.equals(stampedBody.reviewedBy(), r.body().reviewedBy())
                || !java.util.Objects.equals(stampedBody.sprint(), r.body().sprint()) || !java.util.Objects.equals(stampedBody.sprintStart(), r.body().sprintStart())
                || !java.util.Objects.equals(stampedBody.sprintEnd(), r.body().sprintEnd())) {
            if (!store.updateWeekly(id, r.version(), r.title(), stampedBody, DailyReportContent.hash(stampedBody))) {
                throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
            }
            r = load(id);
        }
        if (!store.markSubmitted(id, r.version(), approver.getId())) {
            throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed or locked since you opened it. Reload it.");
        }
        int submission = store.countEvents(id, "SUBMIT") + 1;   // 1 = the first submit; above 1 the week was sent back and is back again
        store.addEvent(project.getId(), id, user.getId(), "SUBMIT", null, r.title());
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.SUBMITTED, id, project.getId(), user.getId(), user.getFullName(),
                r.ownerId(), r.ownerName(), r.title(), null, approver.getId(), true, submission, null));
    }

    /**
     * The POC takes back a submitted weekly report that nobody has decided yet: SUBMITTED -> DRAFT. Same rules as the Daily one: only the
     * report's owner while still the project's filing POC (403), nothing but a submitted report (409), recorded as a WITHDRAW event.
     */
    public void withdraw(String email, long id) {
        store.requireSchema();
        AppUser user = actor(email);
        StoredReport r = load(id);
        Project project = ownFilingProject(user, r);
        if (r.superseded()) throw StatusReportRejection.conflict("SUPERSEDED", "This report was replaced by a newer report for the same week and is read-only.");
        if (!"SUBMITTED".equals(r.state())) {
            throw StatusReportRejection.conflict("BAD_STATE", "APPROVED".equals(r.state()) ? "This report is approved and cannot be withdrawn."
                    : "SENT_BACK".equals(r.state()) ? "This report was sent back, so you can edit it and submit it again." : "Only a submitted report can be withdrawn.");
        }
        if (!store.markWithdrawn(id, r.version())) {
            throw StatusReportRejection.conflict("ALREADY_DECIDED", "This report was decided or changed just now, so it can no longer be withdrawn. Reload it.");
        }
        store.addEvent(project.getId(), id, user.getId(), "WITHDRAW", null, r.title());
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.WITHDRAWN, id, project.getId(), user.getId(), user.getFullName(),
                r.ownerId(), r.ownerName(), r.title(), null, true));
    }

    /* --------------------------------------------------------------------------------------------- helpers */

    private AppUser actor(String email) {
        return users.findByEmailAndDeletedAtIsNull(email).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
    }

    private static ResponseStatusException forbidden(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, message);
    }

    /** Only the project's valid filing POC files; no system role is exempt (Admin and Super Admin are read-only). */
    private void requireCanFile(AppUser user, Project project) {
        policy.requireFilingPoc(user, project);
    }

    private static long pocId(Project project) {
        return project.getStatusReportPocId() == null ? -1L : project.getStatusReportPocId();
    }

    /** The project the body names, after the one gate that comes first: the caller must be its valid filing POC (403). */
    private Project filingProject(AppUser user, Long projectId) {
        Project project = projectId == null ? null : projects.findById(projectId).orElse(null);
        if (project == null) {
            if (projectId == null) throw StatusReportRejection.validation(List.of(
                    new DailyReportIssue("details.project", DailyReportValidator.S_DETAILS, "Project", "Project is required", false)));
            throw forbidden(StatusReportPolicy.NOT_POC); // same answer for an unknown id: it cannot be used to probe
        }
        requireCanFile(user, project);
        return project;
    }

    /** A WEEKLY report by id; a Daily report's id is "not found" here, so the two never mix. */
    private StoredReport load(long id) {
        return store.find(id).filter(r -> "WEEKLY".equals(r.reportType()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found"));
    }

    /** For a report that exists: the caller must be the project's valid filing POC AND the report's owner. */
    private Project ownFilingProject(AppUser user, StoredReport r) {
        Project project = projects.findById(r.projectId()).orElseThrow(() -> forbidden(StatusReportPolicy.NOT_POC));
        requireCanFile(user, project);
        if (r.ownerId() != user.getId()) throw forbidden(StatusReportPolicy.NOT_POC);
        return project;
    }

    private static void requireEditable(StoredReport r) {
        if (r.superseded()) throw StatusReportRejection.conflict("SUPERSEDED", "This report was replaced by a newer report for the same week and is read-only.");
        if (!"DRAFT".equals(r.state()) && !"SENT_BACK".equals(r.state())) {
            throw StatusReportRejection.conflict("BAD_STATE", "APPROVED".equals(r.state())
                    ? "This report is approved and can no longer be changed."
                    : "This report is waiting for approval and cannot be changed.");
        }
    }

    private static void refuseUnstorable(DailyReportBody body) {
        List<DailyReportIssue> format = WeeklyReportValidator.formatIssues(body);
        if (!format.isEmpty()) throw StatusReportRejection.validation(format);
    }

    /**
     * Prepared by is the caller and Reviewed by the person who will review the report (the Team Lead, or the PM when the POC is the Team
     * Lead), exactly as for a Daily report; the sprint number and dates are the PM's plan for the week (two sprints when the week
     * crosses a sprint boundary). All of these are the server's to set, so whatever a client sent is ignored. {@code monday} may be null.
     */
    private DailyReportBody stamped(DailyReportBody b, AppUser user, Project project, LocalDate monday) {
        AppUser reviewer = policy.approverFor(project, user.getId());
        WeeklySprints w = WeeklySprints.of(store.sprintPlan(project.getId()), monday);
        DailyReportBody p = b.withPeople(user.getFullName(), reviewer == null ? null : reviewer.getFullName());
        return new DailyReportBody(p.projectId(), w.sprint(), w.start(), w.end(), p.date(), p.preparedBy(), p.reviewedBy(), p.status(), p.summary(),
                p.scope(), p.devSummary(), p.qaSummary(), p.tests(), p.defects(), p.blockers(), p.plan(), p.expectedVersion());
    }

    private static DailyReportBody withProject(DailyReportBody b, long projectId) {
        return new DailyReportBody(projectId, b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(), b.status(),
                b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), b.expectedVersion());
    }

    private static StatusReportRejection duplicateWeek(LocalDate monday) {
        return StatusReportRejection.rules(List.of(new RuleIssue("duplicate", "A weekly report for "
                + (monday == null ? "this week" : WeeklyReportRules.describe(monday)) + " already exists. Open that report instead of creating another.", null, null)));
    }

    private Set<LocalDate> holidayDates(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) return Set.of();
        return holidays.findByHolidayDateBetween(from, to).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
    }

    /**
     * Runs the week rules for {@code monday}; {@code forSubmit} also requires that the filing window has opened. A week may be FILED from
     * the project's own first full week (the Monday on or after its reporting start), however far back: the global
     * {@code owed-from} date only decides what the board, the calendar and the reminders call "owed", so an older week whose daily
     * reports are all approved can still be built and filed.
     */
    private List<RuleIssue> ruleIssues(AppUser user, Project project, LocalDate monday, Long excludeId, boolean forSubmit) {
        LocalDate today = clock.today();
        LocalDate firstOwed = WeeklySettings.mondayOnOrAfter(window.from(project, today));
        LocalDate friday = monday.plusDays(4);
        Set<LocalDate> hol = holidayDates(monday, friday);
        Set<LocalDate> excused = store.excusedDates(project.getId(), monday, friday);
        DailyReportCalendar.Filed holder = store.weeklyHolder(project.getId(), monday, excludeId).orElse(null);
        return WeeklyReportRules.check(monday, today, firstOwed, hol, excused, holder, pocId(project), forSubmit);
    }

    /** Runs the rules for a dated save; if the only thing holding the week is an orphan, supersedes it. */
    private void supersedeOrphanOrRefuse(AppUser user, Project project, LocalDate monday, Long selfId) {
        List<RuleIssue> rules = ruleIssues(user, project, monday, selfId, false);
        if (!rules.isEmpty()) throw StatusReportRejection.rules(rules);
        DailyReportCalendar.Filed holder = store.weeklyHolder(project.getId(), monday, selfId).orElse(null);
        if (holder != null) { // by the rules above it can only be an orphan (a previous POC's Draft / Sent back)
            store.supersede(holder.id());
            store.addEvent(project.getId(), holder.id(), user.getId(), "SUPERSEDE", null, "replaced for week " + monday);
        }
    }

    private String decidedByName(StoredReport r) {
        return r.decidedBy() == null ? null : users.findById(r.decidedBy()).map(AppUser::getFullName).orElse(null);
    }

    /** Late: submitted after the end of the following Monday, or (still unsubmitted) past it today. Submission side only. */
    private boolean late(StoredReport r) {
        if (r.periodDate() == null) return false;
        LocalDate monday = r.periodDate().minusDays(4);
        LocalDate when = r.submittedAt() != null ? r.submittedAt().atZone(clock.zone()).toLocalDate() : clock.today();
        return when.isAfter(WeeklyReportCalendar.dueBy(monday));
    }

    private Report toDto(StoredReport r, AppUser user, Project project) {
        boolean mine = r.ownerId() == user.getId();
        boolean may = policy.isFilingPoc(user, project);
        String reason = null;
        if (r.superseded()) reason = "SUPERSEDED";
        else if (!"DRAFT".equals(r.state()) && !"SENT_BACK".equals(r.state())) reason = "LOCKED";
        else if (!mine) reason = "NOT_OWNER";
        else if (!may) reason = "NOT_POC";
        return new Report(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), mine, r.state(), r.title(), r.version(),
                r.superseded(), reason == null, reason, r.body(), r.periodDate() == null ? null : r.periodDate().minusDays(4), r.periodDate(), late(r),
                r.reviewComment(), r.submittedAt(), r.decidedAt(), decidedByName(r), clock.zone().getId(), r.updatedAt(),
                mine && may && !r.superseded() && "SUBMITTED".equals(r.state()));   // its owner, who is still the POC, while nobody has decided it
    }
}
