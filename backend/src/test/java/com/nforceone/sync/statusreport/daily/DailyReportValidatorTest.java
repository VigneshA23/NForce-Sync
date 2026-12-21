package com.nforceone.sync.statusreport.daily;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The checkpoint's field rules, ported: required fields, number rules, lengths, the "N to fix" counts. */
class DailyReportValidatorTest {

    private static DailyReportBody.TestRow row(String m, String p, String e, String ps, String f, String b, String r) {
        return new DailyReportBody.TestRow(m, p, e, ps, f, b, r);
    }

    private static DailyReportBody with(DailyReportBody v, List<DailyReportBody.TestRow> tests, DailyReportBody.Defects d,
                                        List<DailyReportBody.BlockerRow> blockers, List<String> plan) {
        return new DailyReportBody(v.projectId(), v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(), v.status(),
                v.summary(), v.scope(), v.devSummary(), v.qaSummary(), tests, d, blockers, plan, null);
    }

    private static boolean has(List<DailyReportIssue> issues, String path) {
        return issues.stream().anyMatch(i -> i.path().equals(path));
    }

    @Test
    void aCompleteReportHasNoIssues() {
        assertEquals(List.of(), DailyReportValidator.validate(DailyFixtures.valid(10L, "2026-11-26")));
    }

    @Test
    void theEmptyFormShows25ToFixAndTheSameSectionCountsAsTheScreenshot() {
        List<DailyReportIssue> issues = DailyReportValidator.validate(DailyFixtures.emptyForm());
        Map<String, Integer> bySection = new LinkedHashMap<>();
        for (DailyReportIssue i : issues) bySection.merge(i.section(), 1, Integer::sum);
        assertEquals(25, issues.size());
        assertEquals(Map.of("Details", 8, "Summary", 4, "Test execution", 7, "Defects raised today", 5, "Plan for tomorrow", 1), bySection);
    }

    @Test
    void anEmptyFormHasNoFormatIssuesSoADraftCanBeSavedHalfFilled() {
        assertEquals(List.of(), DailyReportValidator.formatIssues(DailyFixtures.emptyForm()));
        assertEquals(List.of(), DailyReportValidator.formatIssues(DailyFixtures.draftOnly(10L, "2026-11-26")));
    }

    @Test
    void sprintNumberAcceptsPlainAndPrefixedWholeNumbersOnly() {
        assertEquals(3, DailyReportValidator.parseSprint("3"));
        assertEquals(3, DailyReportValidator.parseSprint(" Sprint 3 "));
        assertEquals(12, DailyReportValidator.parseSprint("sprint12"));
        for (String bad : new String[]{"0", "1000", "three", "3.5", "-1", "Sprint"}) assertNull(DailyReportValidator.parseSprint(bad), bad);
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-26");
        DailyReportBody bad = new DailyReportBody(10L, "three", b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(), b.status(),
                b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null);
        assertTrue(DailyReportValidator.validate(bad).stream().anyMatch(i -> i.path().equals("details.sprint") && i.format()));
    }

    @Test
    void todaysStatusIsGreenAmberOrRedOnly() {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-26");
        for (String ok : new String[]{"Green", "Amber", "Red"}) {
            assertEquals(List.of(), DailyReportValidator.validate(new DailyReportBody(10L, b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(),
                    b.preparedBy(), b.reviewedBy(), ok, b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null)));
        }
        List<DailyReportIssue> bad = DailyReportValidator.validate(new DailyReportBody(10L, b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(),
                b.preparedBy(), b.reviewedBy(), "Blue", b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null));
        assertTrue(bad.stream().anyMatch(i -> i.path().equals("details.status") && i.format()));
    }

