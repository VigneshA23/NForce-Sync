package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.businessrules.ShiftDefinition;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.businessrules.ShiftSchedule;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.notification.NotificationDates;
import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reminds a project's Status Report POC that the Daily report for a working day has not been submitted, once that day's shift cutoff
 * has passed. Only the POC who owes the report is told, never every employee (the EOD reminder already covers those).
 *
 * <p><b>When</b>: the cutoff is the POC's own shift cutoff, {@code shift end + eod_cutoff_hours} ({@link ShiftSchedule#cutoffAt}),
 * the same deadline the EOD reminder uses, so the two never disagree about "late". A cutoff is acted on within the 15-minute tick
 * after it passes, with a 2-hour catch-up so a restart still sends it. A POC with no shift or no cutoff has no deadline to miss and
 * is not reminded.
 *
 * <p><b>Which days</b>: the days the Daily calendar says are owed: on or after the project's first owed day,
 * a working day (not a weekend or a company holiday) and not excused by an Admin. A report that is SUBMITTED or APPROVED covers the
 * day; a draft, a sent-back report or nothing at all does not.
 *
 * <p><b>Who</b>: the project's stored POC, only while {@link StatusReportPolicy#isFilingPoc} says they may still file. One
 * notification per POC per work date, listing every project they owe that day. Idempotent without a table: a POC who already has this
 * notification since that cutoff is skipped, so a repeating tick or a restart never sends twice.
 *
 * <p><b>On by default</b> (SYNC-875: it used to be opt-in and so never ran; {@code app.status-reports.daily.reminders.enabled=false} turns it off), like the EOD reminder. Every
 * failure is caught and logged; nothing here can break a request.
 */
