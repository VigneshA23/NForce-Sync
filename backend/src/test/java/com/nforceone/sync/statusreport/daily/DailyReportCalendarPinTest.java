package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Day;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Filed;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PINS what the Daily calendar and the day rules do TODAY, for fixed cases (weekday, weekend, holiday, excused day, before the project
 * start), so the "is this day owed" condition can be extracted into {@code DailyReportCalendar.isOwed} without changing anything. These
 * tests were written and run BEFORE that refactor and must pass unchanged AFTER it.
 *
 * <p>Fixture: today is Wed 2026-12-02; the project's first owed day is Tue 2026-11-24; Mon 30 Nov is a holiday; Tue 1 Dec is excused;
 * 28/29 Nov is a weekend; the current POC is user 1.
 */
class DailyReportCalendarPinTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    static final LocalDate FROM = LocalDate.of(2026, 11, 24);
    static final Set<LocalDate> HOLIDAYS = Set.of(LocalDate.of(2026, 11, 30));
    static final Set<LocalDate> EXCUSED = Set.of(LocalDate.of(2026, 12, 1));

    private static LocalDate d(int month, int day) { return LocalDate.of(2026, month, day); }

    private static Map<LocalDate, Filed> filed() {
        Map<LocalDate, Filed> m = new HashMap<>();
        m.put(d(11, 24), new Filed(1, "APPROVED", 1));
        m.put(d(11, 26), new Filed(2, "DRAFT", 1));
        m.put(d(11, 27), new Filed(3, "SENT_BACK", 1));
        return m;
    }

    private static Map<LocalDate, String> statuses(DailyReportCalendar.Strip s) {
        Map<LocalDate, String> m = new java.util.LinkedHashMap<>();
        for (Day day : s.days()) m.put(day.date(), day.status());
        return m;
    }

    @Test
    void theStripClassifiesWeekdayWeekendHolidayExcusedFiledAndTodayExactly() {
        var s = DailyReportCalendar.build(TODAY, FROM, HOLIDAYS, EXCUSED, filed(), 1);
        Map<LocalDate, String> expected = new java.util.LinkedHashMap<>();
        expected.put(d(11, 24), "approved");
        expected.put(d(11, 25), "missed");        // a plain weekday nobody filed
        expected.put(d(11, 26), "draft");
        expected.put(d(11, 27), "sent_back");
        expected.put(d(11, 28), "weekend");
        expected.put(d(11, 29), "weekend");
        expected.put(d(11, 30), "holiday");
        expected.put(d(12, 1), "excused");
        expected.put(d(12, 2), "due");            // today, nothing filed
        assertEquals(expected, statuses(s));
    }

    @Test
    void nothingBeforeTheProjectStartIsShownOrOwed() {
        var s = DailyReportCalendar.build(TODAY, FROM, HOLIDAYS, EXCUSED, filed(), 1);
        assertTrue(s.days().stream().noneMatch(x -> x.date().isBefore(FROM)));
        assertTrue(s.missing().stream().noneMatch(x -> x.date().isBefore(FROM)));
        // a project that starts after today owes nothing at all
        var future = DailyReportCalendar.build(TODAY, LocalDate.of(2026, 12, 3), HOLIDAYS, EXCUSED, Map.of(), 1);
        assertTrue(future.days().isEmpty());
        assertTrue(future.missing().isEmpty());
        assertNull(future.nextRequired());
    }

    @Test
    void theMissingListHoldsOnlyOwedUnfiledPastWorkingDaysWithTheirStatus() {
        var s = DailyReportCalendar.build(TODAY, FROM, HOLIDAYS, EXCUSED, filed(), 1);
        // 24 Nov is approved (filed); 28/29 weekend, 30 holiday and 1 Dec excused are not owed; today is never "missing" yet
        assertEquals(List.of(d(11, 25), d(11, 26), d(11, 27)), s.missing().stream().map(DailyReportCalendar.MissingDay::date).toList());
        assertEquals(List.of("missed", "draft", "sent_back"), s.missing().stream().map(DailyReportCalendar.MissingDay::status).toList());
        assertEquals(d(11, 25), s.nextRequired());
    }

    @Test
    void aDraftOfAPreviousPocIsNoLongerAnOrphanItIsTheCurrentPocsOrdinaryDraft() {
        // dev: Daily has no orphans; a Draft/Sent-back report a previous POC left is the CURRENT POC's to finish (takeOver)
        Map<LocalDate, Filed> m = new HashMap<>(filed());
        m.put(d(11, 25), new Filed(9, "DRAFT", 99));
        var s = DailyReportCalendar.build(TODAY, FROM, HOLIDAYS, EXCUSED, m, 1);
        assertEquals("draft", statuses(s).get(d(11, 25)));
        assertFalse(s.missing().get(0).orphaned());
        // a SUBMITTED report of a previous POC: the day counts as filed
        m.put(d(11, 25), new Filed(9, "SUBMITTED", 99));
        var t = DailyReportCalendar.build(TODAY, FROM, HOLIDAYS, EXCUSED, m, 1);
        assertEquals("submitted", statuses(t).get(d(11, 25)));
        assertEquals(List.of(d(11, 26), d(11, 27)), t.missing().stream().map(DailyReportCalendar.MissingDay::date).toList());
    }

    @Test
    void workingDayAndFilingHelpersAreUnchanged() {
        assertTrue(DailyReportCalendar.isWorkingDay(d(11, 25), HOLIDAYS));
        assertFalse(DailyReportCalendar.isWorkingDay(d(11, 28), HOLIDAYS));   // Saturday
        assertFalse(DailyReportCalendar.isWorkingDay(d(11, 29), HOLIDAYS));   // Sunday
        assertFalse(DailyReportCalendar.isWorkingDay(d(11, 30), HOLIDAYS));   // holiday
        assertTrue(DailyReportCalendar.counts(new Filed(1, "SUBMITTED", 1)));
        assertTrue(DailyReportCalendar.counts(new Filed(1, "APPROVED", 1)));
        assertFalse(DailyReportCalendar.counts(new Filed(1, "SENT_BACK", 1)));  // sent back is NOT "filed" for the filer's blocking rule
        assertFalse(DailyReportCalendar.counts(new Filed(1, "DRAFT", 1)));
        assertFalse(DailyReportCalendar.counts(null));
    }

    /** The extracted definition agrees with every fixed case above (added WITH the refactor; the six tests around it ran before it). */
    @Test
    void isOwedIsExactlyWorkingDayNotExcusedOnOrAfterTheStart() {
        assertTrue(DailyReportCalendar.isOwed(d(11, 25), FROM, HOLIDAYS, EXCUSED));        // weekday
        assertTrue(DailyReportCalendar.isOwed(d(11, 24), FROM, HOLIDAYS, EXCUSED));        // the first owed day itself
        assertTrue(DailyReportCalendar.isOwed(TODAY, FROM, HOLIDAYS, EXCUSED));            // today, a plain working day
        assertFalse(DailyReportCalendar.isOwed(d(11, 28), FROM, HOLIDAYS, EXCUSED));       // Saturday
        assertFalse(DailyReportCalendar.isOwed(d(11, 29), FROM, HOLIDAYS, EXCUSED));       // Sunday
        assertFalse(DailyReportCalendar.isOwed(d(11, 30), FROM, HOLIDAYS, EXCUSED));       // holiday
        assertFalse(DailyReportCalendar.isOwed(d(12, 1), FROM, HOLIDAYS, EXCUSED));        // excused
        assertFalse(DailyReportCalendar.isOwed(d(11, 23), FROM, HOLIDAYS, EXCUSED));       // before the project start
    }

    @Test
    void theDayRulesNoLongerBlockOnEarlierMissingDaysButStillRefuseNonOwedDays() {
        // dev removed "earlier days first": filing today with earlier days unfiled raises nothing
        assertTrue(DailyReportRules.check(TODAY, TODAY, FROM, HOLIDAYS, null, 1).isEmpty());
        // weekend, holiday and before-the-start are refused with their own code
        assertEquals("weekend", DailyReportRules.check(d(11, 28), TODAY, FROM, HOLIDAYS, null, 1).get(0).code());
        assertEquals("holiday", DailyReportRules.check(d(11, 30), TODAY, FROM, HOLIDAYS, null, 1).get(0).code());
        assertEquals("outside_window", DailyReportRules.check(d(11, 23), TODAY, FROM, HOLIDAYS, null, 1).get(0).code());
    }
}
