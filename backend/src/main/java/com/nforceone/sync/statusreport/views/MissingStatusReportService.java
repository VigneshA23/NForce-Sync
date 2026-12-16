package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.businessrules.ShiftDefinition;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.businessrules.ShiftSchedule;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.notification.NotificationDates;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.org.Designation;
import com.nforceone.sync.org.DesignationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar;
import com.nforceone.sync.statusreport.daily.ReportingWindow;
import com.nforceone.sync.statusreport.daily.StatusReportPolicy;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.RemindResult;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Response;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Row;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Tiles;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Option;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * "Missing status reports" for a Team Lead (the projects they lead) and a PM (the projects they manage): which projects' POCs have not filed
 * the Daily report on some working days, and a reminder to those POCs. Same scope as {@link ScopedStatusReportService} (own projects only, else 403).
 *
 * <h3>A day is MISSED when all of these hold</h3>
 * <ul>
 *   <li>it is owed: on or after the project's first owed day (SYNC-881: a POC reassignment does not reset it, so days the previous POC
 *       missed stay listed and are reminded to the current POC), a working day (no weekend, no Sync holiday), and not excused
 *       (an approved waiver, {@code status_report_excuse});</li>
 *   <li>it is overdue: strictly before today, or today only once the POC's shift cutoff has passed ({@link ShiftSchedule#isPastDue}), so
 *       a report is never called missing while the POC can still file it;</li>
 *   <li>no live report holds it in a SUBMITTED, APPROVED or SENT_BACK state (filed = submitted, whatever happened to it afterwards); a
 *       draft, or nothing, is missing.</li>
 * </ul>
 * Status: MISSING when every owed, overdue day in the range is missed, AT_RISK when only some are. A project whose POC cannot file today
 * (inactive, not allocated, project not ACTIVE) is not listed: that is a coverage problem, not a missed report.
 *
 * <h3>Reminders</h3>
 * One notification to the POC naming the project and the missing dates, at most ONCE per project per business day by anyone (the V125 lock), or, once V126 is applied (SYNC-911), once per missing DAY per business day, so different days can be sent one after another,
 * written to the status-report audit trail with the sender, the POC, the project and the dates.
 */
@Service
@Transactional
public class MissingStatusReportService {

    public static final String TYPE = "STATUS_REPORT_MISSING_REMINDER";
    public static final String LINK = "/status-report";
    public static final String AUDIT_ACTION = "MISSING_REMINDER";
    public static final int MAX_RANGE_DAYS = 366;
    private static final int MAX_DATES_IN_MESSAGE = 10;

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final HolidayRepository holidays;
    private final ShiftDefinitionRepository shifts;
    private final DesignationRepository designations;
    private final BusinessClock clock;
    private final ReportingWindow window;
    private final StatusReportPolicy policy;
    private final StatusReportStore store;
    private final NotificationService notifications;
    private final MissingStatusReportRepository repo;
    private final ScopedStatusReportService scoped;

    public MissingStatusReportService(AppUserRepository users, ProjectRepository projects, HolidayRepository holidays, ShiftDefinitionRepository shifts,
                                      DesignationRepository designations, BusinessClock clock, ReportingWindow window, StatusReportPolicy policy,
                                      StatusReportStore store, NotificationService notifications, MissingStatusReportRepository repo,
                                      ScopedStatusReportService scoped) {
        this.users = users;
        this.projects = projects;
        this.holidays = holidays;
        this.shifts = shifts;
        this.designations = designations;
        this.clock = clock;
        this.window = window;
        this.policy = policy;
        this.store = store;
        this.notifications = notifications;
        this.repo = repo;
        this.scoped = scoped;
    }

    /* ----------------------------------------------------------------------------------------------- the list */

    @Transactional(readOnly = true)
    public Response list(String email, String role, Filters f) {
        String r = ScopedStatusReportService.role(role);
        store.requireSchema();
        AppUser actor = actor(email);
        return build(actor, r, f);
    }

