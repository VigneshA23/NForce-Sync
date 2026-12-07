package com.nforceone.sync.statusreport.daily;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What "the same content" compares, and what "Use as new" keeps and clears. */
class DailyReportContentTest {

    private static DailyReportBody base() {
        return DailyFixtures.valid(10L, "2026-11-24");
    }

    @Test
    void theHashIgnoresTheDateAndNothingElse() {
        DailyReportBody a = base();
        assertEquals(DailyReportContent.hash(a), DailyReportContent.hash(a.withDate("2026-11-25")));
        assertNotEquals(DailyReportContent.hash(a), DailyReportContent.hash(new DailyReportBody(10L, a.sprint(), a.sprintStart(), a.sprintEnd(), a.date(),
                a.preparedBy(), a.reviewedBy(), a.status(), a.summary() + "!", a.scope(), a.devSummary(), a.qaSummary(), a.tests(), a.defects(), a.blockers(), a.plan(), null)));
    }

    @Test
    void theCanonicalTextListsExactlyTheTypedFieldsWithoutTheDate() {
        String text = DailyReportContent.canonical(base());
        for (String key : new String[]{"\"sprint\"", "\"sprintStart\"", "\"sprintEnd\"", "\"preparedBy\"", "\"reviewedBy\"", "\"status\"", "\"summary\"",
                "\"scope\"", "\"devSummary\"", "\"qaSummary\"", "\"tests\"", "\"defects\"", "\"plan\""}) assertTrue(text.contains(key), key);
        for (String not : new String[]{"\"date\"", "projectId", "owner", "version", "state", "2026-11-24\"}"}) assertTrue(!text.contains(not), not);
    }

    @Test
    void cosmeticDifferencesDoNotHideACopy() {
        DailyReportBody a = base();
        // other date, "Sprint 3" for "3", extra spaces, "10.0" / "08" for 10 / 8, a blank plan line: all the same content
        DailyReportBody same =new DailyReportBody(10L, "Sprint 3", a.sprintStart(), a.sprintEnd(), "2026-11-25", "  Dev   Emp A ", a.reviewedBy(), a.status(),
                a.summary(), a.scope(), a.devSummary(), a.qaSummary(),
                List.of(new DailyReportBody.TestRow("Login", "10.0", "08", "6", "1", "1", "On track")), a.defects(), List.of(), List.of("", "Continue sprint 3 work "), null);
        assertEquals(DailyReportContent.hash(a), DailyReportContent.hash(same));
        assertEquals(DailyReportContent.hash(a), DailyReportContent.hash(new DailyReportBody(10L, "3", a.sprintStart(), a.sprintEnd(), null, "Dev Emp A", a.reviewedBy(), a.status(),
                a.summary(), a.scope(), a.devSummary(), a.qaSummary(), a.tests(), a.defects(), null, a.plan(), 7L)));
    }

    @Test
    void blankRowsAndBlankValuesDisappear() {
        DailyReportBody a = base();
        DailyReportBody withBlankRows = new DailyReportBody(10L, a.sprint(), a.sprintStart(), a.sprintEnd(), a.date(), a.preparedBy(), a.reviewedBy(), a.status(),
                a.summary(), a.scope(), a.devSummary(), a.qaSummary(),
                List.of(a.tests().get(0), new DailyReportBody.TestRow(" ", null, "", null, null, null, null)), a.defects(),
                List.of(new DailyReportBody.BlockerRow(null, " ", null, null, null)), a.plan(), null);
        assertEquals(DailyReportContent.hash(a), DailyReportContent.hash(withBlankRows));
    }

    @Test
    void useAsNewKeepsTheStableFieldsAndClearsTheTimeSpecificOnes() {
        DailyReportBody src = base();
        DailyReportBody c = DailyReportContent.copyForReuse(src);
        // cleared: Date, Today's status, Summary, Dev Summary, QA Summary
        assertNull(c.date()); assertNull(c.status()); assertNull(c.summary()); assertNull(c.devSummary()); assertNull(c.qaSummary());
        // kept: project, sprint and its dates, Prepared by, Reviewed by, Scope, test rows, defects row, blockers, plan
        assertEquals(src.projectId(), c.projectId()); assertEquals(src.sprint(), c.sprint());
        assertEquals(src.sprintStart(), c.sprintStart()); assertEquals(src.sprintEnd(), c.sprintEnd());
        assertEquals(src.preparedBy(), c.preparedBy()); assertEquals(src.reviewedBy(), c.reviewedBy()); assertEquals(src.scope(), c.scope());
        assertEquals(src.tests(), c.tests()); assertEquals(src.defects(), c.defects()); assertEquals(src.blockers(), c.blockers()); assertEquals(src.plan(), c.plan());
        assertNull(c.expectedVersion());
    }

    @Test
    void cloneKeepsEverythingExceptTheDate() {
        DailyReportBody src = base();
        DailyReportBody c = DailyReportContent.cloneOf(src);
        assertNull(c.date());                                    // the POC picks the new day
        assertNull(c.expectedVersion());
        assertEquals(src.projectId(), c.projectId()); assertEquals(src.sprint(), c.sprint());
        assertEquals(src.sprintStart(), c.sprintStart()); assertEquals(src.sprintEnd(), c.sprintEnd());
        assertEquals(src.preparedBy(), c.preparedBy()); assertEquals(src.reviewedBy(), c.reviewedBy());
        assertEquals(src.status(), c.status()); assertEquals(src.summary(), c.summary());
        assertEquals(src.scope(), c.scope()); assertEquals(src.devSummary(), c.devSummary()); assertEquals(src.qaSummary(), c.qaSummary());
        assertEquals(src.tests(), c.tests()); assertEquals(src.defects(), c.defects()); assertEquals(src.blockers(), c.blockers()); assertEquals(src.plan(), c.plan());
    }

    @Test
    void theTitleCarriesTheDateDayMonthYear() {
        assertEquals("Daily - Sync - 05-01-2027", DailyReportContent.title("Sync", "2027-01-05"));
        assertEquals("Daily - Sync", DailyReportContent.title("Sync", null));
    }

    @Test
    void theTitleReadsLikeTheCheckpoint() {
        assertEquals("Daily - Sync - 25-11-2026", DailyReportContent.title("Sync", "2026-11-25"));
        assertEquals("Daily - Sync", DailyReportContent.title("Sync", null));
    }

    @Test
    void parseTitleIsTheInverseOfTitleForADatedReport() {
        var p = DailyReportContent.parseTitle(DailyReportContent.title("Sync", "2026-11-25")).orElseThrow();
        assertEquals("Sync", p.project());
        assertEquals("25-11-2026", p.date());
        // A project name with its own " - " still splits on the trailing date.
        assertEquals("Acme - Phase 2", DailyReportContent.parseTitle(DailyReportContent.title("Acme - Phase 2", "2026-11-25")).orElseThrow().project());
    }

    @Test
    void parseTitleIsEmptyWhenThereIsNoDateOrItIsNotADailyTitle() {
        assertTrue(DailyReportContent.parseTitle("Daily - Sync").isEmpty());
        assertTrue(DailyReportContent.parseTitle("Weekly - Sync - 17-11-2026").isEmpty());
        assertTrue(DailyReportContent.parseTitle(null).isEmpty());
    }
}
