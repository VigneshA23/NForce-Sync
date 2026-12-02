package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import com.nforceone.sync.statusreport.daily.WeeklyReportCalendar.Week;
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
 * The Weekly Report's pure rules: validator (daily rules, only the summary required), the week rules (window, owed, back-limit,
 * duplicate, independence) and the calendar statuses (including the "late" label's boundaries). No Spring, no database, no clock.
 * Weeks used: Monday 23 Nov 2026 ... Friday 27 Nov 2026, and the weeks before and after it.
 */
class WeeklyReportPureTest {

    static final LocalDate W0 = LocalDate.of(2026, 11, 23);          // a Monday
    static final LocalDate FRI = LocalDate.of(2026, 11, 27);
    static final LocalDate NEXT_MON = LocalDate.of(2026, 11, 30);

    static DailyReportBody body(Long project, String date, String summary) {
        return new DailyReportBody(project, null, null, null, date, null, null, null, summary, null, null, null, null, null, null, null, null);
    }

    static List<String> paths(List<DailyReportIssue> l) {
        return l.stream().map(DailyReportIssue::path).toList();
    }

    /* ---------------------------------------------------------------------------------------------- validator */

    @Test
    void onlyTheProjectTheWeekAndTheSummaryAreRequired() {
        assertTrue(WeeklyReportValidator.validate(body(10L, "2026-11-23", "A short summary")).isEmpty());
        List<DailyReportIssue> all = WeeklyReportValidator.validate(body(null, null, "  "));
        assertEquals(List.of("details.project", "details.date", "summaryBlock.summary"), paths(all));
        assertTrue(all.stream().noneMatch(DailyReportIssue::format), "required fields are not format issues, so a draft can be saved without them");
    }

    @Test
    void nothingStricterThanDailyScopeTestsDefectsPlanAndPeopleAreOptional() {
        // every other field blank / absent: still submittable
        assertTrue(WeeklyReportValidator.validate(body(10L, "2026-11-30", "only the summary")).isEmpty());
    }

    @Test
    void theDailyFormatRulesStillApplyToWhatIsTyped() {
        DailyReportBody bad = new DailyReportBody(10L, null, null, null, "2026-11-23", null, null, null, "s", null, null, null, null,
                new DailyReportBody.Defects("two", null, null, null, null), null, null, null);
        List<DailyReportIssue> issues = WeeklyReportValidator.formatIssues(bad);
        assertEquals(List.of("defects[0].raised"), paths(issues));
        assertTrue(issues.get(0).format());
        DailyReportBody tooLong = body(10L, "2026-11-23", "x".repeat(DailyReportValidator.MAX_LONG + 1));
        assertTrue(WeeklyReportValidator.formatIssues(tooLong).stream().anyMatch(i -> i.path().equals("summaryBlock.summary")));
    }

    @Test
    void issuesAreWordedForAWeekNotForADay() {
        DailyReportBody b = new DailyReportBody(10L, null, null, null, "2026-13-45", null, null, "Purple", "s", null, null, null, null,
                new DailyReportBody.Defects("two", "x", null, null, null), null, List.of("p".repeat(DailyReportValidator.MAX_ITEM + 1)), null);
        List<DailyReportIssue> issues = WeeklyReportValidator.formatIssues(b);
        assertTrue(issues.stream().anyMatch(i -> i.path().equals("details.date") && i.label().equals("Week starting") && i.message().equals("Week starting must be a valid date")), issues.toString());
        assertTrue(issues.stream().anyMatch(i -> i.path().equals("details.status") && i.message().startsWith("Status this week must be one of")), issues.toString());
        assertTrue(issues.stream().anyMatch(i -> i.path().equals("defects[0].raised") && i.message().contains("Raised this week")), issues.toString());
        assertTrue(issues.stream().anyMatch(i -> i.path().equals("defects[0].closed") && i.message().contains("Closed this week")), issues.toString());
        assertTrue(issues.stream().anyMatch(i -> i.section().equals("Plan for next week") && i.message().startsWith("Plan for next week item 1")), issues.toString());
        assertTrue(issues.stream().noneMatch(i -> (i.section() + i.label() + i.message()).matches("(?s).*(tomorrow|today|Today).*")), issues.toString());
    }

    @Test
    void aWeekThatDoesNotStartOnAMondayCannotEvenBeSaved() {
        List<DailyReportIssue> issues = WeeklyReportValidator.formatIssues(body(10L, "2026-11-24", "s")); // a Tuesday
        assertEquals(List.of("details.date"), paths(issues));
        assertTrue(issues.get(0).format());
        assertTrue(WeeklyReportValidator.formatIssues(body(10L, "2026-11-23", "s")).isEmpty());
        assertTrue(WeeklyReportValidator.formatIssues(body(10L, null, "s")).isEmpty()); // no week yet is a draft
    }

    @Test
    void theSprintDateLogicAppliesOnlyWhenBothDatesAreTyped() {
        DailyReportBody b = new DailyReportBody(10L, null, "2026-11-20", "2026-11-10", "2026-11-23", null, null, null, "s", null, null, null, null, null, null, null, null);
        assertEquals(List.of("details.sprintEnd"), paths(WeeklyReportValidator.validate(b)));
        DailyReportBody one = new DailyReportBody(10L, null, "2026-11-20", null, "2026-11-23", null, null, null, "s", null, null, null, null, null, null, null, null);
        assertTrue(WeeklyReportValidator.validate(one).isEmpty());
    }

    /* ---------------------------------------------------------------------------------------------- week rules */

    private static List<String> codes(List<RuleIssue> l) {
        return l.stream().map(RuleIssue::code).toList();
    }

    private static List<RuleIssue> check(LocalDate monday, LocalDate today, LocalDate firstOwed, Set<LocalDate> hol, Set<LocalDate> exc,
                                         DailyReportCalendar.Filed holder, long poc, boolean admin, boolean submit) {
        return WeeklyReportRules.check(monday, today, firstOwed, hol, exc, holder, poc, admin, false, 4, submit);
    }

    @Test
    void anAdminsOverrideDraftHoldsTheWeekAgainstAnotherAdminButNotAgainstThePoc() {
        var adminDraft = new DailyReportCalendar.Filed(8, "DRAFT", 7);                 // owner 7 is an admin; the POC is 1
        // another admin filing: duplicate (their colleague's work is not silently discarded)
        assertEquals(List.of("duplicate"), codes(WeeklyReportRules.check(W0, FRI, W0, Set.of(), Set.of(), adminDraft, 1, true, true, 4, false)));
        // the POC filing: the override draft is superseded (no issue)
        assertEquals(List.of(), codes(WeeklyReportRules.check(W0, FRI, W0, Set.of(), Set.of(), adminDraft, 1, false, true, 4, false)));
        // an admin filing over a previous POC's orphan: still allowed
        assertEquals(List.of(), codes(WeeklyReportRules.check(W0, FRI, W0, Set.of(), Set.of(), new DailyReportCalendar.Filed(9, "DRAFT", 2), 1, true, false, 4, false)));
    }

    @Test
    void aValidCurrentWeekPassesAndNothingAboutEarlierWeeksBlocksIt() {
        // earlier weeks are unfiled and nothing is passed about them: weeks are independent
        assertEquals(List.of(), check(W0, FRI, LocalDate.of(2026, 9, 7), Set.of(), Set.of(), null, 1, false, true));
    }

    @Test
    void notMondayFutureAndBeforeTheFirstOwedWeekAreRefused() {
        assertEquals(List.of("not_monday"), codes(check(LocalDate.of(2026, 11, 24), FRI, W0, Set.of(), Set.of(), null, 1, false, false)));
        assertEquals(List.of("future"), codes(check(NEXT_MON, FRI, W0, Set.of(), Set.of(), null, 1, false, false)));
        assertEquals(List.of("outside_window"), codes(check(W0.minusWeeks(1), FRI, W0, Set.of(), Set.of(), null, 1, false, false)));
    }

    @Test
    void aWeekIsOwedOnlyWhenSomeWorkingDayIsNeitherAHolidayNorExcused() {
        Set<LocalDate> allHolidays = Set.of(W0, W0.plusDays(1), W0.plusDays(2), W0.plusDays(3), FRI);
        assertEquals(List.of("not_owed"), codes(check(W0, FRI, W0, allHolidays, Set.of(), null, 1, false, false)));
        assertEquals(List.of("not_owed"), codes(check(W0, FRI, W0, Set.of(W0, W0.plusDays(1)), Set.of(W0.plusDays(2), W0.plusDays(3), FRI), null, 1, false, false)));
        // one working day left: still owed (a Monday holiday plus four excused days is NOT owed; four holidays plus one open day is)
        assertEquals(List.of(), codes(check(W0, FRI, W0, Set.of(W0), Set.of(W0.plusDays(1), W0.plusDays(2), W0.plusDays(3)), null, 1, false, false)));
    }

    @Test
    void thePocMayFileUpToFourWeeksBackAndOnlyAnAdminBeyond() {
        LocalDate today = LocalDate.of(2027, 1, 8);                                   // Friday; this week starts Mon 4 Jan 2027
        LocalDate fourBack = LocalDate.of(2026, 12, 7), fiveBack = LocalDate.of(2026, 11, 30);
        assertEquals(4, WeeklyReportCalendar.weeksBack(fourBack, today));
        assertEquals(List.of(), codes(check(fourBack, today, W0, Set.of(), Set.of(), null, 1, false, true)));
        assertEquals(List.of("too_old"), codes(check(fiveBack, today, W0, Set.of(), Set.of(), null, 1, false, true)));
        assertEquals(List.of(), codes(check(fiveBack, today, W0, Set.of(), Set.of(), null, 1, true, true)));   // admin override
    }

    @Test
    void aLiveReportHoldsTheWeekExceptAnOrphanOfAPreviousPoc() {
        var byMe = new DailyReportCalendar.Filed(5, "DRAFT", 1);
        var orphan = new DailyReportCalendar.Filed(6, "DRAFT", 2);
        var submittedByOther = new DailyReportCalendar.Filed(7, "SUBMITTED", 2);
        assertEquals(List.of("duplicate"), codes(check(W0, FRI, W0, Set.of(), Set.of(), byMe, 1, false, false)));
        assertEquals(5L, check(W0, FRI, W0, Set.of(), Set.of(), byMe, 1, false, false).get(0).existingReportId());
        assertEquals(List.of(), codes(check(W0, FRI, W0, Set.of(), Set.of(), orphan, 1, false, false)));
        assertEquals(List.of("duplicate"), codes(check(W0, FRI, W0, Set.of(), Set.of(), submittedByOther, 1, false, false)));
    }

    @Test
    void aDraftMayBeSavedEarlyInTheWeekButSubmitWaitsForTheLastWorkingDay() {
        LocalDate thursday = LocalDate.of(2026, 11, 26);
        assertEquals(List.of(), codes(check(W0, thursday, W0, Set.of(), Set.of(), null, 1, false, false)));       // save
        assertEquals(List.of("not_open"), codes(check(W0, thursday, W0, Set.of(), Set.of(), null, 1, false, true))); // submit
        assertEquals(List.of(), codes(check(W0, FRI, W0, Set.of(), Set.of(), null, 1, false, true)));
        // a Friday holiday moves the opening to Thursday
        assertEquals(List.of(), codes(check(W0, thursday, W0, Set.of(FRI), Set.of(), null, 1, false, true)));
    }

    /* ---------------------------------------------------------------------------------------------- calendar */

    private static Map<LocalDate, DailyReportCalendar.Filed> filed(Object... kv) {
        Map<LocalDate, DailyReportCalendar.Filed> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((LocalDate) kv[i], (DailyReportCalendar.Filed) kv[i + 1]);
        return m;
    }

    private static String status(WeeklyReportCalendar.Strip s, LocalDate monday) {
        return s.weeks().stream().filter(w -> w.weekStart().equals(monday)).findFirst().map(Week::status).orElse("(none)");
    }

    @Test
    void theStatusesAroundTheDeadline() {
        LocalDate firstOwed = LocalDate.of(2026, 10, 5);
        // Thursday 26 Nov: this week is not open yet
        assertEquals("not_open", status(WeeklyReportCalendar.build(LocalDate.of(2026, 11, 26), firstOwed, Set.of(), Set.of(), filed(), 1, 4), W0));
        // Friday 27 Nov and Monday 30 Nov (the day after the week): due. Tuesday 1 Dec: late.
        assertEquals("due", status(WeeklyReportCalendar.build(FRI, firstOwed, Set.of(), Set.of(), filed(), 1, 4), W0));
        assertEquals("due", status(WeeklyReportCalendar.build(NEXT_MON, firstOwed, Set.of(), Set.of(), filed(), 1, 4), W0));
        assertEquals("late", status(WeeklyReportCalendar.build(LocalDate.of(2026, 12, 1), firstOwed, Set.of(), Set.of(), filed(), 1, 4), W0));
    }

    @Test
    void lateBecomesMissedAfterFourWeeksBack() {
        LocalDate firstOwed = LocalDate.of(2026, 10, 5);
        LocalDate today = LocalDate.of(2026, 12, 25);                 // this week starts Mon 21 Dec
        var strip = WeeklyReportCalendar.build(today, firstOwed, Set.of(), Set.of(), filed(), 1, 4);
        assertEquals("late", status(strip, LocalDate.of(2026, 11, 23)));    // 4 weeks back
        assertEquals("missed", status(strip, LocalDate.of(2026, 11, 16)));  // 5 weeks back: only an Admin may file it
        assertEquals("due", status(strip, LocalDate.of(2026, 12, 21)));
    }

    @Test
    void holidayExcusedFiledAndOrphanedWeeks() {
        LocalDate firstOwed = LocalDate.of(2026, 11, 2);
        LocalDate today = LocalDate.of(2026, 11, 27);
        Set<LocalDate> hol = Set.of(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 13));
        Set<LocalDate> exc = Set.of(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 20));
        var strip = WeeklyReportCalendar.build(today, firstOwed, hol, exc, filed(
                LocalDate.of(2026, 11, 2), new DailyReportCalendar.Filed(1, "APPROVED", 1),
                W0, new DailyReportCalendar.Filed(2, "DRAFT", 9)), 1, 4);
        assertEquals("approved", status(strip, LocalDate.of(2026, 11, 2)));
        assertEquals("holiday", status(strip, LocalDate.of(2026, 11, 9)));
        assertEquals("excused", status(strip, LocalDate.of(2026, 11, 16)));
        assertEquals("previous_poc", status(strip, W0));
        // the orphaned week is listed as still to file; holiday / excused / approved weeks are not
        assertEquals(List.of(W0), strip.missing().stream().map(WeeklyReportCalendar.MissingWeek::weekStart).toList());
    }

    @Test
    void anUnfiledWeekNeverBlocksTheNextAndNothingBeforeTheFirstOwedWeekIsShown() {
        LocalDate firstOwed = LocalDate.of(2026, 11, 16);
        LocalDate today = LocalDate.of(2026, 12, 1);
        var strip = WeeklyReportCalendar.build(today, firstOwed, Set.of(), Set.of(), filed(W0, new DailyReportCalendar.Filed(3, "SUBMITTED", 1)), 1, 4);
        assertEquals("(none)", status(strip, LocalDate.of(2026, 11, 9)));        // before the first owed week
        assertEquals("late", status(strip, LocalDate.of(2026, 11, 16)));         // unfiled ...
        assertEquals("submitted", status(strip, W0));                            // ... and the next week was still submitted
        assertEquals(LocalDate.of(2026, 11, 16), strip.nextRequired());
        assertNull(WeeklyReportCalendar.build(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 7), Set.of(), Set.of(), filed(), 1, 4).nextRequired(),
                "weekly reports that start in the future owe nothing yet");
        assertTrue(WeeklyReportCalendar.build(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 7), Set.of(), Set.of(), filed(), 1, 4).weeks().isEmpty());
    }

    @Test
    void theFirstOwedWeekIsTheLaterOfTheSettingAndTheProjectsFirstFullWeek() {
        WeeklySettings s = new WeeklySettings("2026-12-07", 4);
        assertEquals(LocalDate.of(2026, 12, 7), s.firstOwedMonday(LocalDate.of(2026, 11, 3)));      // project older than the go-live
        assertEquals(LocalDate.of(2026, 12, 14), s.firstOwedMonday(LocalDate.of(2026, 12, 8)));     // started mid-week: its first FULL week
        assertEquals(LocalDate.of(2026, 12, 14), new WeeklySettings("2026-12-09", 4).firstOwedMonday(LocalDate.of(2026, 11, 3)));
        assertEquals(4, s.backWeeks());
        assertFalse(WeeklyReportCalendar.isOwed(W0, Set.of(W0, W0.plusDays(1), W0.plusDays(2), W0.plusDays(3), FRI), Set.of()));
    }
}