@Component
@ConditionalOnProperty(name = DailyReportReminder.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
public class DailyReportReminder {

    public static final String ENABLED_PROPERTY = "app.status-reports.daily.reminders.enabled";
    public static final String TYPE = "STATUS_REPORT_DAILY_MISSING";
    /** Where the notification leads: the Status Report page, whose calendar shows the missing day. */
    public static final String LINK = "/status-report";

    private static final Logger log = LoggerFactory.getLogger(DailyReportReminder.class);

    /** Wider than the 15-minute tick so a restart still catches up; far below the 24 hours between two cutoffs. */
    private static final Duration CATCH_UP = Duration.ofHours(2);
    /** A shift ending after midnight plus a cutoff can land up to two days after the work date. */
    private static final int WORK_DATE_LOOKBACK_DAYS = 2;

    private final ProjectRepository projects;
    private final AppUserRepository users;
    private final HolidayRepository holidays;
    private final ShiftDefinitionRepository shifts;
    private final BusinessClock clock;
    private final StatusReportPolicy policy;
    private final StatusReportStore store;
    private final ReportingWindow window;
    private final NotificationService notifications;
    private final NotificationRepository notificationRepository;
    private final TransactionTemplate tx;
    /** POCs already logged as having no shift (once per process, so a 15-minute tick does not repeat the line). */
    private final Set<Long> noShiftLogged = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public DailyReportReminder(ProjectRepository projects, AppUserRepository users, HolidayRepository holidays,
                               ShiftDefinitionRepository shifts, BusinessClock clock, StatusReportPolicy policy,
                               StatusReportStore store, ReportingWindow window, NotificationService notifications,
                               NotificationRepository notificationRepository, PlatformTransactionManager transactionManager) {
        this.projects = projects;
        this.users = users;
        this.holidays = holidays;
        this.shifts = shifts;
        this.clock = clock;
        this.policy = policy;
        this.store = store;
        this.window = window;
        this.notifications = notifications;
        this.notificationRepository = notificationRepository;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Every 15 minutes, business zone. Never throws. */
    @Scheduled(cron = "0 */15 * * * *", zone = "${app.business-zone:" + BusinessClock.DEFAULT_ZONE + "}")
    public void tick() {
        try {
            // one transaction around the pass: the project and user lookups read lazy associations, and this is not a request
            Integer sent = tx.execute(status -> run(clock.now()));
            if (sent != null && sent > 0) log.info("Daily status report reminders: {} sent", sent);
        } catch (Exception e) {
            log.error("Daily status report reminders failed: {}", e.toString(), e);
        }
    }

    /** One pass at {@code now} (business time); returns how many notifications were sent. Public so it is testable without the scheduler. */
    public int run(LocalDateTime now) {
        store.requireSchema();
        LocalDate today = now.toLocalDate();
        LocalDate earliest = today.minusDays(WORK_DATE_LOOKBACK_DAYS);
        Set<LocalDate> holidayDates = holidays.findByHolidayDateBetween(earliest, today).stream()
                .map(Holiday::getHolidayDate).collect(Collectors.toSet());

        // (poc, work date) -> the projects they owe that day, with the cutoff that just passed for them
        Map<String, Due> due = new LinkedHashMap<>();
        for (Long projectId : projects.findProjectIdsWithPoc()) {
            try {
                Project project = projects.findById(projectId).orElse(null);
                if (project == null || project.getStatusReportPocId() == null) continue;
                AppUser poc = users.findById(project.getStatusReportPocId()).orElse(null);
                if (poc == null || !policy.isFilingPoc(poc, project)) continue;           // only a POC who may still file today
                ShiftDefinition shift = poc.getShiftId() == null ? null : shifts.findById(poc.getShiftId()).orElse(null);
                if (shift == null) {                                                         // no shift: no cutoff to have missed
                    if (noShiftLogged.add(poc.getId())) {
                        log.warn("Daily reminder: POC {} of project {} has no shift assigned, so no daily reminder can be sent to them", poc.getId(), projectId);
                    }
                    continue;
                }
                for (int back = 0; back <= WORK_DATE_LOOKBACK_DAYS; back++) {
                    LocalDate workDate = today.minusDays(back);
                    // SYNC-875: the first owed day is judged for THIS work date. A project with no start date owes from "today", and for a late
                    // shift the cutoff of the 14th falls after midnight, on the 15th: judged against the 15th, the 14th looked like it was
                    // before the first owed day and its reminder was never sent.
                    LocalDate from = window.from(project, workDate);
                    LocalDateTime cutoffAt = ShiftSchedule.cutoffAt(shift, workDate);
                    if (cutoffAt == null || cutoffAt.isAfter(now) || cutoffAt.isBefore(now.minus(CATCH_UP))) continue;
                    Set<LocalDate> excused = store.excusedDates(project.getId(), workDate, workDate);
                    if (!isOwed(workDate, from, holidayDates, excused)) continue;   // weekend, holiday, excused, or before the start
                    if (DailyReportCalendar.counts(store.liveHolder(project.getId(), workDate, null).orElse(null))) continue;   // already submitted
                    due.computeIfAbsent(poc.getId() + "|" + workDate, k -> new Due(poc.getId(), workDate, cutoffAt, shift.getName()))
                            .projectNames.add(project.getName());
                }
            } catch (Exception e) {
                log.error("Daily reminder: project {} skipped: {}", projectId, e.toString());
            }
        }

        int sent = 0;
        for (Due d : due.values()) {
            OffsetDateTime cutoffInstant = clock.toOffset(d.cutoffAt);
            if (notificationRepository.existsByUserIdAndTypeAndCreatedAtAfter(d.pocId, TYPE, cutoffInstant)) continue;   // already told for this cutoff
            String names = String.join(", ", d.projectNames);
            String day = NotificationDates.format(d.workDate);
            String title = clip("Daily report missing for " + day + ": " + names, 200);
            String message = "You have not submitted the Daily report for " + day + " (" + names + "). It is past the " + d.shiftName
                    + " cutoff. Please submit it.";
            notifications.send(d.pocId, TYPE, title, message, LINK);
            sent++;
        }
        return sent;
    }

    /**
     * A report is owed for this day: on or after the project's first owed day, a working day (not a weekend or a company holiday) and
     * not excused by an Admin. The same rule the Daily calendar uses, written out here so this job depends only on
     * {@link DailyReportCalendar#isWorkingDay}.
     */
    private static boolean isOwed(LocalDate day, LocalDate from, Set<LocalDate> holidays, Set<LocalDate> excused) {
        return !day.isBefore(from) && DailyReportCalendar.isWorkingDay(day, holidays) && !excused.contains(day);
    }

    private static final class Due {
        final long pocId;
        final LocalDate workDate;
        final LocalDateTime cutoffAt;
        final String shiftName;
        final List<String> projectNames = new ArrayList<>();

        Due(long pocId, LocalDate workDate, LocalDateTime cutoffAt, String shiftName) {
            this.pocId = pocId;
            this.workDate = workDate;
            this.cutoffAt = cutoffAt;
            this.shiftName = shiftName;
        }
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
