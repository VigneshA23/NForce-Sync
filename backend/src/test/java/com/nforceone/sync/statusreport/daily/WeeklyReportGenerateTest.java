package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportBody.BlockerRow;
import com.nforceone.sync.statusreport.daily.DailyReportBody.Defects;
import com.nforceone.sync.statusreport.daily.DailyReportBody.TestRow;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos.Generated;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Generate": the pure merge ({@link WeeklyReportGenerator}) and the service gate (every owed working day of the week must have an
 * APPROVED daily report). The clock is Friday 27 Nov 2026; the week of Monday 23 Nov is the first owed week of project P1.
 */
class WeeklyReportGenerateTest {

    static final Instant FRI_27_NOV = Instant.parse("2026-11-27T05:00:00Z");
    static final LocalDate MON = LocalDate.of(2026, 11, 23);

    StatusReportWorld w = new StatusReportWorld().withPocA();

    /* ------------------------------------------------------------------------------------------ the merge */

    private static DailyReportBody day(String date, String summary, String raised, String closed, String open, String critHigh, String comment,
                                       List<TestRow> tests, List<BlockerRow> blockers, List<String> plan, String status) {
        return new DailyReportBody(10L, "3", "2026-11-02", "2026-11-27", date, "A", "B", status, summary, "Scope " + date, "Dev " + date, "QA " + date,
                tests, new Defects(raised, closed, open, critHigh, comment), blockers, plan, null);
    }

    private static List<WeeklyReportGenerator.Day> twoDays() {
        return List.of(
                new WeeklyReportGenerator.Day(LocalDate.of(2026, 11, 24), day("2026-11-24", "Tuesday work", "1", "0", "5", "2", "one new",
                        List.of(new TestRow("Login", "10", "8", "6", "1", "1", "ok")),
                        List.of(new BlockerRow("API down", "Ravi", "2026-11-24", "Open", "waiting")), List.of("Plan Tue"), "Amber")),
                new WeeklyReportGenerator.Day(LocalDate.of(2026, 11, 23), day("2026-11-23", "Monday work", "2", "1", "4", "1", "two new",
                        List.of(new TestRow("Cart", "5", "5", "5", "0", "0", "")),
                        List.of(new BlockerRow("API down", "ravi ", "2026-11-23", "Open", "first seen"), new BlockerRow("No VPN", "Sam", "2026-11-23", "Open", "")),
                        List.of("Plan Mon"), "Green")));
    }

    @Test
    void textSectionsAreDatedBulletsInDayOrderEvenWhenTheDaysComeInAnyOrder() {
        DailyReportBody g = WeeklyReportGenerator.generate(10L, MON, twoDays());
        assertEquals("• 23-11-2026: Monday work\n• 24-11-2026: Tuesday work", g.summary());
        assertEquals("• 23-11-2026: Scope 2026-11-23\n• 24-11-2026: Scope 2026-11-24", g.scope());
        assertEquals("• 23-11-2026: Dev 2026-11-23\n• 24-11-2026: Dev 2026-11-24", g.devSummary());
        assertEquals("• 23-11-2026: QA 2026-11-23\n• 24-11-2026: QA 2026-11-24", g.qaSummary());
        assertEquals("2026-11-23", g.date());
        assertEquals(10L, g.projectId());
    }

    @Test
    void aDayWithNothingTypedAddsNoBullet() {
        List<WeeklyReportGenerator.Day> days = List.of(
                new WeeklyReportGenerator.Day(MON, day("2026-11-23", "  ", "0", "0", "0", "0", null, List.of(), List.of(), List.of("p"), "Green")),
                new WeeklyReportGenerator.Day(MON.plusDays(1), day("2026-11-24", "Only Tuesday", "0", "0", "0", "0", "", List.of(), List.of(), List.of("p"), "Green")));
        DailyReportBody g = WeeklyReportGenerator.generate(10L, MON, days);
        assertEquals("• 24-11-2026: Only Tuesday", g.summary());
        assertEquals("", g.defects().comments());
    }

