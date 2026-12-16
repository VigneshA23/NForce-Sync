package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.businessrules.ShiftDefinition;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The daily "you have not filed" reminder: only the POC who owes the day, only after that POC's shift cutoff, never on a weekend, a
 * holiday, an excused day or a day already submitted, and once only. The clock is passed in, so no scheduler runs.
 *
 * <p>The shift here is 09:00-18:00 with a 3-hour cutoff, so the cutoff for a day is 21:00 that day.
 */
class DailyReportReminderTest {

    record Sent(long userId, String type, String title, String message, String link) {}

    StatusReportWorld w = new StatusReportWorld().withPocA();
    NotificationService notifications = mock(NotificationService.class);
    NotificationRepository repo = mock(NotificationRepository.class);
    ShiftDefinitionRepository shifts = mock(ShiftDefinitionRepository.class);
    List<Sent> sent = new ArrayList<>();
    DailyReportReminder reminder;

    DailyReportReminderTest() {
        ShiftDefinition day = new ShiftDefinition();
        day.setId(1L);
        day.setName("Day");
        day.setStartTime(LocalTime.of(9, 0));
        day.setEndTime(LocalTime.of(18, 0));
        day.setEodCutoffHours(BigDecimal.valueOf(3));
        day.setActive(true);
        when(shifts.findById(1L)).thenReturn(Optional.of(day));
        w.a.setShiftId(1L);

        doAnswer(i -> sent.add(new Sent(i.getArgument(0), i.getArgument(1), i.getArgument(2), i.getArgument(3), i.getArgument(4))))
                .when(notifications).send(anyLong(), anyString(), anyString(), anyString(), anyString());
        // idempotency as the real repository answers it, by the cutoff instant: a notification of that type already sent at/after it
        when(repo.existsByUserIdAndTypeAndCreatedAtAfter(anyLong(), anyString(), any()))
                .thenAnswer(i -> sent.stream().anyMatch(s -> s.userId() == (long) i.getArgument(0) && s.type().equals(i.getArgument(1))));
        when(w.projects.findProjectIdsWithPoc()).thenAnswer(i -> w.projectsById.values().stream()
                .filter(p -> p.getStatusReportPocId() != null).map(p -> p.getId()).sorted().toList());
        reminder = new DailyReportReminder(w.projects, w.users, w.holidays, shifts, w.clock, w.policy, w.store, new ReportingWindow(),
                notifications, repo, mock(PlatformTransactionManager.class));
    }

    private static LocalDateTime at(int month, int day, int hour, int minute) {
        return LocalDateTime.of(2026, month, day, hour, minute);
    }

    private long filed(com.nforceone.sync.auth.AppUser who, String date, String state) {
        long id = w.service.create(who.getEmail(), DailyFixtures.valid(10L, date)).id();
        if (!"DRAFT".equals(state)) w.store.force(id, state);
        return id;
    }

    @Test
    void thePocIsToldOnceTheirShiftCutoffHasPassed_andNotBefore() {
        assertEquals(0, reminder.run(at(11, 23, 20, 59)));              // a minute before the 21:00 cutoff
        assertEquals(1, reminder.run(at(11, 23, 21, 0)));
        Sent s = sent.get(0);
        assertEquals(w.a.getId(), s.userId());                          // the POC, never an admin, a lead, the PM or another employee
        assertEquals("STATUS_REPORT_DAILY_MISSING", s.type());
        assertEquals("Daily report missing for 23-11-2026: P1", s.title());
        assertTrue(s.message().contains("have not submitted the Daily report for 23-11-2026 (P1)"), s.message());
        assertTrue(s.message().contains("past the Day cutoff"), s.message());
        assertEquals("/status-report", s.link());
    }

    @Test
    void itIsSentOncePerCutoffEvenWhenTheTickRepeats() {
        assertEquals(1, reminder.run(at(11, 23, 21, 0)));
        assertEquals(0, reminder.run(at(11, 23, 21, 15)));
        assertEquals(0, reminder.run(at(11, 23, 22, 30)));
        assertEquals(1, sent.size());
    }

