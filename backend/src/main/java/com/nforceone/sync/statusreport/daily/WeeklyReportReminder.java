package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reminds the project's Status Report POC that a weekly report is due. (There is no daily "you have not filed" reminder to copy: the
 * daily notifications are event-driven only.) Decided: the reminder goes ONLY to the POC who owes the report, never to all employees.
 *
 * <p><b>Two stages</b> (business zone, {@link BusinessClock}):
 * <ul>
 *   <li>{@code STATUS_REPORT_WEEKLY_DUE}: on the week's last working day (normally Friday), from {@code friday-at} (default 16:30),
 *       for THIS week, which has just opened;</li>
 *   <li>{@code STATUS_REPORT_WEEKLY_LAST_CALL}: on the Monday after, from {@code monday-at} (default 09:30), for LAST week, if it is
 *       still unfiled: the report is due by the end of that Monday.</li>
 * </ul>
 * A week counts as unfiled until it is SUBMITTED or APPROVED (a draft, a sent-back report or nothing at all all owe it).
 *
 * <p><b>Who owes it</b>: the project's stored POC, only while {@link StatusReportPolicy#isFilingPoc} still says they may file today;
 * the week must be owed (not before {@link WeeklySettings}' first owed week, and not all holidays / excused). One notification per POC
 * per stage per day, listing every project and week they owe. It is idempotent without a new table: a POC who already has a notification
 * of that stage's type since the start of today's business day is skipped, so a restart or the 15-minute tick repeating never sends twice.
 *
 * <p><b>Off by default</b> ({@code app.status-reports.weekly.reminders.enabled=true} turns it on): this is the second step of the weekly
 * report, enabled deliberately once the submission side is in use. Every failure is caught and logged; nothing here can break a request.
 */
@Component
@ConditionalOnProperty(name = WeeklyReportReminder.ENABLED_PROPERTY, havingValue = "true")
public class WeeklyReportReminder {

    public static final String ENABLED_PROPERTY = "app.status-reports.weekly.reminders.enabled";
    public static final String TYPE_DUE = "STATUS_REPORT_WEEKLY_DUE";
    public static final String TYPE_LAST_CALL = "STATUS_REPORT_WEEKLY_LAST_CALL";
    /** Where the notification leads: the Weekly tab of the Status Report page. */
    public static final String LINK = "/status-report?tab=weekly";

    private static final Logger log = LoggerFactory.getLogger(WeeklyReportReminder.class);
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private enum Stage { DUE, LAST_CALL }

    private final ProjectRepository projects;
    private final AppUserRepository users;
    private final HolidayRepository holidays;
    private final BusinessClock clock;
    private final StatusReportPolicy policy;
    private final StatusReportStore store;
    private final ReportingWindow window;
    private final WeeklySettings settings;
    private final NotificationService notifications;
    private final NotificationRepository notificationRepository;
    private final TransactionTemplate tx;
    private final LocalTime fridayAt;
    private final LocalTime mondayAt;

    public WeeklyReportReminder(ProjectRepository projects, AppUserRepository users, HolidayRepository holidays, BusinessClock clock,
                                StatusReportPolicy policy, StatusReportStore store, ReportingWindow window, WeeklySettings settings,
                                NotificationService notifications, NotificationRepository notificationRepository, PlatformTransactionManager transactionManager,
                                @Value("${app.status-reports.weekly.reminders.friday-at:16:30}") String fridayAt,
                                @Value("${app.status-reports.weekly.reminders.monday-at:09:30}") String mondayAt) {
        this.projects = projects;
        this.users = users;
        this.holidays = holidays;
        this.clock = clock;
        this.policy = policy;
        this.store = store;
        this.window = window;
        this.settings = settings;
        this.notifications = notifications;
        this.notificationRepository = notificationRepository;
        this.tx = new TransactionTemplate(transactionManager);
        this.fridayAt = LocalTime.parse(fridayAt.trim());
        this.mondayAt = LocalTime.parse(mondayAt.trim());
    }

    /** Every 15 minutes, business zone; the time-of-day rules above decide whether anything is due. Never throws. */
    @Scheduled(cron = "0 */15 * * * *", zone = "${app.business-zone:" + BusinessClock.DEFAULT_ZONE + "}")
    public void tick() {
        try {
            // one transaction around the whole pass: the project and user lookups read lazy associations, and this is not a request
            Integer sent = tx.execute(status -> run(clock.now()));
            if (sent != null && sent > 0) log.info("Weekly status report reminders: {} sent", sent);
        } catch (Exception e) {
            log.error("Weekly status report reminders failed: {}", e.toString(), e);
        }
    }

    /** One pass at {@code now} (business time); returns how many notifications were sent. Public so it is testable without the scheduler. */
    public int run(LocalDateTime now) {
        store.requireSchema();
        LocalDate today = now.toLocalDate();
        LocalTime time = now.toLocalTime();
        LocalDate thisMonday = WeeklySettings.mondayOf(today);

        int sent = 0;
        // DUE: the last working day of this week, from the Friday time
        Set<LocalDate> thisWeekHolidays = holidayDates(thisMonday, thisMonday.plusDays(4));
        if (today.equals(WeeklyReportCalendar.lastWorkingDay(thisMonday, thisWeekHolidays)) && !time.isBefore(fridayAt)) {
            sent += remind(Stage.DUE, thisMonday, today, now);
        }
        // LAST CALL: Monday, for last week, from the Monday time (the report is due by the end of today)
        if (today.getDayOfWeek() == DayOfWeek.MONDAY && !time.isBefore(mondayAt)) {
            sent += remind(Stage.LAST_CALL, thisMonday.minusWeeks(1), today, now);
        }
        return sent;
    }

    private int remind(Stage stage, LocalDate week, LocalDate today, LocalDateTime now) {
        // who owes which project this week: poc id -> "Project (week)" lines, in project order
        Map<Long, List<String>> owed = new LinkedHashMap<>();
        for (Long projectId : projects.findProjectIdsWithPoc()) {
            try {
                Project project = projects.findById(projectId).orElse(null);
                if (project == null || project.getStatusReportPocId() == null) continue;
                AppUser poc = users.findById(project.getStatusReportPocId()).orElse(null);
                if (poc == null || !policy.isFilingPoc(poc, project)) continue;                    // only a POC who may still file today
                if (!owes(project, week, today)) continue;
                owed.computeIfAbsent(poc.getId(), k -> new ArrayList<>()).add(project.getName());
            } catch (Exception e) {
                log.error("Weekly reminder: project {} skipped: {}", projectId, e.toString());
            }
        }
        if (owed.isEmpty()) return 0;

        String type = stage == Stage.DUE ? TYPE_DUE : TYPE_LAST_CALL;
        var startOfToday = clock.toOffset(today.atStartOfDay());
        String range = week.format(DMY) + " to " + week.plusDays(4).format(DMY);
        int sent = 0;
        for (Map.Entry<Long, List<String>> e : owed.entrySet()) {
            if (notificationRepository.existsByUserIdAndTypeAndCreatedAtAfter(e.getKey(), type, startOfToday)) continue;   // already told today
            String names = e.getValue().stream().collect(Collectors.joining(", "));
            String due = stage == Stage.DUE
                    ? "It can be submitted now and is due by the end of Monday " + WeeklyReportCalendar.dueBy(week).format(DMY) + "."
                    : "It is due by the end of today.";
            String title = clip((stage == Stage.DUE ? "Weekly report due: " : "Last call, weekly report: ") + names, 200);
            String message = "Your weekly status report for the week of " + range + " (" + names + ") has not been submitted. " + due;
            notifications.send(e.getKey(), type, title, message, LINK);
            sent++;
        }
        return sent;
    }

    /** The week is owed to this project and nothing submitted or approved holds it. */
    private boolean owes(Project project, LocalDate week, LocalDate today) {
        LocalDate firstOwed = settings.firstOwedMonday(window.from(project, today));
        if (week.isBefore(firstOwed)) return false;
        Set<LocalDate> hol = holidayDates(week, week.plusDays(4));
        Set<LocalDate> excused = store.excusedDates(project.getId(), week, week.plusDays(4));
        if (!WeeklyReportCalendar.isOwed(week, hol, excused)) return false;
        return !DailyReportCalendar.counts(store.weeklyHolder(project.getId(), week, null).orElse(null));
    }

    private Set<LocalDate> holidayDates(LocalDate from, LocalDate to) {
        return holidays.findByHolidayDateBetween(from, to).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
