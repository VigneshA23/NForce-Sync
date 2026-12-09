package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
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
 * The Weekly Report end to end through the REAL service, policy and PocValidity over the in-memory store: who may file (the POC, and an
 * Admin / Super Admin as an audited override), the decided week rules, independence of weeks, the back-limit, orphans, identical
 * content, "late", and that a Daily and a Weekly report never see each other. The default clock is Thursday 26 Nov 2026 (10:30 IST);
 * the week of Monday 23 Nov is the first owed week.
 */
class WeeklyReportServiceTest {

    static final Instant FRI_27_NOV = Instant.parse("2026-11-27T05:00:00Z");
    static final Instant MON_30_NOV = Instant.parse("2026-11-30T05:00:00Z");
    static final Instant TUE_1_DEC = Instant.parse("2026-12-01T05:00:00Z");

    StatusReportWorld w = new StatusReportWorld().withPocA();

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static StatusReportRejection rejection(Executable e) {
        return (StatusReportRejection) assertThrows(StatusReportRejection.class, e);
    }

    private static List<String> ruleCodes(StatusReportRejection r) {
        return r.getRules().stream().map(x -> ((RuleIssue) x).code()).toList();
    }

    /** A weekly body that satisfies the decided validator: the project, the Monday and a summary, nothing else. */
    static DailyReportBody week(Long project, String monday, String summary) {
        return new DailyReportBody(project, null, null, null, monday, null, null, null, summary, null, null, null, null, null, null, null, null);
    }

    private long draft(AppUser who, String monday) {
        return w.weekly.create(who.getEmail(), week(10L, monday, "Summary for the week of " + monday)).id();
    }

    private long filed(AppUser who, String monday) {
        long id = draft(who, monday);
        w.weekly.submit(who.getEmail(), id);
        return id;
    }

    /* ------------------------------------------------------------------------------------------------ withdraw */

    @Test
    void thePocCanWithdrawASubmittedWeeklyReportBackToADraftAndSubmitItAgain() {
        w.at(FRI_27_NOV);
        long id = filed(w.a, "2026-11-23");
        assertTrue(w.weekly.get(w.a.getEmail(), id).canWithdraw());
        w.published.clear();

        w.weekly.withdraw(w.a.getEmail(), id);

        assertEquals("DRAFT", w.store.recs.get(id).state);
        assertTrue(w.store.events.stream().anyMatch(e -> e.contains("WITHDRAW")), w.store.events.toString());
        var n = w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
        assertEquals(1, n.size());
        assertEquals(StatusReportNotice.Kind.WITHDRAWN, n.get(0).kind());
        assertTrue(n.get(0).weekly());
        var dto = w.weekly.get(w.a.getEmail(), id);
        assertTrue(dto.editable());
        assertFalse(dto.canWithdraw());
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void onlyTheOwnerWhoIsStillThePocMayWithdrawAWeeklyReport() {
        w.at(FRI_27_NOV);
        long id = filed(w.a, "2026-11-23");
        for (var who : List.of(w.b, w.pm1, w.lead1, w.pm2, w.admin, w.superAdmin)) {
            String e = who.getEmail();
            assertStatus(403, () -> w.weekly.withdraw(e, id));
        }
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void aDecidedOrDraftWeeklyReportCannotBeWithdrawn() {
        w.at(FRI_27_NOV);
        long id = filed(w.a, "2026-11-23");
        w.store.force(id, "APPROVED");
        assertTrue(rejection(() -> w.weekly.withdraw(w.a.getEmail(), id)).getReason().contains("approved"));
        w.store.force(id, "SENT_BACK");
        assertEquals("BAD_STATE", rejection(() -> w.weekly.withdraw(w.a.getEmail(), id)).getCode());
        w.at(MON_30_NOV);
        long d = draft(w.a, "2026-11-30");
        assertEquals("BAD_STATE", rejection(() -> w.weekly.withdraw(w.a.getEmail(), d)).getCode());
    }

    @Test
    void aDailyReportIdIsNotFoundByTheWeeklyWithdraw() {
        w.at(FRI_27_NOV);
        long daily = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        assertStatus(404, () -> w.weekly.withdraw(w.a.getEmail(), daily));
    }

    /* ------------------------------------------------------------------------------------------- who may file */

    @Test
    void onlyTheFilingPocMayFileEveryoneElseIncludingAdminAndSuperAdminGets403() {
        for (var who : List.of(w.b, w.pm1, w.lead1, w.pm2, w.admin, w.superAdmin)) {
            String e = who.getEmail();
            assertStatus(403, () -> w.weekly.create(e, week(10L, "2026-11-23", "s")));
            assertStatus(403, () -> w.weekly.rulesCheck(e, week(10L, "2026-11-23", "s"), null));
        }
        assertEquals(0, w.store.recs.size());
        assertTrue(w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "s")).id() > 0);          // the POC
    }