    @Test
    void defectCountsAreTotalledAndOpenAndCriticalAreTheLastDaysSnapshot() {
        Defects d = WeeklyReportGenerator.generate(10L, MON, twoDays()).defects();
        assertEquals("3", d.raised());          // 2 + 1
        assertEquals("1", d.closed());          // 1 + 0
        assertEquals("5", d.open());            // Tuesday, the last day: a snapshot, not a sum
        assertEquals("2", d.critHigh());
        assertEquals("• 23-11-2026: two new\n• 24-11-2026: one new", d.comments());
    }

    @Test
    void testRowsAreListedPerDayWithTheDateInFrontOfTheModule() {
        List<TestRow> t = WeeklyReportGenerator.generate(10L, MON, twoDays()).tests();
        assertEquals(2, t.size());
        assertEquals("23-11-2026 · Cart", t.get(0).module());
        assertEquals("5", t.get(0).planned());
        assertEquals("24-11-2026 · Login", t.get(1).module());
        assertEquals("8", t.get(1).executed());
    }

    @Test
    void aBlockerSeenOnSeveralDaysIsOneRowWithItsLatestStatusAndOthersStay() {
        List<BlockerRow> b = WeeklyReportGenerator.generate(10L, MON, twoDays()).blockers();
        assertEquals(2, b.size());
        assertEquals("API down", b.get(0).blocker());     // first seen first, but the later day's row (same blocker and owner, ignoring case and spaces)
        assertEquals("waiting", b.get(0).notes());
        assertEquals("No VPN", b.get(1).blocker());
    }

    @Test
    void planStatusAndSprintComeFromTheLastDay() {
        DailyReportBody g = WeeklyReportGenerator.generate(10L, MON, twoDays());
        assertEquals(List.of("Plan Tue"), g.plan());
        assertEquals("Amber", g.status());
        assertEquals("3", g.sprint());
        assertEquals("2026-11-02", g.sprintStart());
        assertEquals("2026-11-27", g.sprintEnd());
    }

    /* ------------------------------------------------------------------------------------------ the gate */

    private static StatusReportRejection rejection(Executable e) {
        return (StatusReportRejection) assertThrows(StatusReportRejection.class, e);
    }

    private static List<String> messages(StatusReportRejection r) {
        return r.getRules().stream().map(x -> ((RuleIssue) x).message()).toList();
    }