    @Test
    void datesMustBeRealCalendarDatesAndTheSprintMustMakeSense() {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-02-30");
        assertTrue(has(DailyReportValidator.validate(b), "details.date"));
        assertTrue(DailyReportValidator.validate(b).stream().filter(i -> i.path().equals("details.date")).allMatch(DailyReportIssue::format));

        DailyReportBody endBeforeStart = new DailyReportBody(10L, "3", "2026-11-20", "2026-11-10", "2026-11-26", "A", "B", "Green", "s", "s", "s", "s",
                b.tests(), b.defects(), b.blockers(), b.plan(), null);
        List<DailyReportIssue> i1 = DailyReportValidator.validate(endBeforeStart);
        assertTrue(i1.stream().anyMatch(i -> i.path().equals("details.sprintEnd") && i.message().contains("cannot be before")));

        DailyReportBody tooLong = new DailyReportBody(10L, "3", "2026-01-01", "2026-03-15", "2026-11-26", "A", "B", "Green", "s", "s", "s", "s",
                b.tests(), b.defects(), b.blockers(), b.plan(), null);
        assertTrue(DailyReportValidator.validate(tooLong).stream().anyMatch(i -> i.message().contains("longer than 60 days")));
        DailyReportBody exactly60 = new DailyReportBody(10L, "3", "2026-10-01", "2026-11-29", "2026-11-26", "A", "B", "Green", "s", "s", "s", "s",
                b.tests(), b.defects(), b.blockers(), b.plan(), null);
        assertFalse(DailyReportValidator.validate(exactly60).stream().anyMatch(i -> i.message().contains("longer than 60 days")));

        DailyReportBody beforeSprint = new DailyReportBody(10L, "3", "2026-11-10", "2026-11-27", "2026-11-05", "A", "B", "Green", "s", "s", "s", "s",
                b.tests(), b.defects(), b.blockers(), b.plan(), null);
        assertTrue(DailyReportValidator.validate(beforeSprint).stream().anyMatch(i -> i.path().equals("details.date") && i.message().contains("before the sprint starts")));
    }