    @Test
    void adminAndSuperAdminCannotEditSaveCopyDeleteOrSubmitAPocsReportAndAMissingIdIs404() {
        long own = w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "x")).id();
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("CREATE:10:" + own + ":" + w.a.getId() + ":null")));
        for (var who : List.of(w.admin, w.superAdmin)) {
            String e = who.getEmail();
            assertStatus(403, () -> w.weekly.update(e, own, week(10L, "2026-11-23", "changed").withExpected(0L)));
            assertStatus(403, () -> w.weekly.delete(e, own));
            assertStatus(403, () -> w.weekly.submit(e, own));
            assertStatus(403, () -> w.weekly.copy(e, own));
            assertStatus(404, () -> w.weekly.update(e, 9999L, week(10L, "2026-11-23", "x").withExpected(0L)));
            assertStatus(404, () -> w.weekly.delete(e, 9999L));
            assertStatus(404, () -> w.weekly.submit(e, 9999L));
        }
        assertEquals("DRAFT", w.store.recs.get(own).state);                                         // untouched
    }

    @Test
    void anAdminWhoIsTheAssignedPocFilesAsAnyPocBecausePocIsAProjectRole() {
        w.setPoc(w.p6, w.admin);
        w.allocate(w.p6, w.admin);
        long id = w.weekly.create(w.admin.getEmail(), week(60L, "2026-11-23", "I am this project's POC")).id();
        assertTrue(id > 0);
        assertStatus(403, () -> w.weekly.create(w.superAdmin.getEmail(), week(60L, "2026-11-23", "not the POC")));   // another Admin is not
    }

    /* ------------------------------------------------------------------------------------------ the validator */

    @Test
    void aSubmitNeedsOnlyTheSummaryAndTheDailyFormatRulesStillApply() {
        w.at(FRI_27_NOV);
        long id = draft(w.a, "2026-11-23");
        w.weekly.submit(w.a.getEmail(), id);                                           // nothing but the summary was filled in
        assertEquals("SUBMITTED", w.store.recs.get(id).state);

        w.at(MON_30_NOV);                                                                           // the next week has started (Monday)
        long noSummary = w.weekly.create(w.a.getEmail(), week(10L, "2026-11-30", null)).id();
        StatusReportRejection r = rejection(() -> w.weekly.submit(w.a.getEmail(), noSummary));
        assertEquals(422, r.getStatusCode().value());
        assertEquals(List.of("summaryBlock.summary"), r.getIssues().stream().map(i -> ((DailyReportIssue) i).path()).toList());

        DailyReportBody badNumber = new DailyReportBody(10L, null, null, null, "2026-11-30", null, null, null, "s", null, null, null, null,
                new DailyReportBody.Defects("two", null, null, null, null), null, null, null);
        assertEquals(422, rejection(() -> w.weekly.create(w.a.getEmail(), badNumber)).getStatusCode().value()); // cannot even be saved
        assertEquals(422, rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-24", "s"))).getStatusCode().value()); // not a Monday
    }

    /* ------------------------------------------------------------------------------------------- week rules */

    @Test
    void aDraftIsSavedEarlyInTheWeekButSubmitWaitsForTheLastWorkingDay() {
        long id = draft(w.a, "2026-11-23");                                            // Thursday 26 Nov: allowed as a draft
        StatusReportRejection r = rejection(() -> w.weekly.submit(w.a.getEmail(), id));
        assertEquals(List.of("not_open"), ruleCodes(r));
        assertEquals("DRAFT", w.store.recs.get(id).state);
        w.at(FRI_27_NOV);
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void futureWeeksAndWeeksBeforeTheProjectsFirstFullWeekAreRefused() {
        assertEquals(List.of("future"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-30", "s")))));
        assertEquals(List.of("outside_window"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-16", "s")))));   // P1 starts Monday 23 Nov
        w.at(MON_30_NOV);
        assertTrue(w.weekly.create(w.a.getEmail(), week(10L, "2026-11-30", "s")).id() > 0);
    }

    @Test
    void theGlobalOwedFromDateDoesNotStopAnOlderWeekBeingFiledOnceItsProjectHasStarted() {
        w.weeklyOwedFrom = "2026-12-07";                 // the setting's default: nothing before it is "owed" on the board
        w.at(Instant.parse("2026-12-09T05:00:00Z"));
        assertEquals(List.of(), w.weekly.rulesCheck(w.a.getEmail(), week(10L, "2026-11-23", "s"), null).issues());
        assertTrue(w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "An older week")).id() > 0);
        assertEquals(List.of("outside_window"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-16", "s")))));   // still before the project
    }

    @Test
    void aWeekWithNoOwedWorkingDayNeedsNoReport() {
        w.at(FRI_27_NOV);
        for (String d : List.of("2026-11-23", "2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) w.holidayDates.add(LocalDate.parse(d));
        assertEquals(List.of("not_owed"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "s")))));
        w.holidayDates.clear();
        // holidays plus excused days covering every working day: also not owed (the existing per-day excuses, no new table)
        w.holidayDates.add(LocalDate.parse("2026-11-23"));
        for (String d : List.of("2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27")) w.store.excuse(10L, LocalDate.parse(d));
        assertEquals(List.of("not_owed"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "s")))));
        w.store.unexcuse(10L, LocalDate.parse("2026-11-27"));                         // one working day left: owed again
        assertTrue(w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "s")).id() > 0);
    }

    @Test
    void weeksAreIndependentAnUnfiledWeekNeverBlocksALaterOne() {
        w.weeklyOwedFrom = "2026-11-02";
        w.at(MON_30_NOV);
        // P6 (start 1 Nov) owes weeks from 2 Nov; nothing was filed; the current week still submits
        w.setPoc(w.p6, w.a);
        w.allocate(w.p6, w.a);
        long id = w.weekly.create(w.a.getEmail(), week(60L, "2026-11-23", "this week")).id();
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void thePocMayFileAnyOwedWeekHoweverFarBackWithNoOverride() {
        w.weeklyOwedFrom = "2026-11-02";
        w.at(Instant.parse("2027-01-08T05:00:00Z"));                                   // Friday; this week starts Mon 4 Jan 2027
        w.setPoc(w.p6, w.a);
        w.allocate(w.p6, w.a);
        long ok = w.weekly.create(w.a.getEmail(), week(60L, "2026-12-07", "four weeks back")).id();   // 4 weeks back
        w.weekly.submit(w.a.getEmail(), ok);
        long old = w.weekly.create(w.a.getEmail(), week(60L, "2026-11-30", "five weeks back")).id();  // used to be "too_old"
        w.weekly.submit(w.a.getEmail(), old);
        long oldest = w.weekly.create(w.a.getEmail(), week(60L, "2026-11-02", "the first owed week")).id();
        w.weekly.submit(w.a.getEmail(), oldest);
        assertEquals("SUBMITTED", w.store.recs.get(old).state);
        assertTrue(w.store.events.stream().noneMatch(e -> e.contains("admin_override") || e.contains("admin override")), w.store.events.toString());
        // an Admin cannot do it for the POC
        assertStatus(403, () -> w.weekly.create(w.admin.getEmail(), week(60L, "2026-11-09", "no")));
    }

    @Test
    void aWeekHasOneLiveReportAnOrphanOfAPreviousPocIsSupersededByTheNextFiler() {
        long first = draft(w.a, "2026-11-23");
        assertEquals(List.of("duplicate"), ruleCodes(rejection(() -> w.weekly.create(w.a.getEmail(), week(10L, "2026-11-23", "again")))));
        // the POC changes: b is the new POC; a's draft is now an orphan and does not hold the week
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        long second = w.weekly.create(w.b.getEmail(), week(10L, "2026-11-23", "b files it")).id();
        assertTrue(w.store.recs.get(first).superseded);
        assertFalse(w.store.recs.get(second).superseded);
        assertEquals("DRAFT", w.store.recs.get(first).state);                          // kept, read-only, with its owner
        assertEquals(w.a.getId(), w.store.recs.get(first).ownerId);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("SUPERSEDE:10:" + first)));
    }

    @Test
    void preparedByReviewedByAndTheSprintsAreSetByTheServer_whateverTheClientSent() {
        w.store.sprints.put(10L, List.of(new DailyReportDtos.Sprint(3, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 25)),
                new DailyReportDtos.Sprint(4, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 12, 9))));
        DailyReportBody b = week(10L, "2026-11-23", "s").withPeople("Someone Else", "Nobody");
        long id = w.weekly.create(w.a.getEmail(), b).id();
        DailyReportBody saved = w.store.recs.get(id).body;
        assertEquals(w.a.getFullName(), saved.preparedBy());
        assertEquals("Lead One", saved.reviewedBy());                        // the Team Lead, as for a Daily report
        assertEquals("3, 4", saved.sprint());                                 // the week of 23-27 Nov crosses from sprint 3 into sprint 4
        assertEquals("2026-11-02", saved.sprintStart());
        assertEquals("2026-12-09", saved.sprintEnd());
        assertEquals("3, 4", w.weekly.update(w.a.getEmail(), id, b.withExpected(0L)).issues().isEmpty() ? w.store.recs.get(id).body.sprint() : "x");
    }

    @Test
    void identicalContentIsComparedAmongWeeklyReportsOnlyNeverWithADailyOne() {
        w.at(FRI_27_NOV);
        w.store.sprints.put(10L, List.of(new DailyReportDtos.Sprint(3, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 12, 31))));   // one sprint covers both weeks, so they are stamped alike
        DailyReportBody same = week(10L, "2026-11-23", "exactly the same text");
        long a1 = w.weekly.create(w.a.getEmail(), same).id();
        w.weekly.submit(w.a.getEmail(), a1);
        w.at(Instant.parse("2026-12-04T05:00:00Z"));                                   // Friday of the next week
        long a2 = w.weekly.create(w.a.getEmail(), week(10L, "2026-11-30", "exactly the same text")).id();
        StatusReportRejection r = rejection(() -> w.weekly.submit(w.a.getEmail(), a2));
        assertEquals("DUPLICATE_CONTENT", r.getCode());
        assertEquals(a1, r.getExistingReportId());

        // a DAILY report with the very same content hash does not count against a weekly one
        w.store.recs.get(a1).state = "DRAFT";
        w.store.recs.get(a1).superseded = true;                                        // take the weekly twin out of play
        // the project's first daily day, so no earlier daily report is owed first; it falls inside the weekly report's own week
        long d = w.service.create(w.a.getEmail(), new DailyReportBody(10L, null, null, null, "2026-11-23", null, null, null, "exactly the same text",
                null, null, null, null, null, null, null, null)).id();
        w.store.recs.get(d).state = "SUBMITTED";
        w.weekly.submit(w.a.getEmail(), a2);                                           // not blocked by the daily report
        assertEquals("SUBMITTED", w.store.recs.get(a2).state);
    }

    /* ------------------------------------------------------------------------------------------------ "late" */

    @Test
    void lateIsLabelledOnTheSubmissionSideSubmittedAfterTheFollowingMondayOrStillOpenPastIt() {
        w.at(MON_30_NOV);
        w.store.submittedAtOverride = Instant.parse("2026-11-30T17:00:00Z");           // Mon 30 Nov 22:30 IST: on time
        long onTime = filed(w.a, "2026-11-23");
        assertFalse(w.weekly.get(w.a.getEmail(), onTime).late());

        w.at(TUE_1_DEC);
        long lateDraft = draft(w.a, "2026-11-30");                                     // an unsubmitted week 1 Dec: not yet past ITS Monday
        assertFalse(w.weekly.get(w.a.getEmail(), lateDraft).late());
        w.store.recs.get(onTime).superseded = true;
        w.store.recs.get(lateDraft).superseded = true;

        w.store.recs.get(lateDraft).superseded = false;
        w.at(Instant.parse("2026-12-08T05:00:00Z"));                                   // Tue 8 Dec: the week of 30 Nov is past its Monday (7 Dec)
        assertTrue(w.weekly.get(w.a.getEmail(), lateDraft).late());
        w.store.submittedAtOverride = Instant.parse("2026-12-08T05:00:00Z");
        w.weekly.submit(w.a.getEmail(), lateDraft);
        assertTrue(w.weekly.get(w.a.getEmail(), lateDraft).late());                    // submitted late stays late
    }

    /* ------------------------------------------------------------------------------- the two types never mix */

    @Test
    void aWeeklyIdIsNotFoundByTheDailyServiceAndTheOtherWayRound() {
        w.at(FRI_27_NOV);
        long wk = draft(w.a, "2026-11-23");
        long dy = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        for (Executable e : List.<Executable>of(
                () -> w.service.get(w.a.getEmail(), wk), () -> w.service.submit(w.a.getEmail(), wk), () -> w.service.delete(w.a.getEmail(), wk),
                () -> w.service.copy(w.a.getEmail(), wk), () -> w.service.update(w.a.getEmail(), wk, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L)),
                () -> w.weekly.get(w.a.getEmail(), dy), () -> w.weekly.submit(w.a.getEmail(), dy), () -> w.weekly.delete(w.a.getEmail(), dy),
                () -> w.weekly.copy(w.a.getEmail(), dy), () -> w.weekly.update(w.a.getEmail(), dy, week(10L, "2026-11-23", "x").withExpected(0L)))) {
            assertStatus(404, e);
        }
        assertEquals("DRAFT", w.store.recs.get(wk).state);
        assertEquals("DRAFT", w.store.recs.get(dy).state);
        // lists and counters are per type; a weekly draft on the same date does not hold the daily calendar day
        assertEquals(1, w.service.list(w.a.getEmail(), null, null).size());
        assertEquals(1, w.weekly.list(w.a.getEmail(), null, null).size());
        assertEquals(1, w.weekly.board(w.a.getEmail(), null).counts().get("DRAFT"));
    }

    /* ---------------------------------------------------------------------------- board, copy, edit, delete */

    @Test
    void aWeeklyReportIsDecidedLikeADailyOne_theTeamLeadFirstAndThePmOnlyOnceItHasEscalated_neverAnAdmin() {
        w.at(FRI_27_NOV);
        long id = draft(w.a, "2026-11-23");
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);      // fixed at submit: the project's Team Lead
        for (var who : List.of(w.admin, w.superAdmin, w.pm2, w.pm1)) {        // the approver is lead1; the PM only after escalation
            assertStatus(403, () -> w.review.approve(who.getEmail(), id, (long) w.store.recs.get(id).version));
            assertStatus(403, () -> w.review.sendBack(who.getEmail(), id, (long) w.store.recs.get(id).version, "no"));
        }
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
        // they still read it
        assertEquals(id, w.weekly.get(w.admin.getEmail(), id).id());
        assertEquals(id, w.weekly.get(w.superAdmin.getEmail(), id).id());
        // once it has escalated the project's PM may decide it too
        w.store.markEscalated(id, w.pm1.getId());
        w.review.approve(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version);
        assertEquals("APPROVED", w.store.recs.get(id).state);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("APPROVE:10:" + id + ":" + w.pm1.getId() + ":pm")), w.store.events.toString());
    }

    @Test
    void aWeeklySubmitIsRoutedLikeADailyOne_theTeamLead_orThePmWhenThereIsNoTeamLead_orRefusedWhenThereIsNobody() {
        w.at(FRI_27_NOV);
        long id = draft(w.a, "2026-11-23");
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);

        w.p1.setLead(null);                                                    // no Team Lead: the PM decides
        w.at(Instant.parse("2026-12-04T05:00:00Z"));
        long second = draft(w.a, "2026-11-30");
        w.weekly.submit(w.a.getEmail(), second);
        assertEquals(w.pm1.getId(), w.store.recs.get(second).approverId);

        w.p1.setPm(null);                                                      // nobody at all: refused, and nothing changes
        w.at(Instant.parse("2026-12-11T05:00:00Z"));
        long third = draft(w.a, "2026-12-07");
        StatusReportRejection r = rejection(() -> w.weekly.submit(w.a.getEmail(), third));
        assertEquals(409, r.getStatusCode().value());
        assertEquals("DRAFT", w.store.recs.get(third).state);
    }

    @Test
    void theBoardIsOnlyForAFilingPocAndAdminsGetNone() {
        w.at(FRI_27_NOV);
        var board = w.weekly.board(w.a.getEmail(), null);
        assertEquals(LocalDate.of(2026, 11, 23), board.thisWeekStart());
        var strip = board.projects().get(0);
        assertTrue(strip.canFile());
        assertEquals("due", strip.weeks().get(0).status());
        assertEquals(LocalDate.of(2026, 11, 23), strip.firstOwedWeek());
        assertStatus(403, () -> w.weekly.board(w.admin.getEmail(), null));
        assertStatus(403, () -> w.weekly.board(w.admin.getEmail(), 10L));
        assertStatus(403, () -> w.weekly.board(w.superAdmin.getEmail(), 10L));
        assertStatus(403, () -> w.weekly.board(w.b.getEmail(), 10L));
    }

    @Test
    void copyEditAndDeleteFollowTheDailyStateMachine() {
        w.at(FRI_27_NOV);
        long id = w.weekly.create(w.a.getEmail(), new DailyReportBody(10L, null, null, null, "2026-11-23", "Prep", null, "Green", "Summary", "Scope", null, null,
                null, null, null, List.of("Next week plan"), null)).id();
        var saved = w.weekly.update(w.a.getEmail(), id, week(10L, "2026-11-23", "Edited summary").withExpected(0L));
        assertEquals(1, saved.version());
        assertEquals(409, rejection(() -> w.weekly.update(w.a.getEmail(), id, week(10L, "2026-11-23", "stale").withExpected(0L))).getStatusCode().value());
        long copy = w.weekly.copy(w.a.getEmail(), id).id();
        assertEquals(null, w.store.recs.get(copy).body.date());                        // the week and the summary are cleared
        assertEquals(null, w.store.recs.get(copy).body.summary());
        w.weekly.delete(w.a.getEmail(), copy);
        assertFalse(w.store.recs.containsKey(copy));
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals(409, rejection(() -> w.weekly.delete(w.a.getEmail(), id)).getStatusCode().value()); // locked once submitted
    }

    /* ------------------------------------------------------------------------------- review and the notices */

    @Test
    void aSubmittedWeeklyReportIsReviewedLikeADailyOneAndTheNoticeSaysWeekly() {
        w.at(FRI_27_NOV);
        w.published.clear();
        long id = filed(w.a, "2026-11-23");
        List<StatusReportNotice> notices = w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).weekly());
        assertEquals("Weekly - P1 - 23-11-2026 to 27-11-2026", notices.get(0).title());

        // the weekly queue holds it with its Monday; the daily queue does not
        var weeklyQueue = w.review.queue(w.lead1.getEmail(), "weekly", null, null, null);
        assertEquals(1, weeklyQueue.size());
        assertEquals("WEEKLY", weeklyQueue.get(0).reportType());
        assertEquals(LocalDate.of(2026, 11, 23), weeklyQueue.get(0).periodStart());
        assertEquals(LocalDate.of(2026, 11, 27), weeklyQueue.get(0).periodDate());
        assertTrue(weeklyQueue.get(0).canDecide());
        assertEquals(0, w.review.queue(w.lead1.getEmail(), null, null, null).size());
        assertEquals(422, rejection(() -> w.review.queue(w.lead1.getEmail(), "monthly", null, null, null)).getStatusCode().value());

        // send back (with a comment), the POC edits and resubmits, the PM approves; the notices keep saying weekly
        w.published.clear();
        w.review.sendBack(w.lead1.getEmail(), id, 1L, "Add the risks");
        assertTrue(w.published.stream().map(StatusReportNotice.class::cast).allMatch(StatusReportNotice::weekly));
        w.weekly.update(w.a.getEmail(), id, week(10L, "2026-11-23", "Now with the risks").withExpected(2L));
        w.weekly.submit(w.a.getEmail(), id);
        w.review.approve(w.lead1.getEmail(), id, 4L);
        assertEquals("APPROVED", w.store.recs.get(id).state);
        assertEquals("WEEKLY", w.store.recs.get(id).type);
    }
}
