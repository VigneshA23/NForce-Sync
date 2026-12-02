package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The weekly reminder: who is told (only the POC who owes the report), when (the week's last working day from 16:30, Monday from 09:30),
 * once only, and that it is off unless it is switched on. The clock is passed in, so no scheduler runs.
 */
class WeeklyReportReminderTest {

    record Sent(long userId, String type, String title, String message, String link) {}

    StatusReportWorld w = new StatusReportWorld().withPocA();
    NotificationService notifications = mock(NotificationService.class);
    NotificationRepository repo = mock(NotificationRepository.class);
    List<Sent> sent = new ArrayList<>();
    WeeklyReportReminder reminder;

    WeeklyReportReminderTest() {
        doAnswer(i -> sent.add(new Sent(i.getArgument(0), i.getArgument(1), i.getArgument(2), i.getArgument(3), i.getArgument(4))))
                .when(notifications).send(anyLong(), anyString(), anyString(), anyString(), anyString());
        // idempotency as the real repository answers it: a notification of that type already exists for the user (this test runs one day)
        when(repo.existsByUserIdAndTypeAndCreatedAtAfter(anyLong(), anyString(), any()))
                .thenAnswer(i -> sent.stream().anyMatch(s -> s.userId() == (long) i.getArgument(0) && s.type().equals(i.getArgument(1))));
        when(w.projects.findProjectIdsWithPoc()).thenAnswer(i -> w.projectsById.values().stream()
                .filter(p -> p.getStatusReportPocId() != null).map(p -> p.getId()).sorted().toList());
        reminder = build("2026-11-23");
    }

    private WeeklyReportReminder build(String owedFrom) {
        return new WeeklyReportReminder(w.projects, w.users, w.holidays, w.clock, w.policy, w.store, new ReportingWindow(""),
                new WeeklySettings(owedFrom, 4), notifications, repo, mock(PlatformTransactionManager.class), "16:30", "09:30");
    }

    private static LocalDateTime at(int month, int day, int hour, int minute) {
        return LocalDateTime.of(2026, month, day, hour, minute);
    }

    private long filed(com.nforceone.sync.auth.AppUser who, String monday, boolean submit) {
        long id = w.weekly.create(who.getEmail(), WeeklyReportServiceTest.week(10L, monday, "Summary " + monday)).id();
        if (submit) w.store.force(id, "SUBMITTED");
        return id;
    }

    /* ------------------------------------------------------------------------------------------ the due reminder */

    @Test
    void theFilingPocIsToldOnTheLastWorkingDayFromTheFridayTimeAndNobodyElse() {
        assertEquals(0, reminder.run(at(11, 27, 16, 29)));              // Friday, a minute early
        assertEquals(0, reminder.run(at(11, 26, 17, 0)));               // Thursday evening: not the last working day
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));
        Sent s = sent.get(0);
        assertEquals(w.a.getId(), s.userId());                          // the POC, not a PM, an admin, a lead or another employee
        assertEquals("STATUS_REPORT_WEEKLY_DUE", s.type());
        assertEquals("Weekly report due: P1", s.title());
        assertTrue(s.message().contains("the week of 23-11-2026 to 27-11-2026 (P1)"), s.message());
        assertTrue(s.message().contains("due by the end of Monday 30-11-2026"), s.message());
        assertEquals("/status-report?tab=weekly", s.link());
    }

    @Test
    void itIsSentOncePerPocPerStageEvenWhenTheTickRepeats() {
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));
        assertEquals(0, reminder.run(at(11, 27, 16, 45)));
        assertEquals(0, reminder.run(at(11, 27, 18, 0)));
        assertEquals(1, sent.size());
    }

    @Test
    void aSubmittedOrApprovedWeekIsNotRemindedButADraftOrASentBackOneIs() {
        long id = filed(w.a, "2026-11-23", false);                       // a draft: still owed
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));
        sent.clear();
        w.store.force(id, "SENT_BACK");
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));
        sent.clear();
        w.store.force(id, "SUBMITTED");
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));
        w.store.force(id, "APPROVED");
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));
    }

    @Test
    void aFridayHolidayMovesTheReminderToThursday() {
        w.holidayDates.add(LocalDate.of(2026, 11, 27));
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));               // Friday is a holiday: nothing then
        assertEquals(1, reminder.run(at(11, 26, 16, 30)));               // the last working day is Thursday
    }

    @Test
    void aPocWhoMayNoLongerFileIsNotTold() {
        w.deallocate(w.p1, w.a);
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));
        w.allocate(w.p1, w.a);
        w.setPoc(w.p1, null);                                            // no POC at all
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));
    }

    @Test
    void aWeekThatIsNotOwedIsNotReminded() {
        for (String d : List.of("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) w.holidayDates.add(LocalDate.parse(d));
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));               // a holiday week
        w.holidayDates.clear();
        for (String d : List.of("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) w.store.excuse(10L, LocalDate.parse(d));
        assertEquals(0, reminder.run(at(11, 27, 16, 30)));               // every day excused
        w.store.unexcuse(10L, LocalDate.parse("2026-11-27"));
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));               // one working day left: owed
    }

    @Test
    void nothingBeforeTheFirstOwedWeekIsEverRemindedAbout() {
        WeeklyReportReminder later = build("2026-12-07");
        assertEquals(0, later.run(at(11, 27, 16, 30)));
        assertEquals(0, later.run(at(11, 30, 9, 30)));
    }

    @Test
    void aPocOfTwoProjectsGetsOneNotificationListingBoth() {
        w.setPoc(w.p3, w.a);
        w.allocate(w.p3, w.a);
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));
        assertEquals("Weekly report due: P1, P3", sent.get(0).title());
        assertTrue(sent.get(0).message().contains("(P1, P3)"), sent.get(0).message());
    }

    @Test
    void eachPocIsToldOnlyForTheirOwnProjects() {
        w.setPoc(w.p2, w.b);
        w.allocate(w.p2, w.b);
        assertEquals(2, reminder.run(at(11, 27, 16, 30)));
        assertEquals(List.of(w.a.getId(), w.b.getId()), sent.stream().map(Sent::userId).toList());
        assertTrue(sent.get(0).message().contains("(P1)") && !sent.get(0).message().contains("P2"));
        assertTrue(sent.get(1).message().contains("(P2)") && !sent.get(1).message().contains("P1"));
    }

    /* ----------------------------------------------------------------------------------------------- last call */

    @Test
    void mondayMorningIsALastCallForLastWeekIfItIsStillUnfiled() {
        assertEquals(0, reminder.run(at(11, 30, 9, 29)));
        assertEquals(1, reminder.run(at(11, 30, 9, 30)));
        Sent s = sent.get(0);
        assertEquals("STATUS_REPORT_WEEKLY_LAST_CALL", s.type());
        assertEquals("Last call, weekly report: P1", s.title());
        assertTrue(s.message().contains("the week of 23-11-2026 to 27-11-2026 (P1)") && s.message().contains("due by the end of today"), s.message());
    }

    @Test
    void theLastCallSkipsAWeekThatWasSubmittedAndIsSeparateFromTheDueReminder() {
        w.at(StatusReportWorld.TEN_THIRTY_IST_26_NOV);
        long id = filed(w.a, "2026-11-23", false);
        assertEquals(1, reminder.run(at(11, 27, 16, 30)));               // Friday: DUE
        assertEquals(1, reminder.run(at(11, 30, 9, 30)));                // Monday: LAST CALL is a different stage, so it is still sent
        assertEquals(List.of("STATUS_REPORT_WEEKLY_DUE", "STATUS_REPORT_WEEKLY_LAST_CALL"), sent.stream().map(Sent::type).toList());
        sent.clear();
        w.store.force(id, "SUBMITTED");
        assertEquals(0, reminder.run(at(11, 30, 9, 30)));                // submitted over the weekend: no last call
    }

    @Test
    void onlyOnMondayAndNeverOnOtherDays() {
        for (int day : new int[]{24, 25, 26}) assertEquals(0, reminder.run(at(11, day, 9, 30)));     // Tue-Thu mornings
        assertEquals(0, reminder.run(at(11, 28, 12, 0)));                // Saturday
    }

    /* ----------------------------------------------------------------------------------------------- the switch */

    @Test
    void itIsOffUnlessSwitchedOnAndNeverBlocksStartupWhenOff() {
        ConditionalOnProperty cond = WeeklyReportReminder.class.getAnnotation(ConditionalOnProperty.class);
        assertEquals("app.status-reports.weekly.reminders.enabled", cond.name()[0]);
        assertEquals("true", cond.havingValue());
        assertEquals(false, cond.matchIfMissing());                      // absent = off
    }
}
