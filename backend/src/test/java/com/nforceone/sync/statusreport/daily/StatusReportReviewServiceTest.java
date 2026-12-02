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
    void theProjectsPmApprovesAndSendsBackAndEachWritesAnEventWithItsCapacityAndANotice() {
        long first = submitted("2026-11-23");
        long second = submitted("2026-11-24");
        w.published.clear();

        w.review.approve(w.pm1.getEmail(), first, (long) version(first));
        assertEquals("APPROVED", state(first));
        assertEquals(w.pm1.getId(), w.store.recs.get(first).decidedBy);
        assertEquals(1 + 1, version(first));
        assertTrue(w.store.events.contains("APPROVE:10:" + first + ":" + w.pm1.getId() + ":pm:Daily - P1 - 2026-11-23"));

        w.review.sendBack(w.pm1.getEmail(), second, (long) version(second), "  Add the failed test ids.  ");
        assertEquals("SENT_BACK", state(second));
        assertEquals("Add the failed test ids.", w.store.recs.get(second).reviewComment);
        assertTrue(w.store.events.contains("SEND_BACK:10:" + second + ":" + w.pm1.getId() + ":pm:Add the failed test ids."));

        List<StatusReportNotice> n = notices();
        assertEquals(2, n.size());
        assertEquals(StatusReportNotice.Kind.APPROVED, n.get(0).kind());
        assertEquals(w.a.getId(), n.get(0).ownerId());
        assertEquals(w.pm1.getId(), n.get(0).actorId());
        assertEquals(StatusReportNotice.Kind.SENT_BACK, n.get(1).kind());
        assertEquals("Add the failed test ids.", n.get(1).comment());
    }

    @Test
    void aSubmitPublishesItsNoticeOnlyWhenItSucceeds() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23")).id();
        w.published.clear();
        assertThrows(StatusReportRejection.class, () -> w.service.submit(w.a.getEmail(), id)); // incomplete
        assertEquals(List.of(), notices());
        w.store.excuse(10, java.time.LocalDate.of(2026, 11, 23)); // so the 24th can be started
        long ok = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id();
        w.store.unexcuse(10, java.time.LocalDate.of(2026, 11, 23));
        assertThrows(StatusReportRejection.class, () -> w.service.submit(w.a.getEmail(), ok)); // 23 Nov is missing again: refused
        assertEquals(List.of(), notices());
        w.store.excuse(10, java.time.LocalDate.of(2026, 11, 23));
        w.service.submit(w.a.getEmail(), ok);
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


    @Test
    void theReportCarriesWhoDecidedItOnceItIsDecided_andNobodyBefore() {
        long id = submitted("2026-11-23");
        assertEquals(null, w.service.get(w.a.getEmail(), id).decidedByName());      // still waiting: nobody has decided
        w.review.sendBack(w.pm1.getEmail(), id, (long) version(id), "Add the failed test ids.");
        var sentBack = w.service.get(w.a.getEmail(), id);
        assertEquals(w.pm1.getFullName(), sentBack.decidedByName());
        assertEquals("Add the failed test ids.", sentBack.reviewComment());
    }
    @Test
    void onlyTheProjectsPmDecidesAdminsSuperAdminsAndTeamLeadsOnlyRead() {
        long id = submitted("2026-11-23");
        // Admin and Super Admin are read-only; a PM of ANOTHER project, a Team Lead and employees are refused too
        for (AppUser no : new AppUser[]{w.admin, w.superAdmin, w.b, w.pm2, w.lead1, w.lead2, w.a}) {
            assertStatus(403, () -> w.review.approve(no.getEmail(), id, (long) version(id)));
            assertStatus(403, () -> w.review.sendBack(no.getEmail(), id, (long) version(id), "x"));
        }
        // they can still READ it
        assertEquals("Daily - P1 - 2026-11-23", w.service.get(w.lead1.getEmail(), id).title());
        assertEquals("Daily - P1 - 2026-11-23", w.service.get(w.admin.getEmail(), id).title());
        assertEquals("Daily - P1 - 2026-11-23", w.service.get(w.superAdmin.getEmail(), id).title());
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.review.approve(w.pm1.getEmail(), id, (long) version(id)));
        w.pm1.setStatus(AppUser.Status.ACTIVE);
        assertEquals("SUBMITTED", state(id));                                    // every refusal left it untouched
        assertEquals(0, w.store.events.stream().filter(e -> e.startsWith("APPROVE") || e.startsWith("SEND_BACK")).count());
        w.review.approve(w.pm1.getEmail(), id, (long) version(id));              // the project's PM may
        assertEquals("APPROVED", state(id));
    }

    @Test
    void anAdminOrSuperAdminWhoIsThatProjectsPmDecidesForThatProjectOnly() {
        w.p1.setPm(w.admin);                      // Admin is P1's PM (ProjectService accepts any active user as PM)
        w.p2.setPm(w.superAdmin);                 // Super Admin is P2's PM
        long id = submitted("2026-11-23");
        assertStatus(403, () -> w.review.approve(w.superAdmin.getEmail(), id, (long) version(id)));   // PM of P2, not of P1
        w.review.approve(w.admin.getEmail(), id, (long) version(id));
        assertEquals("APPROVED", state(id));
        assertTrue(w.store.events.contains("APPROVE:10:" + id + ":" + w.admin.getId() + ":pm:Daily - P1 - 2026-11-23"));
        // and the same Admin is refused on a project they do not manage
        w.setPoc(w.p2, w.b);
        w.allocate(w.p2, w.b);
        long other = w.service.create(w.b.getEmail(), DailyFixtures.valid(20L, "2026-11-23")).id();
        w.service.submit(w.b.getEmail(), other);
        assertStatus(403, () -> w.review.approve(w.admin.getEmail(), other, (long) version(other)));
        assertStatus(404, () -> w.review.approve(w.admin.getEmail(), 424242, 0L));                    // a missing id is still 404
        w.review.sendBack(w.superAdmin.getEmail(), other, (long) version(other), "Needs work");
        assertEquals("SENT_BACK", state(other));
    }

    @Test
    void aNonReviewerLearnsNothingFromTheStateGuards() {
        long draft = w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23")).id();
        // a draft is not decidable; but to someone who may not decide it the answer is 403 either way
        assertStatus(403, () -> w.review.approve(w.b.getEmail(), draft, 0L));
        assertStatus(409, () -> w.review.approve(w.pm1.getEmail(), draft, 0L));
        assertStatus(404, () -> w.review.approve(w.pm1.getEmail(), 424242, 0L));
    }

    /* ------------------------------------------------------------------------------------------------ the guards */

    @Test
    void onlyASubmittedLiveReportCanBeDecided() {
        long id = submitted("2026-11-23");
        long v = version(id);
        w.review.approve(w.pm1.getEmail(), id, v);
        long draft = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id(); // 23 Nov is approved, so the 24th may start
        w.published.clear();
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.pm1.getEmail(), id, v + 1)).getCode());     // already approved
        assertEquals("BAD_STATE", rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v + 1, "c")).getCode());
        w.store.force(id, "SENT_BACK");
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.pm1.getEmail(), id, v + 1)).getCode());     // sent back: the owner fixes it first
        w.store.force(id, "SUBMITTED");
        w.store.recs.get(id).superseded = true;                                                                  // never a superseded report
        assertEquals("SUPERSEDED", rejection(() -> w.review.approve(w.pm1.getEmail(), id, v + 1)).getCode());
        assertEquals("BAD_STATE", rejection(() -> w.review.approve(w.pm1.getEmail(), draft, 0L)).getCode());     // a draft is not pending
        assertEquals(List.of(), notices());
    }

    @Test
    void theVersionIsRequiredAndAStaleOneIs409() {
        long id = submitted("2026-11-23");
        assertEquals(422, rejection(() -> w.review.approve(w.pm1.getEmail(), id, null)).getStatusCode().value());
        assertEquals("VERSION_REQUIRED", rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, null, "c")).getCode());
        StatusReportRejection stale = rejection(() -> w.review.approve(w.pm1.getEmail(), id, version(id) + 5L));
        assertEquals(409, stale.getStatusCode().value());
        assertEquals("STALE_VERSION", stale.getCode());
        assertEquals("SUBMITTED", state(id));
    }

    @Test
    void aSendBackNeedsARealCommentOfReasonableLength() {
        long id = submitted("2026-11-23");
        long v = version(id);
        for (String bad : new String[]{null, "", "   "}) assertEquals("COMMENT_REQUIRED", rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v, bad)).getCode());
        assertEquals("COMMENT_TOO_LONG", rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v, "x".repeat(1001))).getCode());
        assertEquals("COMMENT_INVALID", rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v, "ba\u0000d")).getCode()); // (a NUL at either end is trimmed away, never stored)
        assertEquals("SUBMITTED", state(id));
        w.review.sendBack(w.pm1.getEmail(), id, v, "x".repeat(1000)); // exactly the limit is fine
        assertEquals("SENT_BACK", state(id));
    }

    /** Direct pins (P5 follow-up): the exact status, code and wording the page shows, for a missing and an over-long comment. */
    @Test
    void aMissingOrOverLongSendBackCommentIsExactly422WithItsCodeAndMessage_andNothingChanges() {
        long id = submitted("2026-11-23");
        long v = version(id);
        for (String missing : new String[]{null, "", "   ", "\n\t "}) {
            StatusReportRejection r = rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v, missing));
            assertEquals(422, r.getStatusCode().value());
            assertEquals("COMMENT_REQUIRED", r.getCode());
            assertEquals("Say what needs to change: a comment is required to send a report back.", r.getReason());
        }
        for (String tooLong : new String[]{"x".repeat(1001), "  " + "x".repeat(1001) + "  ", "x".repeat(5000)}) {
            StatusReportRejection r = rejection(() -> w.review.sendBack(w.pm1.getEmail(), id, v, tooLong));
            assertEquals(422, r.getStatusCode().value());
            assertEquals("COMMENT_TOO_LONG", r.getCode());
            assertEquals("The comment is too long (max 1000 characters).", r.getReason());
        }
        // an Admin who is not the project's PM is refused (403) before the comment is even looked at; the report is untouched by every refusal
        assertStatus(403, () -> w.review.sendBack(w.admin.getEmail(), id, v, " "));
        assertEquals("SUBMITTED", state(id));
        assertEquals(v, version(id));
        assertEquals(0, notices().stream().filter(n -> n.kind() == StatusReportNotice.Kind.SENT_BACK).count());
        // padding around exactly 1000 characters is trimmed, so it is accepted
        w.review.sendBack(w.pm1.getEmail(), id, v, "  " + "x".repeat(1000) + "  ");
        assertEquals("SENT_BACK", state(id));
    }

    @Test
    void anApprovalNeedsNoCommentAndStoresNone() {
        long id = submitted("2026-11-23");
        w.review.approve(w.pm1.getEmail(), id, (long) version(id));
        assertEquals(null, w.store.recs.get(id).reviewComment);
        assertEquals("APPROVED", state(id));
    }

    @Test
    void aSentBackReportGoesBackToItsOwnerWhoCanFixAndResubmitIt() {
        long id = submitted("2026-11-23");
        w.review.sendBack(w.pm1.getEmail(), id, (long) version(id), "Fix the plan");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected((long) version(id)));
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
        w.review.sendBack(w.pm1.getEmail(), id, (long) version(id), "Still needs work");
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
    void canDecideIsTrueOnlyForTheProjectsPmAndFalseForAdminsTeamLeadsAndOwnReports() {
        seedTwoProjects();
        ReviewRow p1 = w.review.queue(w.pm1.getEmail(), null, null, null).get(0);
        assertTrue(p1.canDecide());
        assertFalse(w.review.queue(w.lead1.getEmail(), null, null, null).get(0).canDecide());
        // Admin and Super Admin see every row, read-only: none is decidable
        assertEquals(2, w.review.queue(w.admin.getEmail(), null, null, null).size());
        assertTrue(w.review.queue(w.admin.getEmail(), null, null, null).stream().noneMatch(ReviewRow::canDecide));
        assertTrue(w.review.queue(w.superAdmin.getEmail(), null, null, null).stream().noneMatch(ReviewRow::canDecide));
        // unless they are that project's PM: then only that project's rows are decidable
        w.p1.setPm(w.admin);
        var rows = w.review.queue(w.admin.getEmail(), null, null, null);
        assertTrue(rows.stream().filter(r -> r.projectId() == 10).allMatch(ReviewRow::canDecide));
        assertTrue(rows.stream().filter(r -> r.projectId() == 20).noneMatch(ReviewRow::canDecide));
        w.p1.setPm(w.pm1);
        // an Admin who owns a report sees it but cannot decide it
        long mine = w.store.insert(10, w.admin.getId(), "Daily - P1 - admin's", DailyFixtures.valid(10L, "2026-11-25"), "hx");
        w.store.force(mine, "SUBMITTED");
        ReviewRow own = w.review.queue(w.admin.getEmail(), null, 10L, null).stream().filter(r -> r.id() == mine).findFirst().orElseThrow();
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
        assertFalse(w.review.queue(w.lead1.getEmail(), null, null, null).get(0).canDecide());   // the lead reads only
    }

    @Test
    void theStateFilterAndSearchWork() {
        seedTwoProjects();
        long id = w.store.recs.values().stream().filter(r -> r.projectId == 10 && r.state.equals("SUBMITTED")).findFirst().orElseThrow().id;
        w.review.approve(w.pm1.getEmail(), id, (long) version(id));
        assertEquals(1, w.review.queue(w.admin.getEmail(), "APPROVED", null, null).size());
        assertEquals(1, w.review.queue(w.admin.getEmail(), "SUBMITTED", null, null).size());
        assertEquals(0, w.review.queue(w.admin.getEmail(), "SENT_BACK", null, null).size());
        assertEquals("BAD_STATE_FILTER", rejection(() -> w.review.queue(w.admin.getEmail(), "DRAFT", null, null)).getCode());
        assertEquals(1, w.review.queue(w.admin.getEmail(), null, null, "emp b").size()); // by owner name
        assertEquals(1, w.review.queue(w.admin.getEmail(), null, 20L, null).size());
    }
}