    private long approvedDaily(String date) {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, date)).id();
        w.service.submit(w.a.getEmail(), id);
        w.review.approve(w.lead1.getEmail(), id, (long) w.store.recs.get(id).version);
        return id;
    }

    private static DailyReportBody ask(String monday) {
        return new DailyReportBody(10L, null, null, null, monday, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private void approveWholeWeek() {
        for (String d : List.of("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) approvedDaily(d);
    }

    @Test
    void aWeekWithEveryDayApprovedGeneratesAndNamesTheDaysItUsed() {
        w.at(FRI_27_NOV);
        approveWholeWeek();
        Generated g = w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null);
        assertEquals(5, g.days().size());
        assertTrue(g.body().summary().startsWith("• 23-11-2026: Summary for 2026-11-23"));
        assertTrue(g.body().summary().endsWith("• 27-11-2026: Summary for 2026-11-27"));
        assertEquals("10", g.body().defects().raised());              // 2 a day, five days
        assertEquals("2026-11-23", g.body().date());
        assertEquals(0, w.store.recs.values().stream().filter(r -> r.type.equals("WEEKLY")).count());   // nothing was saved
    }

    @Test
    void aPendingRejectedDraftOrMissingDayBlocksItAndEachIsNamed() {
        w.at(FRI_27_NOV);
        approvedDaily("2026-11-23");
        long pending = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id();
        w.service.submit(w.a.getEmail(), pending);                                              // waiting for approval
        long rejected = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-25")).id();
        w.service.submit(w.a.getEmail(), rejected);
        w.review.sendBack(w.lead1.getEmail(), rejected, (long) w.store.recs.get(rejected).version, "Fix the numbers");
        w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-26"));                // still a draft
        // 27 Nov: nothing filed at all
        StatusReportRejection r = rejection(() -> w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null));
        assertEquals(List.of("week_not_ready"), r.getRules().stream().map(x -> ((RuleIssue) x).code()).distinct().toList());
        List<String> m = messages(r);
        assertEquals(4, m.size(), m.toString());
        assertTrue(m.get(0).contains("24-11-2026") && m.get(0).contains("waiting for approval"), m.get(0));
        assertTrue(m.get(1).contains("25-11-2026") && m.get(1).contains("rejected"), m.get(1));
        assertTrue(m.get(2).contains("26-11-2026") && m.get(2).contains("still a draft"), m.get(2));
        assertTrue(m.get(3).contains("27-11-2026") && m.get(3).contains("no daily report was filed"), m.get(3));
    }

    @Test
    void holidaysAndExcusedDaysAreNotOwedSoTheyDoNotBlockAndAreNotMerged() {
        w.at(FRI_27_NOV);
        w.holidayDates.add(LocalDate.parse("2026-11-23"));
        w.store.excuse(10L, LocalDate.parse("2026-11-24"));
        approvedDaily("2026-11-25");
        approvedDaily("2026-11-26");
        approvedDaily("2026-11-27");
        Generated g = w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null);
        assertEquals(List.of(LocalDate.parse("2026-11-25"), LocalDate.parse("2026-11-26"), LocalDate.parse("2026-11-27")), g.days());
        assertFalse(g.body().summary().contains("23-11-2026"));
    }

    @Test
    void aWeekThatIsAllHolidaysIsRefusedAsNotOwed_notGeneratedEmpty() {
        w.at(FRI_27_NOV);
        for (String d : List.of("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) w.holidayDates.add(LocalDate.parse(d));
        assertEquals(List.of("not_owed"), rejection(() -> w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null)).getRules().stream().map(x -> ((RuleIssue) x).code()).toList());
    }

    @Test
    void anApprovedDailyFiledByAPreviousPocStillCounts() {
        w.at(FRI_27_NOV);
        approveWholeWeek();
        w.store.recs.values().forEach(r -> { if (r.type.equals("DAILY")) r.ownerId = w.b.getId(); });   // all filed by someone else
        assertEquals(5, w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null).days().size());
    }

    @Test
    void theWeekRulesStillApply_notAMondayAFutureWeekAndOnlyTheFilingPocMayGenerate() {
        w.at(FRI_27_NOV);
        approveWholeWeek();
        assertEquals(List.of("not_monday"), rejection(() -> w.weekly.generate(w.a.getEmail(), ask("2026-11-24"), null)).getRules().stream().map(x -> ((RuleIssue) x).code()).toList());
        assertEquals(List.of("future"), rejection(() -> w.weekly.generate(w.a.getEmail(), ask("2026-11-30"), null)).getRules().stream().map(x -> ((RuleIssue) x).code()).toList());
        for (var who : List.of(w.b, w.pm1, w.lead1, w.pm2, w.admin, w.superAdmin)) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> w.weekly.generate(who.getEmail(), ask("2026-11-23"), null));
            assertEquals(403, ex.getStatusCode().value());
        }
    }

    @Test
    void aDraftOfTheSameWeekDoesNotBlockGeneratingWhenItIsTheOneBeingEdited() {
        w.at(FRI_27_NOV);
        approveWholeWeek();
        long draft = w.weekly.create(w.a.getEmail(), WeeklyReportServiceTest.week(10L, "2026-11-23", "typed by hand")).id();
        assertEquals("duplicate", ((RuleIssue) rejection(() -> w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), null)).getRules().get(0)).code());
        assertEquals(5, w.weekly.generate(w.a.getEmail(), ask("2026-11-23"), draft).days().size());
    }
}