    private Response build(AppUser actor, String role, Filters f) {
        Set<Long> scope = scoped.scope(actor, role);
        if (scope.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        if (f.project() != null && !scope.contains(f.project())) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);

        LocalDateTime now = clock.now();
        LocalDate today = now.toLocalDate();
        LocalDate from = f.from();
        LocalDate to = f.to();
        if (from == null || to == null) throw StatusReportRejection.unprocessable("RANGE_REQUIRED", "From and To are both required.");
        if (to.isBefore(from)) throw StatusReportRejection.unprocessable("BAD_RANGE", "To cannot be before From.");
        if (from.plusDays(MAX_RANGE_DAYS).isBefore(to)) throw StatusReportRejection.unprocessable("RANGE_TOO_LONG", "The range can be at most " + MAX_RANGE_DAYS + " days.");
        LocalDate until = to.isAfter(today) ? today : to;   // nothing is missing for a day that has not happened

        List<Project> inScope = new ArrayList<>();
        for (Project p : projects.findAllById(scope)) if (p != null) inScope.add(p);
        inScope.sort(Comparator.comparing(Project::getName, String.CASE_INSENSITIVE_ORDER));
        List<Option> options = inScope.stream().map(p -> new Option(p.getId(), p.getName())).toList();

        List<Row> rows = new ArrayList<>();
        if (!from.isAfter(until)) {
            Set<LocalDate> holidayDates = holidays.findByHolidayDateBetween(from, until).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
            Map<Long, Long> pocByProject = new HashMap<>();
            for (Project p : inScope) if (p.getStatusReportPocId() != null && (f.project() == null || f.project().equals(p.getId()))) pocByProject.put(p.getId(), p.getStatusReportPocId());
            Map<Long, AppUser> pocs = new HashMap<>();
            for (Long id : new HashSet<>(pocByProject.values())) users.findById(id).ifPresent(u -> pocs.put(id, u));
            Map<Long, String> titles = designations.findAllById(pocs.values().stream().map(AppUser::getDesignationId).filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                    .stream().collect(Collectors.toMap(Designation::getId, Designation::getTitle, (a, b) -> a));

            for (Project p : inScope) {
                Long pocId = pocByProject.get(p.getId());
                if (pocId == null) continue;
                AppUser poc = pocs.get(pocId);
                if (poc == null || !policy.isFilingPoc(poc, p)) continue;            // a POC who cannot file today: a coverage problem, not a missed report
                if (!matches(f.q(), poc)) continue;
                Row row = row(p, poc, titles.get(poc.getDesignationId()), from, until, now, holidayDates);
                if (row != null) rows.add(row);
            }
        }
        rows.sort(Comparator.comparingInt(Row::missedDays).reversed().thenComparing(Row::projectName, String.CASE_INSENSITIVE_ORDER));

        Map<Long, Instant> reminded = repo.remindedAt(rows.stream().map(Row::projectId).toList(), today);
        List<Row> out = rows.stream().map(x -> reminded.containsKey(x.projectId()) ? withReminded(x, reminded.get(x.projectId())) : x).toList();

        int missingDays = out.stream().mapToInt(Row::missedDays).sum();
        int atRisk = (int) out.stream().filter(x -> MissingStatusReportDtos.AT_RISK.equals(x.status())).count();
        int pocCount = (int) out.stream().map(Row::pocId).distinct().count();
        return new Response(role, from, until, pocCount, missingDays, new Tiles(out.size(), missingDays, atRisk, out.size() - atRisk), out, options);
    }

    private Row row(Project p, AppUser poc, String designation, LocalDate from, LocalDate until, LocalDateTime now, Set<LocalDate> holidayDates) {
        LocalDate today = now.toLocalDate();
        LocalDate owedFrom = window.from(p, today);   // SYNC-881: a POC reassignment does not move this; the days the previous POC missed stay listed
        LocalDate start = from.isAfter(owedFrom) ? from : owedFrom;
        if (start.isAfter(until)) return null;

        ShiftDefinition shift = poc.getShiftId() == null ? null : shifts.findById(poc.getShiftId()).orElse(null);
        Set<LocalDate> excused = store.excusedDates(p.getId(), start, until);
        Map<LocalDate, DailyReportCalendar.Filed> live = store.liveStates(p.getId(), start, until);

        int working = 0;
        List<LocalDate> missed = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(until); d = d.plusDays(1)) {
            if (!DailyReportCalendar.isOwed(d, owedFrom, holidayDates, excused)) continue;
            if (!ShiftSchedule.isPastDue(d, shift, now)) continue;                      // today before the cutoff: the POC can still file it
            working++;
            if (!filed(live.get(d))) missed.add(d);
        }
        if (missed.isEmpty()) return null;
        int pct = Math.round(missed.size() * 100f / working);
        String status = missed.size() == working ? MissingStatusReportDtos.MISSING : MissingStatusReportDtos.AT_RISK;
        return new Row(p.getId(), p.getName(), poc.getId(), poc.getFullName(), designation, poc.getEmployeeCode(), missed.size(), working, pct, status,
                List.copyOf(missed), null);
    }

    /** Submitted, approved or sent back: the day counts as filed. A draft (or nothing) does not. */
    private static boolean filed(DailyReportCalendar.Filed f) {
        return f != null && ("SUBMITTED".equals(f.state()) || "APPROVED".equals(f.state()) || "SENT_BACK".equals(f.state()));
    }

    private static boolean matches(String q, AppUser poc) {
        if (q == null || q.isBlank()) return true;
        String needle = q.trim().toLowerCase(Locale.ROOT);
        return (poc.getFullName() != null && poc.getFullName().toLowerCase(Locale.ROOT).contains(needle))
                || (poc.getEmployeeCode() != null && poc.getEmployeeCode().toLowerCase(Locale.ROOT).contains(needle));
    }

    private static Row withReminded(Row r, Instant at) {
        return new Row(r.projectId(), r.projectName(), r.pocId(), r.pocName(), r.designation(), r.employeeCode(), r.missedDays(), r.workingDays(),
                r.missedPct(), r.status(), r.dates(), at);
    }

    /* ----------------------------------------------------------------------------------------------- remind */

