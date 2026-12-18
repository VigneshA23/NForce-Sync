package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReviewRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Approve, send back, scoping and the queue, through the real services over the in-memory store. */
class StatusReportReviewServiceTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static StatusReportRejection rejection(Executable e) {
        return (StatusReportRejection) assertThrows(StatusReportRejection.class, e);
    }

    /** A files and submits a report for the day (23 Nov first, then in order). */
    private long submitted(String date) {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, date)).id();
        w.service.submit(w.a.getEmail(), id);
        return id;
    }

    private int version(long id) { return w.store.recs.get(id).version; }

    private String state(long id) { return w.store.recs.get(id).state; }

    private List<StatusReportNotice> notices() {
        return w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
    }

    /* ------------------------------------------------------------------------------------------------ happy path */

    @Test
    void theTeamLeadApprovesAndSendsBackAndEachWritesAnEventWithItsCapacityAndANotice() {
        long first = submitted("2026-11-23");
        long second = submitted("2026-11-24");
        w.published.clear();

        w.review.approve(w.lead1.getEmail(), first, (long) version(first));
        assertEquals("APPROVED", state(first));
        assertEquals(w.lead1.getId(), w.store.recs.get(first).decidedBy);
        assertEquals(1 + 1, version(first));
        assertTrue(w.store.events.contains("APPROVE:10:" + first + ":" + w.lead1.getId() + ":tl:Daily - P1 - 23-11-2026"), w.store.events.toString());

        w.review.sendBack(w.lead1.getEmail(), second, (long) version(second), "  Add the failed test ids.  ");
        assertEquals("SENT_BACK", state(second));
        assertEquals("Add the failed test ids.", w.store.recs.get(second).reviewComment);
        assertTrue(w.store.events.contains("SEND_BACK:10:" + second + ":" + w.lead1.getId() + ":tl:Add the failed test ids."));

        List<StatusReportNotice> n = notices();
        assertEquals(2, n.size());
        assertEquals(StatusReportNotice.Kind.APPROVED, n.get(0).kind());
        assertEquals(w.a.getId(), n.get(0).ownerId());
        assertEquals(w.lead1.getId(), n.get(0).actorId());
        assertEquals(StatusReportNotice.Kind.SENT_BACK, n.get(1).kind());
        assertEquals("Add the failed test ids.", n.get(1).comment());
    }

    @Test
    void aSubmitPublishesItsNoticeOnlyWhenItSucceeds() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23")).id();
        w.published.clear();
        assertThrows(StatusReportRejection.class, () -> w.service.submit(w.a.getEmail(), id)); // incomplete
        assertEquals(List.of(), notices());
        // completing the same report makes the submit succeed, and only then is its notice published
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L));
        w.service.submit(w.a.getEmail(), id);
        assertEquals(1, notices().size());
        assertEquals(StatusReportNotice.Kind.SUBMITTED, notices().get(0).kind());
        assertEquals(w.a.getId(), notices().get(0).ownerId());
    }

    /* -------------------------------------------------------------------------------------------- who may decide */

    @Test
    void nobodyDecidesTheirOwnReportWhateverTheirRole() {
        int day = 23;
        for (AppUser owner : new AppUser[]{w.admin, w.superAdmin, w.pm1}) {
            DailyReportBody b = DailyFixtures.valid(10L, "2026-11-" + day++); // one live report per day, so one day each
            long id = w.store.insert(10, owner.getId(), "Daily - P1 - own", b, "h" + owner.getId());
            w.store.force(id, "SUBMITTED");
            assertStatus(403, () -> w.review.approve(owner.getEmail(), id, 0L));
            assertStatus(403, () -> w.review.sendBack(owner.getEmail(), id, 0L, "no"));
            assertEquals("SUBMITTED", state(id));
        }
    }


    /* ------------------------------------------------------------------------------ SYNC-773: Team Lead replaced */

    /** lead1 is the approver; then the User Admin makes lead2 the Team Lead of every project lead1 had. */
    private void replaceLead1WithLead2() {
        for (var p : new com.nforceone.sync.project.Project[]{w.p1, w.p3, w.p4, w.p6}) p.setLead(w.lead2);
    }

    @Test
    void aReportPendingOnTheReplacedTeamLeadStaysInTheirQueueAndTheyCanApproveIt() {
        long id = submitted("2026-11-23");
        replaceLead1WithLead2();

        List<ReviewRow> queue = w.review.queue(w.lead1.getEmail(), null, null, null);   // was a 403: lead1 leads nothing now
        assertEquals(List.of(id), queue.stream().map(ReviewRow::id).toList());
        assertTrue(queue.get(0).canDecide());

        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
        assertEquals(w.lead1.getId(), w.store.recs.get(id).decidedBy);
        assertTrue(w.store.events.contains("APPROVE:10:" + id + ":" + w.lead1.getId() + ":tl:Daily - P1 - 23-11-2026"), w.store.events.toString());   // still the Team Lead's decision
    }

    @Test
    void aReplacedTeamLeadCanAlsoSendItBack() {
        long id = submitted("2026-11-23");
        replaceLead1WithLead2();
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Add the failed test ids.");
        assertEquals("SENT_BACK", state(id));
    }

    @Test
    void theReplacedTeamLeadCanOpenTheReportItsHistoryAndVersions() {
        long id = submitted("2026-11-23");
        replaceLead1WithLead2();
        assertEquals(id, w.service.get(w.lead1.getEmail(), id).id());
        w.review.history(w.lead1.getEmail(), id);
        w.review.versions(w.lead1.getEmail(), id);
    }

    @Test
    void bothTeamLeadsCanDecideAReportRoutedToTheReplacedOne_thePmWaitsUntilItEscalates() {
        long id = submitted("2026-11-23");
        replaceLead1WithLead2();
        // the PM sees it but may not decide it before it escalates
        ReviewRow pmRow = w.review.queue(w.pm1.getEmail(), null, null, null).get(0);
        assertEquals(id, pmRow.id());
        assertFalse(pmRow.canDecide());
        assertStatus(403, () -> w.review.approve(w.pm1.getEmail(), id, (long) version(id)));
        // SYNC-773: the NEW Team Lead sees it with the actions, as does the replaced one
        for (AppUser viewer : new AppUser[]{w.lead2, w.lead1}) {
            ReviewRow row = w.review.queue(viewer.getEmail(), null, null, null).get(0);
            assertEquals(id, row.id());
            assertTrue(row.canDecide(), viewer.getFullName());
        }
        w.store.recs.get(id).escalatedAt = java.time.Instant.parse("2026-11-25T05:00:00Z");   // 48 hours without a decision: the PM may now
        assertTrue(w.review.queue(w.pm1.getEmail(), null, null, null).get(0).canDecide());
        assertTrue(w.review.queue(w.lead2.getEmail(), null, null, null).get(0).canDecide());
        // the first decision wins: the new Team Lead approves, the replaced one then gets the stale-state answer
        long v = version(id);
        w.review.approve(w.lead2.getEmail(), id, v);
        assertEquals("APPROVED", state(id));
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.lead1.getEmail(), id, v + 1)).getCode());
    }

    @Test
    void theReplacedTeamLeadKeepsOnlyWhatWasRoutedToThemNotTheRestOfTheProject_SYNC886() {
        long mine = submitted("2026-11-23");
        long decided = submitted("2026-11-24");
        w.review.approve(w.lead1.getEmail(), decided, (long) version(decided));          // decided before the change: still theirs to see
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-25");
        long routedToLead2 = w.store.insert(10, w.a.getId(), "Daily - P1 - 25-11-2026", b, "h-lead2");
        w.store.force(routedToLead2, "SUBMITTED");
        w.store.recs.get(routedToLead2).approverId = w.lead2.getId();                       // submitted or resubmitted after the change: routed to the new Team Lead
        replaceLead1WithLead2();

        List<ReviewRow> queue = w.review.queue(w.lead1.getEmail(), null, null, null);
        assertEquals(java.util.Set.of(mine, decided), queue.stream().map(ReviewRow::id).collect(java.util.stream.Collectors.toSet()));   // only what was routed to them: the new report is not listed
        assertTrue(queue.stream().filter(r -> r.id() == mine).findFirst().orElseThrow().canDecide());                    // theirs to decide
        assertFalse(queue.stream().filter(r -> r.id() == decided).findFirst().orElseThrow().canDecide());                // decided: read-only
        assertStatus(403, () -> w.review.history(w.lead1.getEmail(), routedToLead2));                                     // not readable either
        assertStatus(403, () -> w.review.approve(w.lead1.getEmail(), routedToLead2, 0L));                                 // nor decidable
        assertTrue(w.review.queue(w.lead2.getEmail(), null, null, null).stream().anyMatch(r -> r.id() == routedToLead2));   // the new Team Lead has it
    }

    @Test
    void onceTheReplacedTeamLeadHasDecidedItTheReportStaysInTheirListWithoutActions() {
        long id = submitted("2026-11-23");
        replaceLead1WithLead2();
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        ReviewRow row = w.review.queue(w.lead1.getEmail(), null, null, null).get(0);
        assertEquals(id, row.id());
        assertEquals("APPROVED", row.state());
        assertFalse(row.canDecide());
    }

    @Test
    void aReplacedTeamLeadWhoHadNothingWaitingStaysRefused() {
        replaceLead1WithLead2();
        assertStatus(403, () -> w.review.queue(w.lead1.getEmail(), null, null, null));
    }

    @Test
    void theReportCarriesWhoDecidedItOnceItIsDecided_andNobodyBefore() {
        long id = submitted("2026-11-23");
        assertEquals(null, w.service.get(w.a.getEmail(), id).decidedByName());      // still waiting: nobody has decided
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Add the failed test ids.");
        var sentBack = w.service.get(w.a.getEmail(), id);
        assertEquals(w.lead1.getFullName(), sentBack.decidedByName());
        assertEquals("Add the failed test ids.", sentBack.reviewComment());
    }

    @Test
    void theTeamLeadDecidesAndAdminsAndSuperAdminsOnlyView() {
        long id = submitted("2026-11-23");
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId); // fixed at submit
        // not the PM before escalation, not another project's people, not an Admin or Super Admin, not the owner
        for (AppUser no : new AppUser[]{w.b, w.pm1, w.pm2, w.lead2, w.a, w.admin, w.superAdmin}) {
            assertStatus(403, () -> w.review.approve(no.getEmail(), id, (long) version(id)));
            assertStatus(403, () -> w.review.sendBack(no.getEmail(), id, (long) version(id), "x"));
        }
        // admins still see it
        assertEquals("Daily - P1 - 23-11-2026", w.service.get(w.admin.getEmail(), id).title());
        assertEquals("Daily - P1 - 23-11-2026", w.service.get(w.superAdmin.getEmail(), id).title());
        // an inactive Team Lead cannot decide
        w.lead1.setStatus(AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.review.approve(w.lead1.getEmail(), id, (long) version(id)));
        w.lead1.setStatus(AppUser.Status.ACTIVE);
        assertEquals("SUBMITTED", state(id));
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
    }

    @Test
    void theProjectsPmMayDecideOnceTheReportHasEscalated_andAnAdminStillNever() {
        long id = submitted("2026-11-23");
        assertStatus(403, () -> w.review.approve(w.pm1.getEmail(), id, (long) version(id)));
        w.store.escalate(id);
        assertStatus(403, () -> w.review.approve(w.pm2.getEmail(), id, (long) version(id)));   // another project's PM
        assertStatus(403, () -> w.review.approve(w.admin.getEmail(), id, (long) version(id)));
        w.review.sendBack(w.pm1.getEmail(), id, (long) version(id), "Needs the test ids");
        assertEquals("SENT_BACK", state(id));
        assertEquals(w.pm1.getId(), w.store.recs.get(id).decidedBy);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("SEND_BACK:10:" + id + ":" + w.pm1.getId() + ":pm:")));
        // the Team Lead is also still allowed after escalation, and the first decision wins (the second is a 409)
        w.store.excuse(10, java.time.LocalDate.of(2026, 11, 23)); // 23 Nov was sent back, so excuse it to let the 24th be filed
        long second = submitted("2026-11-24");
        w.store.escalate(second);
        long v = version(second);
        w.review.approve(w.pm1.getEmail(), second, v);
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.lead1.getEmail(), second, v + 1)).getCode());
    }

    @Test
    void theApproverIsFixedAtSubmitSoALaterTeamLeadChangeDoesNotTakeAPendingReportFromThem() {
        long id = submitted("2026-11-23");
        w.p1.setLead(w.b);                                             // the project gets a new Team Lead after the submit
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);   // still routed to the original approver
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));   // who still decides it (the new Team Lead may too: SYNC-773)
        assertEquals("APPROVED", state(id));
    }

    @Test
    void aPocWhoIsAlsoTheTeamLeadRoutesTheReportToThePm() {
        w.setPoc(w.p1, w.lead1);
        w.allocate(w.p1, w.lead1);
        long id = w.service.create(w.lead1.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.lead1.getEmail(), id);
        assertEquals(w.pm1.getId(), w.store.recs.get(id).approverId);
        assertStatus(403, () -> w.review.approve(w.lead1.getEmail(), id, (long) version(id)));   // nobody approves their own report
        w.review.approve(w.pm1.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
    }

    @Test
    void aResubmitAfterThePmSentItBackGoesToTheTeamLeadFirstAndClearsTheEscalation() {
        long id = submitted("2026-11-23");
        w.store.escalate(id);
        w.review.sendBack(w.pm1.getEmail(), id, (long) version(id), "Fix it");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected((long) version(id)));
        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);
        assertEquals(null, w.store.recs.get(id).escalatedAt);                                  // a fresh clock: not escalated any more
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);                        // back to the Team Lead first
        assertStatus(403, () -> w.review.approve(w.pm1.getEmail(), id, (long) version(id)));   // the PM waits for escalation again
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
    }

    @Test
    void aResubmitAfterTheTeamLeadSentItBackStillGoesToTheTeamLead() {
        long id = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Fix it");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected((long) version(id)));
        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);
        assertStatus(403, () -> w.review.approve(w.pm1.getEmail(), id, (long) version(id)));  // the PM waits for escalation again
    }

    @Test
    void aNonReviewerLearnsNothingFromTheStateGuards() {
        long draft = w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23")).id();
        // a draft is not decidable; but to someone who may not decide it the answer is 403 either way
        assertStatus(403, () -> w.review.approve(w.b.getEmail(), draft, 0L));
        assertStatus(404, () -> w.review.approve(w.lead1.getEmail(), draft, 0L));      // a draft does not exist to a reviewer
        assertStatus(404, () -> w.review.approve(w.pm1.getEmail(), draft, 0L));
        assertStatus(404, () -> w.review.approve(w.lead1.getEmail(), 424242, 0L));
    }

    /* ------------------------------------------------------------------------------------------------ the guards */

    @Test
    void onlyASubmittedLiveReportCanBeDecided() {
        long id = submitted("2026-11-23");
        long v = version(id);
        w.review.approve(w.lead1.getEmail(), id, v);
        long draft = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id(); // 23 Nov is approved, so the 24th may start
        w.published.clear();
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.lead1.getEmail(), id, v + 1)).getCode());     // already approved
        assertEquals("BAD_STATE", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v + 1, "Comment")).getCode());
        w.store.force(id, "SENT_BACK");
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.lead1.getEmail(), id, v + 1)).getCode());     // sent back: the owner fixes it first
        w.store.force(id, "SUBMITTED");
        w.store.recs.get(id).superseded = true;                                                                  // never a superseded report
        assertEquals("SUPERSEDED", rejection(() -> w.review.approve(w.lead1.getEmail(), id, v + 1)).getCode());
        assertStatus(404, () -> w.review.approve(w.lead1.getEmail(), draft, 0L));                                  // a draft is not pending: it does not exist to a reviewer
        assertEquals(List.of(), notices());
    }

    @Test
    void theVersionIsRequiredAndAStaleOneIs409() {
        long id = submitted("2026-11-23");
        assertEquals(422, rejection(() -> w.review.approve(w.lead1.getEmail(), id, null)).getStatusCode().value());
        assertEquals("VERSION_REQUIRED", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, null, "c")).getCode());
        StatusReportRejection stale = rejection(() -> w.review.approve(w.lead1.getEmail(), id, version(id) + 5L));
        assertEquals(409, stale.getStatusCode().value());
        assertEquals("STALE_VERSION", stale.getCode());
        assertEquals("SUBMITTED", state(id));
    }

    @Test
    void aSendBackNeedsARealCommentOfReasonableLength() {
        long id = submitted("2026-11-23");
        long v = version(id);
        for (String bad : new String[]{null, "", "   "}) assertEquals("COMMENT_REQUIRED", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, bad)).getCode());
        assertEquals("COMMENT_TOO_LONG", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, "x".repeat(1001))).getCode());
        assertEquals("COMMENT_INVALID", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, "bad\u0000word")).getCode()); // (a NUL at either end is trimmed away, never stored)
        assertEquals("SUBMITTED", state(id));
        w.review.sendBack(w.lead1.getEmail(), id, v, "x".repeat(1000)); // exactly the limit is fine
        assertEquals("SENT_BACK", state(id));
    }

    /** SYNC-708: a rejection comment must have at least 5 characters once trimmed; 5 exactly is fine. */
    @Test
    void aRejectionCommentOfFewerThanFiveCharactersIsRefusedAndNothingChanges() {
        long id = submitted("2026-11-23");
        long v = version(id);
        for (String tooShort : new String[]{"a", "four", "  four  ", "ab\n\t "}) {
            StatusReportRejection r = rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, tooShort));
            assertEquals(422, r.getStatusCode().value());
            assertEquals("COMMENT_TOO_SHORT", r.getCode());
            assertEquals("The comment must be at least 5 characters.", r.getReason());
        }
        assertEquals("SUBMITTED", state(id));
        assertEquals(v, version(id));
        assertEquals(0, notices().stream().filter(n -> n.kind() == StatusReportNotice.Kind.SENT_BACK).count());
        w.review.sendBack(w.lead1.getEmail(), id, v, "  fives  ");
        assertEquals("SENT_BACK", state(id));
    }

    /** SYNC-705: the queue can be limited to a range of report days, both ends included, and a backwards range is a 422. */
    @Test
    void theQueueCanBeLimitedToADateRange() {
        long a = submitted("2026-11-23");
        long b = submitted("2026-11-24");
        long c = submitted("2026-11-25");
        java.time.LocalDate d24 = java.time.LocalDate.of(2026, 11, 24), d25 = java.time.LocalDate.of(2026, 11, 25);
        var ids = w.review.queue(w.lead1.getEmail(), "daily", null, null, null, d24, d25).stream().map(r -> r.id()).toList();
        assertTrue(ids.contains(b) && ids.contains(c) && !ids.contains(a), ids.toString());
        assertEquals("BAD_DATE_RANGE", rejection(() -> w.review.queue(w.lead1.getEmail(), "daily", null, null, null, d25, d24)).getCode());
    }

    /** SYNC-706: the history lists the submit and the decision, with a rejection's full comment; a stranger gets 403. */
    @Test
    void historyListsTheSubmitAndTheDecisionAndIsClosedToStrangers() {
        long id = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Add the failed test ids.");
        var h =w.review.history(w.lead1.getEmail(), id);
        assertEquals(List.of("SUBMIT", "SEND_BACK"), h.stream().map(e -> e.action()).toList());
        assertEquals("Add the failed test ids.", h.get(1).detail());
        assertStatus(403, () -> w.review.history(w.lead2.getEmail(), id));
    }

    /** Direct pins (P5 follow-up): the exact status, code and wording the page shows, for a missing and an over-long comment. */
    @Test
    void aMissingOrOverLongSendBackCommentIsExactly422WithItsCodeAndMessage_andNothingChanges() {
        long id = submitted("2026-11-23");
        long v = version(id);
        for (String missing : new String[]{null, "", "   ", "\n\t "}) {
            StatusReportRejection r = rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, missing));
            assertEquals(422, r.getStatusCode().value());
            assertEquals("COMMENT_REQUIRED", r.getCode());
            assertEquals("Say what needs to change: a comment is required to reject a report.", r.getReason());
        }
        for (String tooLong : new String[]{"x".repeat(1001), "  " + "x".repeat(1001) + "  ", "x".repeat(5000)}) {
            StatusReportRejection r = rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, tooLong));
            assertEquals(422, r.getStatusCode().value());
            assertEquals("COMMENT_TOO_LONG", r.getCode());
            assertEquals("The comment is too long (max 1000 characters).", r.getReason());
        }
        // an Admin gets the same answers, and the report is untouched by every refusal
        assertEquals("COMMENT_REQUIRED", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, v, " ")).getCode());
        assertEquals("SUBMITTED", state(id));
        assertEquals(v, version(id));
        assertEquals(0, notices().stream().filter(n -> n.kind() == StatusReportNotice.Kind.SENT_BACK).count());
        // padding around exactly 1000 characters is trimmed, so it is accepted
        w.review.sendBack(w.lead1.getEmail(), id, v, "  " + "x".repeat(1000) + "  ");
        assertEquals("SENT_BACK", state(id));
    }

    @Test
    void anApprovalNeedsNoCommentAndStoresNone() {
        long id = submitted("2026-11-23");
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals(null, w.store.recs.get(id).reviewComment);
        assertEquals("APPROVED", state(id));
    }

    @Test
    void aSentBackReportGoesBackToItsOwnerWhoCanFixAndResubmitIt() {
        long id = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Fix the plan");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected((long) version(id)));
        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", state(id));
        assertEquals(null, w.store.recs.get(id).reviewComment); // cleared on resubmission
    }

    @Test
    void aPendingReportCanStillBeDecidedAfterARealPocChange() {
        long id = submitted("2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        w.deallocate(w.p1, w.a); // the old POC is gone from the project altogether
        w.published.clear();
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Still needs work");
        assertEquals("SENT_BACK", state(id));
        assertEquals(w.a.getId(), w.store.recs.get(id).ownerId); // still the original owner
        assertEquals(w.a.getId(), notices().get(0).ownerId());   // and it is the original owner who is told
    }

    /* ---------------------------------------------------------------------------------------------- the queue */

    private void seedTwoProjects() {
        w.setPoc(w.p2, w.b);
        w.allocate(w.p2, w.b);
        submitted("2026-11-23"); // P1, by A
        long other = w.service.create(w.b.getEmail(), DailyFixtures.valid(20L, "2026-11-23")).id();
        w.service.submit(w.b.getEmail(), other); // P2, by B
        w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")); // a draft on P1: never in the queue
    }

    @Test
    void theQueueIsScopedPerRoleAndNeverShowsDraftsOrSupersededReports() {
        seedTwoProjects();
        assertEquals(2, w.review.queue(w.admin.getEmail(), null, null, null).size());
        assertEquals(2, w.review.queue(w.superAdmin.getEmail(), null, null, null).size());
        assertEquals(List.of(10L), w.review.queue(w.pm1.getEmail(), null, null, null).stream().map(ReviewRow::projectId).toList());
        assertEquals(List.of(20L), w.review.queue(w.pm2.getEmail(), null, null, null).stream().map(ReviewRow::projectId).toList());
        assertEquals(List.of(10L), w.review.queue(w.lead1.getEmail(), null, null, null).stream().map(ReviewRow::projectId).toList());
        // a drafted-then-superseded or draft row never appears
        assertTrue(w.review.queue(w.admin.getEmail(), null, null, null).stream().noneMatch(r -> r.state().equals("DRAFT")));
        w.store.recs.values().stream().filter(r -> r.projectId == 10 && r.state.equals("SUBMITTED")).forEach(r -> r.superseded = true);
        assertEquals(List.of(20L), w.review.queue(w.admin.getEmail(), null, null, null).stream().map(ReviewRow::projectId).toList());
    }

    @Test
    void canDecideIsTrueForTheTeamLead_falseForThePmUntilEscalation_andAlwaysFalseForAdminsAndOwnReports() {
        seedTwoProjects();
        assertTrue(w.review.queue(w.lead1.getEmail(), null, null, null).get(0).canDecide());
        assertFalse(w.review.queue(w.pm1.getEmail(), null, null, null).get(0).canDecide());       // the PM only sees it, for now
        assertTrue(w.review.queue(w.admin.getEmail(), null, null, null).stream().noneMatch(ReviewRow::canDecide));
        assertTrue(w.review.queue(w.superAdmin.getEmail(), null, null, null).stream().noneMatch(ReviewRow::canDecide));
        long p1Id = w.store.recs.values().stream().filter(r -> r.projectId == 10 && r.state.equals("SUBMITTED")).findFirst().orElseThrow().id;
        w.store.escalate(p1Id);
        assertTrue(w.review.queue(w.pm1.getEmail(), null, null, null).get(0).canDecide());        // after escalation the PM may decide
        assertTrue(w.review.queue(w.lead1.getEmail(), null, null, null).get(0).canDecide());      // and so may the Team Lead
        assertTrue(w.review.queue(w.admin.getEmail(), null, null, null).stream().noneMatch(ReviewRow::canDecide));
        // a Team Lead who owns a report sees it but cannot decide it
        long mine = w.store.insert(10, w.lead1.getId(), "Daily - P1 - lead's", DailyFixtures.valid(10L, "2026-11-25"), "hx");
        w.store.force(mine, "SUBMITTED");
        ReviewRow own = w.review.queue(w.lead1.getEmail(), null, 10L, null).stream().filter(r -> r.id() == mine).findFirst().orElseThrow();
        assertFalse(own.canDecide());
    }

    @Test
    void thePeopleWithoutAReviewScopeGet403AndAFilterOutsideTheScopeIs403() {
        seedTwoProjects();
        for (AppUser no : new AppUser[]{w.a, w.b}) assertStatus(403, () -> w.review.queue(no.getEmail(), null, null, null)); // an employee, even the POC
        assertStatus(403, () -> w.review.queue(w.pm1.getEmail(), null, 20L, null));
        assertStatus(403, () -> w.review.queue(w.lead1.getEmail(), null, 20L, null));
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.review.queue(w.pm1.getEmail(), null, null, null));
        w.pm1.setStatus(AppUser.Status.ACTIVE);
        w.admin.setDeletedAt(OffsetDateTime.now());
        assertStatus(403, () -> w.review.queue(w.admin.getEmail(), null, null, null)); // users.findByEmailAndDeletedAtIsNull is mocked: the active check catches it
    }

    /** P5 item 2: the queue's answer for each kind of person (the menu flag for the same people is in AuthControllerPocCapabilitiesTest). */
    @Test
    void theQueueIs403ForAFormerPocAnEmployeeWithNoProjectRoleAndALeadOfAnotherProject_andOpenForPmAdminSuperAdminAndALead() {
        seedTwoProjects();
        // a former POC: A filed and submitted a report, then stopped being the POC (and was deallocated): an employee with no review scope
        w.setPoc(w.p1, null);
        w.deallocate(w.p1, w.a);
        assertStatus(403, () -> w.review.queue(w.a.getEmail(), null, null, null));
        assertStatus(403, () -> w.review.queue(w.a.getEmail(), "SUBMITTED", 10L, null));
        // an employee with no role in any project: B only files for P2, so once that is gone B has nothing either
        w.setPoc(w.p2, null);
        assertStatus(403, () -> w.review.queue(w.b.getEmail(), null, null, null));
        // a lead of ANOTHER project (P2's lead) may not ask for P1's queue, but reads their own
        assertStatus(403, () -> w.review.queue(w.lead2.getEmail(), null, 10L, null));
        assertEquals(List.of(20L), w.review.queue(w.lead2.getEmail(), null, null, null).stream().map(ReviewRow::projectId).toList());
        // and the people who do review get an answer (never 403)
        assertFalse(w.review.queue(w.pm1.getEmail(), null, null, null).isEmpty());
        assertFalse(w.review.queue(w.admin.getEmail(), null, null, null).isEmpty());
        assertFalse(w.review.queue(w.superAdmin.getEmail(), null, null, null).isEmpty());
        assertFalse(w.review.queue(w.lead1.getEmail(), null, null, null).isEmpty());
        assertTrue(w.review.queue(w.lead1.getEmail(), null, null, null).get(0).canDecide());    // the Team Lead is the approver
    }

    @Test
    void theStateFilterAndSearchWork() {
        seedTwoProjects();
        long id = w.store.recs.values().stream().filter(r -> r.projectId == 10 && r.state.equals("SUBMITTED")).findFirst().orElseThrow().id;
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals(1, w.review.queue(w.admin.getEmail(), "APPROVED", null, null).size());
        assertEquals(1, w.review.queue(w.admin.getEmail(), "SUBMITTED", null, null).size());
        assertEquals(0, w.review.queue(w.admin.getEmail(), "SENT_BACK", null, null).size());
        assertEquals("BAD_STATE_FILTER", rejection(() -> w.review.queue(w.admin.getEmail(), "DRAFT", null, null)).getCode());
        assertEquals(1, w.review.queue(w.admin.getEmail(), null, null, "emp b").size()); // by owner name
        assertEquals(1, w.review.queue(w.admin.getEmail(), null, 20L, null).size());
    }

    @Test
    void anEscalatedPendingRowNamesTheTeamLead_andNoOtherRowDoes() {
        seedTwoProjects();
        long p1Id = w.store.recs.values().stream().filter(r -> r.projectId == 10 && r.state.equals("SUBMITTED")).findFirst().orElseThrow().id;
        assertTrue(w.review.queue(w.pm1.getEmail(), null, null, null).stream().allMatch(r -> r.approverName() == null));   // nothing escalated yet
        w.store.escalate(p1Id);
        ReviewRow escalated = w.review.queue(w.pm1.getEmail(), null, null, null).stream().filter(r -> r.id() == p1Id).findFirst().orElseThrow();
        assertTrue(escalated.escalated());
        assertEquals(w.lead1.getFullName(), escalated.approverName());
        w.review.approve(w.pm1.getEmail(), p1Id, (long) version(p1Id));   // once decided the name is no longer needed
        assertEquals(null, w.review.queue(w.pm1.getEmail(), null, null, null).stream().filter(r -> r.id() == p1Id).findFirst().orElseThrow().approverName());
    }

    /* -------------------------------------------------------------------------------- earlier versions (SYNC-715) */

    private static DailyReportBody withSummary(DailyReportBody b, String summary) {
        return new DailyReportBody(b.projectId(), b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(), b.status(),
                summary, b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), b.expectedVersion());
    }

    /** The POC corrects the report (a new summary) and sends it again. */
    private void correctAndResubmit(long id, String summary) {
        w.service.update(w.a.getEmail(), id, withSummary(DailyFixtures.valid(10L, "2026-11-23"), summary).withExpected((long) version(id)));
        w.service.submit(w.a.getEmail(), id);
    }

    private int countOnCard(String email, long id) {
        return w.review.queue(email, null, null, null).stream().filter(r -> r.id() == id).findFirst().orElseThrow().versionCount();
    }

    @Test
    void eachRejectionKeepsThatVersionWithItsCommentAndContent_andNothingIsOverwritten() {
        long id = submitted("2026-11-23");
        String original = DailyFixtures.valid(10L, "2026-11-23").summary();
        assertEquals(1, countOnCard(w.lead1.getEmail(), id));                               // never rejected: one version

        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Fix the numbers");
        assertEquals(2, countOnCard(w.lead1.getEmail(), id));
        var first = w.review.versions(w.lead1.getEmail(), id);
        assertEquals(1, first.size());
        assertEquals(1, first.get(0).no());
        assertEquals("Superseded", first.get(0).label());
        assertEquals("Fix the numbers", first.get(0).comment());
        assertEquals(w.lead1.getFullName(), first.get(0).decidedByName());

        correctAndResubmit(id, "Second try");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Still not right");
        assertEquals(3, countOnCard(w.lead1.getEmail(), id));
        assertEquals(2, w.review.versions(w.lead1.getEmail(), id).size());

        // version 1 still holds what was rejected the first time, version 2 the second; the report itself holds the newest
        assertEquals(original, w.review.version(w.lead1.getEmail(), id, 1).body().summary());
        assertEquals("Fix the numbers", w.review.version(w.lead1.getEmail(), id, 1).comment());
        assertEquals("Second try", w.review.version(w.lead1.getEmail(), id, 2).body().summary());
        assertEquals("Still not right", w.review.version(w.lead1.getEmail(), id, 2).comment());
        assertEquals("Second try", w.service.get(w.a.getEmail(), id).body().summary());
    }

    @Test
    void anApprovalOrAFailedRejectionKeepsNoVersion() {
        long id = submitted("2026-11-23");
        assertEquals("COMMENT_TOO_SHORT", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "x")).getCode());
        assertEquals("STALE_VERSION", rejection(() -> w.review.sendBack(w.lead1.getEmail(), id, 99L, "A long enough reason")).getCode());
        assertEquals(List.of(), w.review.versions(w.lead1.getEmail(), id));
        w.review.approve(w.lead1.getEmail(), id, (long) version(id));
        assertEquals(List.of(), w.review.versions(w.lead1.getEmail(), id));
        assertEquals(1, countOnCard(w.lead1.getEmail(), id));
    }

    @Test
    void earlierVersionsFollowTheReportsOwnReadRules() {
        long id = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Fix the numbers");
        for (AppUser may : new AppUser[]{w.a, w.lead1, w.pm1, w.admin, w.superAdmin}) {      // the POC, the project's TL and PM, Admins read-only
            assertEquals(1, w.review.versions(may.getEmail(), id).size(), may.getEmail());
            assertEquals("Fix the numbers", w.review.version(may.getEmail(), id, 1).comment(), may.getEmail());
        }
        for (AppUser no : new AppUser[]{w.lead2, w.pm2}) {                                     // people of another project
            assertStatus(403, () -> w.review.versions(no.getEmail(), id));
            assertStatus(403, () -> w.review.version(no.getEmail(), id, 1));
        }
        assertStatus(404, () -> w.review.version(w.lead1.getEmail(), id, 9));                  // no such version
    }

    @Test
    void withoutTheVersionTableARejectionStillWorks_andThereAreNoEarlierVersions() {
        w.store.versionTable = false;                                                           // a database that does not have the table yet
        long id = submitted("2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) version(id), "Fix the numbers");
        assertEquals("SENT_BACK", state(id));
        assertEquals(List.of(), w.review.versions(w.lead1.getEmail(), id));
        assertEquals(1, countOnCard(w.lead1.getEmail(), id));
    }

    @Test
    void anAdminOrSuperAdminWhoIsThatProjectsPmDecidesOnlyAfterEscalationAndOnlyForThatProject() {
        w.p1.setPm(w.admin);                      // Admin is P1's PM (ProjectService accepts any active user as PM)
        w.p2.setPm(w.superAdmin);                 // Super Admin is P2's PM
        long id = submitted("2026-11-23");        // routed to P1's Team Lead
        assertStatus(403, () -> w.review.approve(w.admin.getEmail(), id, (long) version(id)));        // before escalation only the Team Lead decides
        w.store.escalate(id);
        assertStatus(403, () -> w.review.approve(w.superAdmin.getEmail(), id, (long) version(id)));   // PM of P2, not of P1
        w.review.approve(w.admin.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
        assertTrue(w.store.events.contains("APPROVE:10:" + id + ":" + w.admin.getId() + ":pm:Daily - P1 - 23-11-2026"));
    }
}