    @Test
    void aMissedCutoffIsStillCaughtUpWithinTwoHours_butNotLater() {
        assertEquals(1, reminder.run(at(11, 23, 22, 45)));              // a restart: 1h45 after the cutoff
        sent.clear();
        assertEquals(0, reminder.run(at(11, 24, 1, 0)));                // 4 hours after: too stale to nag about now
    }

    @Test
    void noReminderOnAWeekend() {
        // 28 and 29 Nov 2026 are Saturday and Sunday
        assertEquals(0, reminder.run(at(11, 28, 21, 0)));
        assertEquals(0, reminder.run(at(11, 29, 21, 0)));
        assertEquals(0, sent.size());
    }

    @Test
    void noReminderOnACompanyHoliday() {
        w.holidayDates.add(LocalDate.of(2026, 11, 24));
        assertEquals(0, reminder.run(at(11, 24, 21, 0)));
    }

    @Test
    void noReminderOnADayAnAdminExcused() {
        w.store.excuse(10L, LocalDate.of(2026, 11, 25));
        assertEquals(0, reminder.run(at(11, 25, 21, 0)));
    }

    @Test
    void aSubmittedOrApprovedDayIsNotRemindedButADraftOrASentBackOneIs() {
        long id = filed(w.a, "2026-11-23", "DRAFT");                     // a draft: still owed
        assertEquals(1, reminder.run(at(11, 23, 21, 0)));
        sent.clear();
        w.store.force(id, "SENT_BACK");
        assertEquals(1, reminder.run(at(11, 23, 21, 0)));
        sent.clear();
        w.store.force(id, "SUBMITTED");
        assertEquals(0, reminder.run(at(11, 23, 21, 0)));
        w.store.force(id, "APPROVED");
        assertEquals(0, reminder.run(at(11, 23, 21, 0)));
    }

    @Test
    void aPocWhoMayNoLongerFileOrWithNoShiftIsNotTold() {
        w.a.setShiftId(null);                                            // no shift, so no cutoff to have missed
        assertEquals(0, reminder.run(at(11, 23, 21, 0)));
        w.a.setShiftId(1L);
        w.deallocate(w.p1, w.a);
        assertEquals(0, reminder.run(at(11, 23, 21, 0)));
        w.allocate(w.p1, w.a);
        w.setPoc(w.p1, null);                                            // no POC at all
        assertEquals(0, reminder.run(at(11, 23, 21, 0)));
    }

    @Test
    void itIsOnUnlessSwitchedOff_SYNC875() {
        ConditionalOnProperty on = DailyReportReminder.class.getAnnotation(ConditionalOnProperty.class);
        assertEquals("app.status-reports.daily.reminders.enabled", on.name()[0]);
        assertEquals("true", on.havingValue());
        assertTrue(on.matchIfMissing(), "a missing property must mean on, or the reminder never runs");
    }

    @Test
    void aLateShiftPocOfAProjectWithNoStartDateIsToldAfterMidnight_SYNC875() {
        // 16:00-01:00 with a 3h cutoff: the cutoff of Monday 23 Nov is 04:00 on Tuesday 24 Nov
        ShiftDefinition night = new ShiftDefinition();
        night.setId(2L);
        night.setName("Night");
        night.setStartTime(LocalTime.of(16, 0));
        night.setEndTime(LocalTime.of(1, 0));
        night.setEodCutoffHours(BigDecimal.valueOf(3));
        night.setActive(true);
        when(shifts.findById(2L)).thenReturn(Optional.of(night));
        w.a.setShiftId(2L);
        w.p1.setStartDate(null);                                          // "owed from today": must be judged for the work date, not for 04:00 on the 24th

        assertEquals(1, reminder.run(at(11, 24, 4, 0)));
        assertTrue(sent.get(0).title().contains("23-11-2026"), sent.get(0).title());
    }
}
