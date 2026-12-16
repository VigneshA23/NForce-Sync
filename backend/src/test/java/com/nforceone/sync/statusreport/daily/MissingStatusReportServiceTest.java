package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.businessrules.ShiftDefinition;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.org.DesignationRepository;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.RemindResult;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Response;
import com.nforceone.sync.statusreport.views.MissingStatusReportDtos.Row;
import com.nforceone.sync.statusreport.views.MissingStatusReportRepository;
import com.nforceone.sync.statusreport.views.MissingStatusReportService;
import com.nforceone.sync.statusreport.views.ScopedStatusReportRepository;
import com.nforceone.sync.statusreport.views.ScopedStatusReportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Missing status reports (SYNC-752): which owed working days have no submitted report, the AT_RISK / MISSING status, the scope, and the reminder
 * (once per project per day, audited). The world is Thursday 26 Nov 2026 10:30 IST; P1 (PM One, Lead One) starts Monday 23 Nov with Emp A as POC.
 * No shift is set unless a test sets one, so "today" is not yet overdue (no cutoff = only days before today count).
 */
class MissingStatusReportServiceTest {

    static final LocalDate MON = LocalDate.of(2026, 11, 23);
    static final LocalDate THU = LocalDate.of(2026, 11, 26);

    StatusReportWorld w = new StatusReportWorld().withPocA();
    ShiftDefinitionRepository shifts = mock(ShiftDefinitionRepository.class);
    DesignationRepository designations = mock(DesignationRepository.class);
    NotificationService notifications = mock(NotificationService.class);
    MissingStatusReportRepository repo = mock(MissingStatusReportRepository.class);
    MissingStatusReportService service = build();

    private MissingStatusReportService build() {
        ScopedStatusReportService scoped = new ScopedStatusReportService(w.users, w.projects, w.leads, w.store, w.policy, mock(ScopedStatusReportRepository.class));
        when(repo.remindedAt(any(), any())).thenReturn(Map.of());
        when(repo.tryLock(anyLong(), any(), anyLong(), anyLong(), anyString())).thenReturn(true);
        return new MissingStatusReportService(w.users, w.projects, w.holidays, shifts, designations, w.clock, w.window, w.policy, w.store, notifications, repo, scoped);
    }

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static StatusReportRejection rejection(Executable e) {
        return assertThrows(StatusReportRejection.class, e);
    }

    private Filters range(String from, String to) { return new Filters(null, null, LocalDate.parse(from), LocalDate.parse(to)); }

    private Response asLead(String from, String to) { return service.list(w.lead1.getEmail(), "tl", range(from, to)); }

