package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Filed;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** future, window, weekend, holiday, duplicate (and the orphan exception) and "earlier days first". */
class DailyReportRulesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 26);
    static final long POC = 1L, OLD = 9L;
    static final LocalDate FROM = LocalDate.of(2026, 11, 23);

    private static LocalDate d(int day) { return LocalDate.of(2026, 11, day); }

    private static List<String> codes(List<RuleIssue> issues) { return issues.stream().map(RuleIssue::code).toList(); }

    private static List<RuleIssue> check(LocalDate date, Set<LocalDate> hol, Set<LocalDate> excused, Map<LocalDate, Filed> before, Filed holder, boolean quick) {
        return DailyReportRules.check(date, TODAY, FROM, hol, excused, before, holder, POC, quick);
    }

    @Test
    void aFutureDateIsRefused() {
        assertEquals(List.of("future"), codes(check(d(27), Set.of(), Set.of(), Map.of(), null, false)));
    }

    @Test
    void aDateBeforeReportingStartedIsRefused() {
        assertEquals(List.of("outside_window"), codes(check(d(20), Set.of(), Set.of(), Map.of(), null, false)));
    }

    @Test
    void weekendsAndHolidaysAreRefused() {
        // Saturday 28 Nov is after today: "future" wins
        assertEquals(List.of("future"), codes(check(LocalDate.of(2026, 11, 28), Set.of(), Set.of(), Map.of(), null, false)));
        // a weekend inside the window, with the start moved back to cover it
        List<RuleIssue> sat = DailyReportRules.check(d(21), TODAY, d(16), Set.of(), Set.of(), Map.of(), null, POC, true);
        assertEquals(List.of("weekend"), codes(sat));
        List<RuleIssue> hol = DailyReportRules.check(d(25), TODAY, FROM, Set.of(d(25)), Set.of(), Map.of(), null, POC, true);
        assertEquals(List.of("holiday"), codes(hol));
    }

    @Test
    void aSecondLiveReportForTheSameDayIsADuplicateWithAPointerToTheFirst() {
        List<RuleIssue> r = check(d(23), Set.of(), Set.of(), Map.of(), new Filed(41, "DRAFT", POC), true);
        assertEquals(List.of("duplicate"), codes(r));
        assertEquals(41L, r.get(0).existingReportId());
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), Set.of(), Map.of(), new Filed(42, "APPROVED", OLD), true))); // Approved by a previous POC still holds the day
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), Set.of(), Map.of(), new Filed(43, "SUBMITTED", OLD), true)));
    }

    @Test
    void aDraftOrSentBackLeftByAPreviousPocDoesNotHoldTheDay() {
        assertEquals(List.of(), check(d(23), Set.of(), Set.of(), Map.of(), new Filed(44, "SENT_BACK", OLD), false));
        assertEquals(List.of(), check(d(23), Set.of(), Set.of(), Map.of(), new Filed(45, "DRAFT", OLD), false));
        // but the current POC's own draft does
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), Set.of(), Map.of(), new Filed(46, "DRAFT", POC), false)));
    }

    @Test
    void earlierWorkingDaysMustBeSubmittedOrApprovedFirst() {
        Map<LocalDate, Filed> before = new HashMap<>();
        before.put(d(23), new Filed(1, "DRAFT", POC));            // a draft does not count
        before.put(d(24), new Filed(2, "SUBMITTED", POC));        // submitted counts
        List<RuleIssue> r = check(d(26), Set.of(), Set.of(), before, null, false);
        assertEquals(List.of("missed_days"), codes(r));
        assertEquals(List.of(d(23), d(25)), r.get(0).missing());
        assertTrue(r.get(0).message().startsWith("Submit the missing daily reports first, in date order: Monday 11/23/2026"));
        // quick (saving an unchanged day) skips it
        assertEquals(List.of(), check(d(26), Set.of(), Set.of(), before, null, true));
    }

    @Test
    void anExcusedOrHolidayDayDoesNotBlockTheNextOne() {
        Map<LocalDate, Filed> before = Map.of(d(23), new Filed(1, "APPROVED", POC));
        assertEquals(List.of(), check(d(26), Set.of(d(24)), Set.of(d(25)), before, null, false));
        assertEquals(List.of("missed_days"), codes(check(d(26), Set.of(d(24)), Set.of(), before, null, false)));
    }

    @Test
    void theFirstOwedDayNeedsNothingBeforeIt() {
        assertEquals(List.of(), check(FROM, Set.of(), Set.of(), Map.of(), null, false));
    }
}