    @Test
    void testExecutionNeedsOneCompleteRowAndTheCountRules() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        assertTrue(has(DailyReportValidator.validate(with(v, List.of(), v.defects(), List.of(), v.plan())), "tests"));
        // executed > planned, and passed + failed + blocked > executed: both refuse even a draft (the DB CHECKs say the same)
        List<DailyReportIssue> a = DailyReportValidator.formatIssues(with(v, List.of(row("M", "5", "6", "1", "1", "1", "r")), v.defects(), List.of(), v.plan()));
        assertTrue(a.stream().anyMatch(i -> i.message().startsWith("Executed (6) cannot exceed Planned (5)")));
        List<DailyReportIssue> b = DailyReportValidator.formatIssues(with(v, List.of(row("M", "9", "6", "3", "3", "3", "r")), v.defects(), List.of(), v.plan()));
        assertTrue(b.stream().anyMatch(i -> i.message().startsWith("Passed + Failed + Blocked (9) cannot exceed Executed (6)")));
        // SYNC-928: a total BELOW Executed is refused too (50 executed, only 2 accounted for) - on submit, not as a stored-value (format) problem
        DailyReportBody low = with(v, List.of(row("M", "100", "50", "2", "0", "0", "r")), v.defects(), List.of(), v.plan());
        assertTrue(DailyReportValidator.validate(low).stream().anyMatch(i -> i.path().equals("tests[0].passed")
                && i.message().equals("Passed + Failed + Blocked (2) must equal Executed (50) in Row 1") && !i.format()));
        assertTrue(DailyReportValidator.formatIssues(low).stream().noneMatch(i -> i.message().contains("must equal Executed")), "a draft may still be saved");
        // a row left half-filled is not judged yet, and a matching row is clean
        assertTrue(DailyReportValidator.validate(with(v, List.of(row("M", "100", "50", "2", null, null, "r")), v.defects(), List.of(), v.plan())).stream().noneMatch(i -> i.message().contains("must equal Executed")));
        assertTrue(DailyReportValidator.validate(with(v, List.of(row("M", "100", "50", "30", "15", "5", "r")), v.defects(), List.of(), v.plan())).stream().noneMatch(i -> i.message().contains("Executed")));
        // not whole numbers, negative, too large
        for (String bad : new String[]{"-1", "1.5", "abc", "10000001"}) {
            assertTrue(DailyReportValidator.formatIssues(with(v, List.of(row("M", bad, null, null, null, null, "r")), v.defects(), List.of(), v.plan())).stream()
                    .anyMatch(i -> i.path().equals("tests[0].planned")), bad);
        }
        assertEquals(List.of(), DailyReportValidator.formatIssues(with(v, List.of(row("M", "5.0", "5", "5", "0", "0", "r")), v.defects(), List.of(), v.plan())));
    }

    @Test
    void criticalHighCannotExceedOpenAndEveryDefectCellIsRequired() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        List<DailyReportIssue> bad = DailyReportValidator.formatIssues(with(v, v.tests(), new DailyReportBody.Defects("0", "0", "2", "3", "c"), List.of(), v.plan()));
        assertTrue(bad.stream().anyMatch(i -> i.message().equals("Critical / High open (3) cannot exceed Open now (2)")));
        List<DailyReportIssue> missing = DailyReportValidator.validate(with(v, v.tests(), null, List.of(), v.plan()));
        assertEquals(5, missing.stream().filter(i -> i.section().equals("Defects raised today")).count());
    }

    @Test
    void blockersAreOptionalButARowThatExistsMustBeComplete() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        assertEquals(List.of(), DailyReportValidator.validate(with(v, v.tests(), v.defects(), List.of(), v.plan())));
        List<DailyReportBody.BlockerRow> blank = List.of(new DailyReportBody.BlockerRow(null, null, null, null, null));
        assertEquals(5, DailyReportValidator.validate(with(v, v.tests(), v.defects(), blank, v.plan())).stream().filter(i -> i.section().equals("Blockers")).count());
        List<DailyReportBody.BlockerRow> badStatus = List.of(new DailyReportBody.BlockerRow("Env down", "Ops", "2026-11-25", "Stuck", "n"));
        assertTrue(DailyReportValidator.formatIssues(with(v, v.tests(), v.defects(), badStatus, v.plan())).stream().anyMatch(i -> i.path().equals("blockers[0].status")));
        List<DailyReportBody.BlockerRow> ok = List.of(new DailyReportBody.BlockerRow("Env down", "Ops", "2026-11-25", "In progress", "n"));
        assertEquals(List.of(), DailyReportValidator.validate(with(v, v.tests(), v.defects(), ok, v.plan())));
    }

    @Test
    void planNeedsAtLeastOneNonBlankItemAtMostTwelveEachUnder500Characters() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        assertTrue(has(DailyReportValidator.validate(with(v, v.tests(), v.defects(), List.of(), List.of("", "  "))), "plan"));
        assertTrue(DailyReportValidator.formatIssues(with(v, v.tests(), v.defects(), List.of(), java.util.Collections.nCopies(13, "x"))).stream().anyMatch(i -> i.path().equals("plan")));
        assertTrue(DailyReportValidator.formatIssues(with(v, v.tests(), v.defects(), List.of(), List.of("x".repeat(501)))).stream().anyMatch(i -> i.path().equals("plan[0]")));
        assertEquals(List.of(), DailyReportValidator.formatIssues(with(v, v.tests(), v.defects(), List.of(), List.of("x".repeat(500)))));
    }

    @Test
    void everyTextFieldHasAServerSideLengthLimit() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        String l4001 = "x".repeat(4001), l201 = "x".repeat(201);
        for (String[] f : new String[][]{{"summaryBlock.summary", "S"}, {"summaryBlock.scope", "C"}, {"summaryBlock.devSummary", "D"}, {"summaryBlock.qaSummary", "Q"}}) {
            DailyReportBody b = new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(), v.status(),
                    f[1].equals("S") ? l4001 : v.summary(), f[1].equals("C") ? l4001 : v.scope(), f[1].equals("D") ? l4001 : v.devSummary(),
                    f[1].equals("Q") ? l4001 : v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), null);
            assertTrue(DailyReportValidator.formatIssues(b).stream().anyMatch(i -> i.path().equals(f[0])), f[0]);
        }
        DailyReportBody names = new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), l201, l201, v.status(), v.summary(), v.scope(),
                v.devSummary(), v.qaSummary(), List.of(row(l201, "1", "1", "1", "0", "0", l201)), new DailyReportBody.Defects("1", "1", "1", "1", l201),
                List.of(new DailyReportBody.BlockerRow(l201, l201, "2026-11-25", "Open", l201)), v.plan(), null);
        List<String> paths = DailyReportValidator.formatIssues(names).stream().map(DailyReportIssue::path).toList();
        for (String p : new String[]{"details.preparedBy", "details.reviewedBy", "tests[0].module", "tests[0].remarks", "defects[0].comments",
                "blockers[0].blocker", "blockers[0].owner", "blockers[0].notes"}) assertTrue(paths.contains(p), p);
        assertEquals(List.of(), DailyReportValidator.formatIssues(new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(),
                "x".repeat(200), v.reviewedBy(), v.status(), "x".repeat(4000), v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), null)));
    }

    @Test
    void aNulCharacterIsRefusedBecausePostgresCannotStoreIt() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        DailyReportBody b = new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(), v.status(),
                "bad\u0000text", v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), null);
        assertTrue(DailyReportValidator.formatIssues(b).stream().anyMatch(i -> i.path().equals("summaryBlock.summary")));
    }

    @Test
    void markupIsJustTextTheServerNeverInterpretsIt() {
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-26");
        DailyReportBody b = new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(), v.status(),
                "<script>alert(1)</script> & <b>bold</b>", v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), null);
        assertEquals(List.of(), DailyReportValidator.validate(b)); // accepted as-is, stored as-is; the page renders it as text
    }
}