    /** Reminds ONE project's POC. 409 when nothing is missing there or the POC was already reminded today. */
    public RemindResult remind(String email, String role, long projectId, Filters f) {
        return remind(email, role, projectId, f, null);
    }

    /**
     * SYNC-874: {@code dates} = the missing days the sender picked in the calendar; null or empty = every missing day in the range (the old
     * behaviour). Every picked day must be one of the days the server itself finds missing: anything else is a 422, so a reminder can never
     * name a day that is not owed.
     */
    public RemindResult remind(String email, String role, long projectId, Filters f, List<LocalDate> dates) {
        String r = ScopedStatusReportService.role(role);
        store.requireSchema();
        AppUser actor = actor(email);
        repo.requireReminderTable();
        Row row = build(actor, r, new Filters(projectId, null, f.from(), f.to())).rows().stream().filter(x -> x.projectId() == projectId).findFirst()
                .orElseThrow(() -> StatusReportRejection.conflict("NOTHING_MISSING", "No Daily status report is missing for this project in this date range."));
        boolean perDate = repo.hasDateTable();     // V126 (SYNC-911): a reminder is blocked per missing DAY, not per project
        if (!perDate && row.remindedAt() != null) throw StatusReportRejection.conflict("ALREADY_REMINDED", "This POC was already reminded today.");
        if (dates != null && !dates.isEmpty()) {
            java.util.Set<LocalDate> picked = new java.util.TreeSet<>(dates);
            if (!new java.util.HashSet<>(row.dates()).containsAll(picked)) {
                throw StatusReportRejection.unprocessable("BAD_DATES", "Pick only days that are missing for this project in the date range.");
            }
            row = new Row(row.projectId(), row.projectName(), row.pocId(), row.pocName(), row.designation(), row.employeeCode(), row.missedDays(),
                    row.workingDays(), row.missedPct(), row.status(), List.copyOf(picked), row.remindedAt());
        }
        if (perDate && dates != null && !dates.isEmpty()) {
            // days the sender picked by hand: none of them may have been reminded today already (said by name, so they can unpick them)
            java.util.Set<LocalDate> already = new java.util.TreeSet<>(repo.remindedDates(projectId, clock.today()));
            already.retainAll(row.dates());
            if (!already.isEmpty()) {
                throw StatusReportRejection.conflict("ALREADY_REMINDED", "This POC was already reminded today about " + datesText(List.copyOf(already)) + ". Unselect those days and send the rest.");
            }
        }
        if (!send(actor, r, row)) throw StatusReportRejection.conflict("ALREADY_REMINDED", "This POC was already reminded today" + (perDate ? " about every one of these days." : "."));
        return new RemindResult(1, 0);
    }

    /** Reminds every POC in the filtered list who has not been reminded today for that project; the rest are counted, not sent twice. */
    public RemindResult remindAll(String email, String role, Filters f) {
        String r = ScopedStatusReportService.role(role);
        store.requireSchema();
        AppUser actor = actor(email);
        repo.requireReminderTable();
        List<Row> rows = build(actor, r, f).rows();           // re-run here: the page's own list is never trusted
        int sent = 0;
        int skipped = 0;
        for (Row row : rows) {
            if ((repo.hasDateTable() || row.remindedAt() == null) && send(actor, r, row)) sent++; else skipped++;
        }
        return new RemindResult(sent, skipped);
    }

    /** Takes today's lock, then notifies and audits. False when someone else already reminded this project today. */
    private boolean send(AppUser actor, String role, Row row) {
        LocalDate today = clock.today();
        String dates = datesText(row.dates());
        if (repo.hasDateTable()) {
            // SYNC-911: only the days not already reminded today are sent; none left = nothing to send
            List<LocalDate> fresh = repo.lockDates(row.projectId(), today, row.pocId(), actor.getId(), row.dates(), datesText(row.dates()));
            if (fresh.isEmpty()) return false;
            dates = datesText(fresh);
        } else if (!repo.tryLock(row.projectId(), today, row.pocId(), actor.getId(), dates)) {
            return false;
        }
        String title = "Missing status reports: " + row.projectName();
        String message = actor.getFullName() + " reminded you: the Daily status report for " + row.projectName() + " is missing for " + dates + ". Please submit it.";
        notifications.send(row.pocId(), TYPE, title, message, LINK);
        store.addEvent(row.projectId(), null, actor.getId(), AUDIT_ACTION, role, "Reminded " + row.pocName() + " about " + row.projectName() + ": " + dates);
        return true;
    }

    /** "02-12-2026, 03-12-2026 and 4 more": the notification stays readable for a long gap, the audit line names the same text. */
    public static String datesText(List<LocalDate> dates) {
        List<String> shown = dates.stream().limit(MAX_DATES_IN_MESSAGE).map(NotificationDates::format).toList();
        String text = String.join(", ", shown);
        return dates.size() > MAX_DATES_IN_MESSAGE ? text + " and " + (dates.size() - MAX_DATES_IN_MESSAGE) + " more" : text;
    }

    private AppUser actor(String email) {
        AppUser u = users.findByEmailAndDeletedAtIsNull(email).orElse(null);
        if (!StatusReportPolicy.isActive(u)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        return u;
    }
}
