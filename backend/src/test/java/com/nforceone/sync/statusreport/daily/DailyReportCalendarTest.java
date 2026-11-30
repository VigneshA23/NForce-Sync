package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Day;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Filed;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Strip;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The strip, the legend states and the missing-days list, including the previous-POC (orphaned) day. */
class DailyReportCalendarTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 26); // a Thursday
    static final long POC = 1L, OLD_POC = 9L;

    private static LocalDate d(int day) { return LocalDate.of(2026, 11, day); }

    private static String status(Strip s, LocalDate date) {
        return s.days().stream().filter(x -> x.date().equals(date)).findFirst().orElseThrow().status();
    }

    @Test
    void theWindowIsTheLastFourWeeksEndingToday() {
        Strip s = DailyReportCalendar.build(TODAY, LocalDate.of(2026, 1, 1), Set.of(), Set.of(), Map.of(), POC);
        assertEquals(28, s.days().size());
        assertEquals(LocalDate.of(2026, 10, 30), s.days().get(0).date()); // Fri 30 Oct, like the screenshot
        assertEquals(TODAY, s.days().get(27).date());
        assertEquals("Fri", s.days().get(0).weekday());
    }

    @Test
    void theWindowStartsAtTheReportingStartWhenThatIsLater() {
        Strip s = DailyReportCalendar.build(TODAY, d(23), Set.of(), Set.of(), Map.of(), POC);
        assertEquals(4, s.days().size());
        assertEquals(d(23), s.days().get(0).date());
        assertEquals(0, DailyReportCalendar.build(TODAY, d(27), Set.of(), Set.of(), Map.of(), POC).days().size());
    }

    @Test
    void everyLegendStateAppears() {
        Map<LocalDate, Filed> filed = new HashMap<>();
        filed.put(d(2), new Filed(1, "APPROVED", POC));
        filed.put(d(3), new Filed(2, "SUBMITTED", POC));
        filed.put(d(4), new Filed(3, "DRAFT", POC));
        filed.put(d(5), new Filed(4, "SENT_BACK", POC));
        Strip s = DailyReportCalendar.build(TODAY, d(1), Set.of(d(10)), Set.of(d(11)), filed, POC);
        assertEquals("approved", status(s, d(2)));
        assertEquals("submitted", status(s, d(3)));
        assertEquals("draft", status(s, d(4)));
        assertEquals("sent_back", status(s, d(5)));
        assertEquals("weekend", status(s, d(7)));
        assertEquals("missed", status(s, d(9)));
        assertEquals("holiday", status(s, d(10)));
        assertEquals("excused", status(s, d(11)));
        assertEquals("due", status(s, TODAY));
    }

    @Test
    void aReportBeatsHolidayAndHolidayBeatsWeekend() {
        Map<LocalDate, Filed> filed = Map.of(d(10), new Filed(7, "APPROVED", POC));
        Strip s = DailyReportCalendar.build(TODAY, d(1), Set.of(d(10), d(7)), Set.of(), filed, POC);
        assertEquals("approved", status(s, d(10)));
        assertEquals("holiday", status(s, d(7))); // a Saturday that is also a listed holiday
    }

    @Test
    void missingDaysAreEarlierWorkingDaysNotSubmittedOrApprovedOrExcused() {
        Map<LocalDate, Filed> filed = new HashMap<>();
        filed.put(d(23), new Filed(1, "APPROVED", POC));
        filed.put(d(24), new Filed(2, "DRAFT", POC));
        Strip s = DailyReportCalendar.build(TODAY, d(20), Set.of(), Set.of(), filed, POC);
        // 20 Fri missed, 21/22 weekend, 23 approved, 24 draft (not filed), 25 missed; today is not "missing"
        assertEquals(List.of(d(20), d(24), d(25)), s.missing().stream().map(DailyReportCalendar.MissingDay::date).toList());
        assertEquals("draft", s.missing().get(1).status());
        assertEquals(d(20), s.nextRequired());
        Strip excused = DailyReportCalendar.build(TODAY, d(20), Set.of(), Set.of(d(20)), filed, POC);
        assertEquals(d(24), excused.nextRequired());
    }

    @Test
    void aDayLeftByAPreviousPocIsShownAsFileAgainAndStillBlocks() {
        Map<LocalDate, Filed> filed = new HashMap<>();
        filed.put(d(23), new Filed(5, "SENT_BACK", OLD_POC));
        filed.put(d(24), new Filed(6, "DRAFT", OLD_POC));
        filed.put(d(25), new Filed(8, "SUBMITTED", OLD_POC)); // submitted by the old POC: counts as filed, not an orphan
        Strip s = DailyReportCalendar.build(TODAY, d(23), Set.of(), Set.of(), filed, POC);
        Day a = s.days().stream().filter(x -> x.date().equals(d(23))).findFirst().orElseThrow();
        assertEquals("previous_poc", a.status());
        assertTrue(a.orphaned());
        assertEquals("Filed by a previous POC, file again", a.note());
        assertEquals(5L, a.reportId());
        assertEquals("previous_poc", status(s, d(24)));
        assertEquals("submitted", status(s, d(25)));
        assertEquals(List.of(d(23), d(24)), s.missing().stream().map(DailyReportCalendar.MissingDay::date).toList());
        assertTrue(s.missing().get(0).orphaned());
        // the same rows are ordinary Draft / Sent back for their own owner
        Strip own = DailyReportCalendar.build(TODAY, d(23), Set.of(), Set.of(), filed, OLD_POC);
        assertEquals("sent_back", status(own, d(23)));
        assertEquals("draft", status(own, d(24)));
        assertNull(own.days().get(0).note());
    }

    @Test
    void todayIsTheBusinessDayAt0030IstNotTheJvmDay() {
        // 00:30 IST on 26 Nov 2026 = 19:00 UTC on 25 Nov 2026
        BusinessClock afterMidnight = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-25T19:00:00Z"), ZoneOffset.UTC));
        assertEquals(LocalDate.of(2026, 11, 25), LocalDate.ofInstant(afterMidnight.instant(), ZoneOffset.UTC)); // the JVM/UTC date
        assertEquals(TODAY, afterMidnight.today());                                                             // the business day
        Strip s = DailyReportCalendar.build(afterMidnight.today(), d(23), Set.of(), Set.of(), Map.of(), POC);
        assertEquals("due", status(s, TODAY));
        assertEquals("missed", status(s, d(25)));
        // 23:59 IST on 25 Nov = 18:29 UTC: still the 25th
        BusinessClock beforeMidnight = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-25T18:29:00Z"), ZoneOffset.UTC));
        assertEquals(d(25), beforeMidnight.today());
        assertEquals("due", status(DailyReportCalendar.build(beforeMidnight.today(), d(23), Set.of(), Set.of(), Map.of(), POC), d(25)));
    }
}