    /** A files and submits the report for the day (in order, from 23 Nov). */
    private long submitted(String date) {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, date)).id();
        w.service.submit(w.a.getEmail(), id);
        return id;
    }

    /* ------------------------------------------------------------------------------------------------ days and status */

    @Test
    void everyOwedDayWithoutAReportIsMissingAndTheProjectIsMissing() {
        Response r = asLead("2026-11-23", "2026-11-26");
        assertEquals(1, r.rows().size());
        Row row = r.rows().get(0);
        assertEquals(List.of(MON, MON.plusDays(1), MON.plusDays(2)), row.dates());   // today (26 Nov) is not overdue yet: no shift cutoff has passed
        assertEquals(3, row.missedDays());
        assertEquals(3, row.workingDays());
        assertEquals(100, row.missedPct());
        assertEquals("MISSING", row.status());
        assertEquals("Emp A", row.pocName());
        assertEquals(1, r.pocs());
        assertEquals(3, r.missingDays());
        assertEquals(1, r.tiles().projectsWithGaps());
        assertEquals(1, r.tiles().missing());
        assertEquals(0, r.tiles().atRisk());
    }

    @Test
    void someDaysFiledIsAtRiskAndTheFiguresAreMissedOverWorkingDays() {
        submitted("2026-11-23");
        Row row = asLead("2026-11-23", "2026-11-26").rows().get(0);
        assertEquals(List.of(MON.plusDays(1), MON.plusDays(2)), row.dates());
        assertEquals(2, row.missedDays());
        assertEquals(3, row.workingDays());
        assertEquals(67, row.missedPct());
        assertEquals("AT_RISK", row.status());
    }

    @Test
    void aDraftCountsAsMissingButASubmittedAndASentBackReportCountAsFiled() {
        long first = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), first, (long) w.store.recs.get(first).version, "Add numbers");       // rejected, but it WAS submitted
        w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-24"));                              // a draft
        Row row = asLead("2026-11-23", "2026-11-26").rows().get(0);
        assertEquals(List.of(MON.plusDays(1), MON.plusDays(2)), row.dates());                                         // 24 (draft) and 25 (nothing)
    }

    @Test
    void weekendsHolidaysAndWaiversAreNotWorkingDays() {
        w.holidayDates.add(MON.plusDays(1));                                                                          // 24 Nov: a Sync holiday
        w.store.addExcuse(10L, MON.plusDays(2), "On hold", w.admin.getId());                                          // 25 Nov: waived
        submitted("2026-11-23");
        assertTrue(asLead("2026-11-23", "2026-11-26").rows().isEmpty());                                              // nothing left to miss
        assertTrue(asLead("2026-11-21", "2026-11-22").rows().isEmpty());                                              // Saturday and Sunday only
    }

    @Test
    void aPocReassignmentDoesNotHideDaysMissedBefore() {                                                              // SYNC-881
        Row row = asLead("2026-11-23", "2026-11-26").rows().get(0);
        assertEquals(List.of(MON, MON.plusDays(1), MON.plusDays(2)), row.dates());
        assertEquals(w.a.getId(), row.pocId());                                                                       // reminders go to the current POC
    }

    @Test
    void todayCountsOnlyAfterTheShiftCutoff() {
        ShiftDefinition shift = new ShiftDefinition();
        shift.setStartTime(LocalTime.of(9, 0));
        shift.setEndTime(LocalTime.of(18, 0));
        shift.setEodCutoffHours(BigDecimal.ONE);                                                                      // overdue from 19:00
        w.a.setShiftId(7L);
        when(shifts.findById(7L)).thenReturn(Optional.of(shift));

        assertEquals(3, asLead("2026-11-23", "2026-11-26").rows().get(0).missedDays());                               // 10:30 IST: today still open

        w.at(Instant.parse("2026-11-26T14:30:00Z"));                                                                  // 20:00 IST
        service = build();
        Row late = asLead("2026-11-23", "2026-11-26").rows().get(0);
        assertEquals(4, late.missedDays());
        assertEquals(THU, late.dates().get(3));
    }

    @Test
    void theRangeNeverReachesPastToday() {
        Response r = asLead("2026-11-23", "2026-12-31");
        assertEquals(THU, r.to());
        assertEquals(3, r.rows().get(0).missedDays());
    }

    @Test
    void aPocWhoCannotFileTodayIsNotListed() {
        w.deallocate(w.p1, w.a);
        assertTrue(asLead("2026-11-23", "2026-11-26").rows().isEmpty());
    }

    @Test
    void aReplacedTeamLeadNoLongerSeesTheProjectsMissingReports_SYNC886() {
        w.p1.setLead(w.lead2);                                                                                        // TL A (lead1) is replaced by TL B on P1
        assertTrue(asLead("2026-11-23", "2026-11-26").rows().stream().noneMatch(r -> r.projectId() == 10L));          // P1 is not in TL A's list any more ...
        assertTrue(service.list(w.lead2.getEmail(), "tl", range("2026-11-23", "2026-11-26")).rows().stream().anyMatch(r -> r.projectId() == 10L));   // ... and is in TL B's
    }

    @Test
    void theProjectAndPocFiltersNarrowTheList() {
        w.setPoc(w.p6, w.b);
        w.allocate(w.p6, w.b);
        assertEquals(2, asLead("2026-11-23", "2026-11-26").rows().size());
        assertEquals(1, service.list(w.lead1.getEmail(), "tl", new Filters(60L, null, MON, THU)).rows().size());
        assertEquals("Emp B", service.list(w.lead1.getEmail(), "tl", new Filters(null, "emp b", MON, THU)).rows().get(0).pocName());
        assertTrue(service.list(w.lead1.getEmail(), "tl", new Filters(null, "nobody", MON, THU)).rows().isEmpty());
    }

    @Test
    void whenThePocWasRemindedTodayTheRowSaysWhen() {
        Instant at = Instant.parse("2026-11-26T04:00:00Z");
        when(repo.remindedAt(any(), eq(THU))).thenReturn(Map.of(10L, at));
        assertEquals(at, asLead("2026-11-23", "2026-11-26").rows().get(0).remindedAt());
    }

    /* ------------------------------------------------------------------------------------------------ scope and input */

    @Test
    void scopeIsTheCallersOwnProjectsAndAnythingElseIs403() {
        assertEquals(1, service.list(w.pm1.getEmail(), "pm", range("2026-11-23", "2026-11-26")).rows().size());
        assertStatus(403, () -> service.list(w.lead2.getEmail(), "tl", new Filters(10L, null, MON, THU)));              // another project
        assertStatus(403, () -> service.list(w.a.getEmail(), "tl", range("2026-11-23", "2026-11-26")));                 // leads nothing
        assertStatus(403, () -> service.list(w.pm2.getEmail(), "pm", new Filters(10L, null, MON, THU)));
        assertStatus(403, () -> service.list(w.admin.getEmail(), "pm", range("2026-11-23", "2026-11-26")));
    }

    @Test
    void bothDatesAreRequiredAndMustMakeARange() {
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, THU)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, THU, MON)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, MON.minusYears(2), THU)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "bogus", range("2026-11-23", "2026-11-26")));
    }

    /* ------------------------------------------------------------------------------------------------ reminders */

    @Test
    void aReminderNotifiesThePocWithTheProjectAndDatesAndIsAudited() {
        RemindResult r = service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"));
        assertEquals(1, r.sent());
        verify(repo).tryLock(10L, THU, w.a.getId(), w.lead1.getId(), "23-11-2026, 24-11-2026, 25-11-2026");
        verify(notifications).send(eq(w.a.getId()), eq("STATUS_REPORT_MISSING_REMINDER"), eq("Missing status reports: P1"),
                eq("Lead One reminded you: the Daily status report for P1 is missing for 23-11-2026, 24-11-2026, 25-11-2026. Please submit it."), eq("/status-report"));
        assertTrue(w.store.events.contains("MISSING_REMINDER:10:null:" + w.lead1.getId() + ":tl:Reminded Emp A about P1: 23-11-2026, 24-11-2026, 25-11-2026"), w.store.events.toString());
    }

    @Test
    void aReminderCanNameJustTheDaysPickedInTheCalendar_SYNC874() {
        RemindResult r = service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"),
                List.of(LocalDate.of(2026, 11, 25), LocalDate.of(2026, 11, 23)));
        assertEquals(1, r.sent());
        verify(repo).tryLock(10L, THU, w.a.getId(), w.lead1.getId(), "23-11-2026, 25-11-2026");   // only the picked days, oldest first
        verify(notifications).send(eq(w.a.getId()), eq("STATUS_REPORT_MISSING_REMINDER"), eq("Missing status reports: P1"),
                eq("Lead One reminded you: the Daily status report for P1 is missing for 23-11-2026, 25-11-2026. Please submit it."), eq("/status-report"));
    }

    @Test
    void aPickedDayThatIsNotMissingIsRefused_SYNC874() {
        // 26-11 is a Thursday that is not (yet) missing, 22-11 is a weekend, 01-11 is outside the range
        assertStatus(422, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"), List.of(LocalDate.of(2026, 11, 22))));
        assertStatus(422, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"), List.of(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 23))));
        verify(notifications, never()).send(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void aPocAlreadyRemindedTodayGetsNothingAndTheCallerIsTold() {
        when(repo.remindedAt(any(), eq(THU))).thenReturn(Map.of(10L, Instant.parse("2026-11-26T04:00:00Z")));
        assertStatus(409, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26")));
        verify(notifications, never()).send(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void twoPeopleRemindingAtOnceSendOnlyOne() {
        when(repo.tryLock(anyLong(), any(), anyLong(), anyLong(), anyString())).thenReturn(false);                   // somebody else took today's lock first
        assertStatus(409, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26")));
        verify(notifications, never()).send(anyLong(), anyString(), anyString(), anyString(), anyString());
        assertTrue(w.store.events.stream().noneMatch(e -> e.startsWith("MISSING_REMINDER")));
    }

    // ---- SYNC-911 (V126 applied): a reminder is blocked per missing DAY, not per project

    /** V126 present: the per-date record answers as the real repository does, from what was already reminded today. */
    private java.util.Set<LocalDate> remindedToday = new java.util.TreeSet<>();

    private void withDateTable() {
        when(repo.hasDateTable()).thenReturn(true);
        when(repo.remindedDates(anyLong(), any())).thenAnswer(i -> remindedToday);
        when(repo.lockDates(anyLong(), any(), anyLong(), anyLong(), any(), anyString())).thenAnswer(i -> {
            List<LocalDate> fresh = new java.util.ArrayList<>();
            for (LocalDate d : new java.util.TreeSet<LocalDate>(i.<List<LocalDate>>getArgument(4))) if (remindedToday.add(d)) fresh.add(d);
            return fresh;
        });
    }

    @Test
    void aSecondReminderForDifferentDaysTheSameDayIsAllowed_SYNC911() {
        withDateTable();
        // the project was already reminded today (for the 23rd): the row says so, and that must not block the 24th
        when(repo.remindedAt(any(), eq(THU))).thenReturn(Map.of(10L, Instant.parse("2026-11-26T04:00:00Z")));
        remindedToday.add(LocalDate.of(2026, 11, 23));

        RemindResult r = service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"), List.of(LocalDate.of(2026, 11, 24)));

        assertEquals(1, r.sent());
        verify(notifications).send(eq(w.a.getId()), eq("STATUS_REPORT_MISSING_REMINDER"), eq("Missing status reports: P1"),
                eq("Lead One reminded you: the Daily status report for P1 is missing for 24-11-2026. Please submit it."), eq("/status-report"));
    }

    @Test
    void aDayAlreadyRemindedTodayCannotBePickedAgainButTheMessageSaysWhich_SYNC911() {
        withDateTable();
        remindedToday.add(LocalDate.of(2026, 11, 23));
        StatusReportRejection e = rejection(() -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"),
                List.of(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 24))));
        assertEquals(409, e.getStatusCode().value());
        assertTrue(e.getReason().contains("23-11-2026"), e.getReason());
        verify(notifications, never()).send(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void remindingEveryMissingDaySendsOnlyTheOnesNotYetRemindedToday_andNothingWhenAllWere_SYNC911() {
        withDateTable();
        remindedToday.add(LocalDate.of(2026, 11, 23));
        service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26"));
        verify(notifications).send(eq(w.a.getId()), eq("STATUS_REPORT_MISSING_REMINDER"), eq("Missing status reports: P1"),
                eq("Lead One reminded you: the Daily status report for P1 is missing for 24-11-2026, 25-11-2026. Please submit it."), eq("/status-report"));
        // now every missing day has been reminded today
        assertStatus(409, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26")));
    }

    @Test
    void remindingWhereNothingIsMissingOrOutsideTheScopeIsRefused() {
        assertStatus(409, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-21", "2026-11-22")));
        assertStatus(403, () -> service.remind(w.lead2.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26")));
        verify(notifications, never()).send(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void withoutTheV124TableSendingIsA503ButTheListStillWorks() {
        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "no table")).when(repo).requireReminderTable();
        assertStatus(503, () -> service.remind(w.lead1.getEmail(), "tl", 10L, range("2026-11-23", "2026-11-26")));
        assertStatus(503, () -> service.remindAll(w.lead1.getEmail(), "tl", range("2026-11-23", "2026-11-26")));
        assertEquals(1, asLead("2026-11-23", "2026-11-26").rows().size());
    }

    @Test
    void remindEveryoneSendsToEachPocNotYetRemindedAndCountsTheRest() {
        w.setPoc(w.p6, w.b);
        w.allocate(w.p6, w.b);
        when(repo.tryLock(eq(60L), any(), anyLong(), anyLong(), anyString())).thenReturn(false);                     // P6 was reminded a moment ago by somebody else
        RemindResult r = service.remindAll(w.lead1.getEmail(), "tl", range("2026-11-23", "2026-11-26"));
        assertEquals(1, r.sent());
        assertEquals(1, r.alreadyReminded());
        verify(notifications).send(eq(w.a.getId()), eq("STATUS_REPORT_MISSING_REMINDER"), anyString(), anyString(), anyString());
        verify(notifications, never()).send(eq(w.b.getId()), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void longGapsAreAbbreviatedInTheMessage() {
        List<LocalDate> days = new java.util.ArrayList<>();
        for (int i = 0; i < 13; i++) days.add(MON.plusDays(i));
        String text = MissingStatusReportService.datesText(days);
        assertTrue(text.endsWith(" and 3 more"), text);
        assertEquals(10, text.substring(0, text.indexOf(" and")).split(", ").length);
    }
}
