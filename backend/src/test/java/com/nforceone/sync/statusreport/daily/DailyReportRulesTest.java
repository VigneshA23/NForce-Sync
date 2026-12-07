package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportCalendar.Filed;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** future, window, weekend, holiday, duplicate (and the orphan exception); and that earlier unfiled days block nothing. */
class DailyReportRulesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 26);
    static final long POC = 1L, OLD = 9L;
    static final LocalDate FROM = LocalDate.of(2026, 11, 23);

    private static LocalDate d(int day) { return LocalDate.of(2026, 11, day); }

    private static List<String> codes(List<RuleIssue> issues) { return issues.stream().map(RuleIssue::code).toList(); }

    private static List<RuleIssue> check(LocalDate date, Set<LocalDate> hol, Filed holder) {
        return DailyReportRules.check(date, TODAY, FROM, hol, holder, POC);
    }

    @Test
    void everyDateInAMessageIsWrittenDayMonthYear_asSyncShowsDatesEverywhere() {
        assertEquals("Thursday 26-11-2026", DailyReportRules.describe(d(26)));
        assertEquals("26-11-2026", DailyReportRules.dmy(d(26)));
        assertEquals("05-01-2027", DailyReportRules.dmy(LocalDate.of(2027, 1, 5)));        // zero padded, never month first
        assertEquals("26-11-2026", DailyReportRules.dmy("2026-11-26"));
        assertEquals("not a date", DailyReportRules.dmy("not a date"));                       // anything else comes back as it was
        assertEquals("", DailyReportRules.dmy((LocalDate) null));
        // and the real messages use it
        assertEquals("You cannot create a report for a future date (Friday 27-11-2026).", check(d(27), Set.of(), null).get(0).message());
        assertEquals("Wednesday 25-11-2026 is a company holiday. Reports are filed on working days only.", check(d(25), Set.of(d(25)), null).get(0).message());
        assertEquals("Friday 20-11-2026 is before reporting started for this project (from Monday 23-11-2026).", check(d(20), Set.of(), null).get(0).message());
        assertEquals("A daily report for Monday 23-11-2026 already exists. Open that report instead of creating another.",
                check(d(23), Set.of(), new Filed(41, "DRAFT", POC)).get(0).message());
        assertTrue(DailyReportRules.describe(d(26)).matches("[A-Z][a-z]+day \\d{2}-\\d{2}-\\d{4}"));
    }

    @Test
    void aFutureDateIsRefused() {
        assertEquals(List.of("future"), codes(check(d(27), Set.of(), null)));
    }

    @Test
    void aDateBeforeReportingStartedIsRefused() {
        assertEquals(List.of("outside_window"), codes(check(d(20), Set.of(), null)));
    }

    @Test
    void weekendsAndHolidaysAreRefused() {
        // Saturday 28 Nov is after today: "future" wins
        assertEquals(List.of("future"), codes(check(LocalDate.of(2026, 11, 28), Set.of(), null)));
        // a weekend inside the window, with the start moved back to cover it
        List<RuleIssue> sat = DailyReportRules.check(d(21), TODAY, d(16), Set.of(), null, POC);
        assertEquals(List.of("weekend"), codes(sat));
        List<RuleIssue> hol = DailyReportRules.check(d(25), TODAY, FROM, Set.of(d(25)), null, POC);
        assertEquals(List.of("holiday"), codes(hol));
    }

    @Test
    void aSecondLiveReportForTheSameDayIsADuplicateWithAPointerToTheFirst() {
        List<RuleIssue> r = check(d(23), Set.of(), new Filed(41, "DRAFT", POC));
        assertEquals(List.of("duplicate"), codes(r));
        assertEquals(41L, r.get(0).existingReportId());
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), new Filed(42, "APPROVED", OLD)))); // Approved by a previous POC still holds the day
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), new Filed(43, "SUBMITTED", OLD))));
    }

    @Test
    void aDraftOrSentBackLeftByAPreviousPocStillHoldsTheDay_theCurrentPocOpensItInsteadOfStartingAnother() {
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), new Filed(44, "SENT_BACK", OLD))));
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), new Filed(45, "DRAFT", OLD))));
        assertEquals(List.of("duplicate"), codes(check(d(23), Set.of(), new Filed(46, "DRAFT", POC))));
    }

    @Test
    void earlierUnfiledDaysBlockNothing_anyOwedDayCanBeFiledInAnyOrder() {
        // 23 Nov (Mon) to 25 Nov (Wed) have no report at all, and it is Thursday 26 Nov: filing the 26th is fine
        assertEquals(List.of(), check(d(26), Set.of(), null));
        // and so is filing the 24th while the 23rd is still open, or the 25th before the 24th
        assertEquals(List.of(), check(d(24), Set.of(), null));
        assertEquals(List.of(), check(d(25), Set.of(), null));
        // a holiday in between changes nothing either
        assertEquals(List.of(), check(d(26), Set.of(d(24)), null));
    }

    @Test
    void theFirstOwedDayNeedsNothingBeforeIt() {
        assertEquals(List.of(), check(FROM, Set.of(), null));
    }
}
