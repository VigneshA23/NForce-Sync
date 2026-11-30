package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Report;
import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Daily Report's rules end to end through the REAL service, policy, PocValidity and PocCapabilityService over an in-memory
 * store: who may file, orphaned days, identical content, read scoping, the business-day boundary, the day rules and the states.
 */
class StatusReportServiceTest {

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

    private long draft(com.nforceone.sync.auth.AppUser who, String date) {
        return w.service.create(who.getEmail(), DailyFixtures.valid(10L, date)).id();
    }

    private long filed(com.nforceone.sync.auth.AppUser who, String date) {
        long id = draft(who, date);
        w.service.submit(who.getEmail(), id);
        return id;
    }

    /** The same text every day, so two days carry identical content. */
    private static DailyReportBody fixed(Long project, String date) {
        DailyReportBody v = DailyFixtures.valid(project, date);
        return new DailyReportBody(project, v.sprint(), v.sprintStart(), v.sprintEnd(), date, v.preparedBy(), v.reviewedBy(), v.status(),
                "same summary", v.scope(), "same dev", "same qa", v.tests(), v.defects(), v.blockers(), v.plan(), null);
    }

    /* ------------------------------------------------------------------------------------------- who may file */

    @Test
    void onlyTheValidFilingPocMayCreateEditSubmitCopyOrDeleteAndNoRoleIsExempt() {
        long id = draft(w.a, "2026-11-23");
        for (var who : List.of(w.b, w.pm1, w.admin, w.superAdmin, w.lead1, w.pm2)) {
            String e = who.getEmail();
            assertStatus(403, () -> w.service.create(e, DailyFixtures.valid(10L, "2026-11-24")));
            assertStatus(403, () -> w.service.update(e, id, new DailyReportBody(10L, "3", "2026-11-02", "2026-11-27", "2026-11-23", "x", "y", "Green", "s", "s", "s", "s", null, null, null, null, 0L)));
            assertStatus(403, () -> w.service.delete(e, id));
            assertStatus(403, () -> w.service.copy(e, id));
            assertStatus(403, () -> w.service.submit(e, id));
            assertStatus(403, () -> w.service.rulesCheck(e, DailyFixtures.valid(10L, "2026-11-24"), null));
        }
        assertEquals("DRAFT", w.store.recs.get(id).state); // nothing happened
    }

    @Test
    void anUnknownProjectIsTheSame403SoItCannotBeProbed() {
        assertStatus(403, () -> w.service.create(w.a.getEmail(), DailyFixtures.valid(999L, "2026-11-23")));
        assertStatus(403, () -> w.service.create(w.b.getEmail(), DailyFixtures.valid(999L, "2026-11-23")));
    }

    @Test
    void filingStopsTheMomentTheStoredPocStopsQualifying() {
        long id = draft(w.a, "2026-11-23");
        w.deallocate(w.p1, w.a); // allocation ended; the stored POC has not been cleared yet
        assertStatus(403, () -> w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")));
        assertStatus(403, () -> w.service.submit(w.a.getEmail(), id));
        w.allocate(w.p1, w.a);
        w.p1.setStatus(com.nforceone.sync.project.Project.Status.ON_HOLD); // an On Hold project keeps its POC but nobody files
        assertStatus(403, () -> w.service.submit(w.a.getEmail(), id));
        w.p1.setStatus(com.nforceone.sync.project.Project.Status.ACTIVE);
        w.a.setStatus(com.nforceone.sync.auth.AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.service.submit(w.a.getEmail(), id));
        w.a.setStatus(com.nforceone.sync.auth.AppUser.Status.ACTIVE);
        w.service.submit(w.a.getEmail(), id); // qualifying again: works
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void afterAPocChangeTheOldPocsDraftIsReadOnlyAndTheNewPocCannotEditItEither() {
        long id = draft(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        String a = w.a.getEmail(), b = w.b.getEmail();
        assertStatus(403, () -> w.service.create(a, DailyFixtures.valid(10L, "2026-11-24")));
        assertStatus(403, () -> w.service.submit(a, id));
        assertStatus(403, () -> w.service.delete(a, id));
        assertStatus(403, () -> w.service.copy(a, id));
        Report asOwner = w.service.get(a, id); // the owner still sees it
        assertTrue(asOwner.ownedByMe());
        assertFalse(asOwner.editable());
        assertEquals("NOT_POC", asOwner.readOnlyReason());
        Report asPoc = w.service.get(b, id); // the new POC may read it, not touch it
        assertFalse(asPoc.editable());
        assertEquals("NOT_OWNER", asPoc.readOnlyReason());
        assertStatus(403, () -> w.service.submit(b, id));
        assertStatus(403, () -> w.service.delete(b, id));
    }

    /* ----------------------------------------------------------------------------------------- orphaned days */

    @Test
    void anOrphanedDayShowsFileAgainAndTheNewPocCanFileItWhichSupersedesTheOrphan() {
        long orphan = draft(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);

        Board board = w.service.board(w.b.getEmail(), null);
        DailyReportCalendar.Day day = board.projects().get(0).days().stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 23))).findFirst().orElseThrow();
        assertEquals("previous_poc", day.status());
        assertTrue(day.orphaned());
        assertEquals("Filed by a previous POC, file again", day.note());
        assertEquals(LocalDate.of(2026, 11, 23), board.projects().get(0).nextRequired());

        long fresh = w.service.create(w.b.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id(); // not a duplicate
        assertTrue(w.store.recs.get(orphan).superseded);
        assertEquals(w.a.getId(), w.store.recs.get(orphan).ownerId); // original owner kept
        assertFalse(w.store.recs.get(fresh).superseded);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("SUPERSEDE:10:" + orphan)));

        Report old = w.service.get(w.a.getEmail(), orphan); // still readable by its owner, read-only
        assertTrue(old.superseded());
        assertFalse(old.editable());
        assertEquals("SUPERSEDED", old.readOnlyReason());
        assertStatus(403, () -> w.service.submit(w.b.getEmail(), orphan)); // not b's report: only the owner submits
    }

    @Test
    void aSubmittedReportByAPreviousPocIsNotAnOrphanAndStillHoldsTheDay() {
        filed(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        StatusReportRejection r = rejection(() -> w.service.create(w.b.getEmail(), DailyFixtures.valid(10L, "2026-11-23")));
        assertEquals(List.of("duplicate"), ruleCodes(r));
        assertNotNull(r.getExistingReportId());
    }

    /* ---------------------------------------------------------------------------- identical-content check */

    @Test
    void theNewPocWhoCopiesAPreviousPocsSentBackReportIsNotBlocked() {
        long source = w.service.create(w.a.getEmail(), fixed(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), source);
        w.store.force(source, "SENT_BACK"); // (sending back arrives in Phase 2)
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);

        long copy = w.service.copy(w.b.getEmail(), source).id();
        DailyReportBody copied = w.service.get(w.b.getEmail(), copy).body();
        assertNull(copied.date());                    // cleared on copy
        assertNull(copied.summary());
        // the new POC fills the same date, status and texts again: exactly the same content as the sent-back original
        DailyReportBody refilled = fixed(10L, "2026-11-23");
        w.service.update(w.b.getEmail(), copy, new DailyReportBody(10L, refilled.sprint(), refilled.sprintStart(), refilled.sprintEnd(), refilled.date(),
                refilled.preparedBy(), refilled.reviewedBy(), refilled.status(), refilled.summary(), refilled.scope(), refilled.devSummary(), refilled.qaSummary(),
                refilled.tests(), refilled.defects(), refilled.blockers(), refilled.plan(), 0L));
        assertEquals(DailyReportContent.hash(refilled), w.store.recs.get(source).hash);   // identical content...
        w.service.submit(w.b.getEmail(), copy);                                            // ...and it is not blocked
        assertEquals("SUBMITTED", w.store.recs.get(copy).state);
        assertTrue(w.store.recs.get(source).superseded); // the day's orphan was superseded when the copy was dated
    }

    @Test
    void identicalContentIsRefusedAgainstAnotherLiveSubmittedOrApprovedReportOfTheSameProject() {
        long first = w.service.create(w.a.getEmail(), fixed(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), first);
        w.store.force(first, "APPROVED");
        long second = w.service.create(w.a.getEmail(), fixed(10L, "2026-11-24")).id();
        StatusReportRejection r = rejection(() -> w.service.submit(w.a.getEmail(), second));
        assertEquals("DUPLICATE_CONTENT", r.getCode());
        assertEquals(409, r.getStatusCode().value());
        assertEquals(first, r.getExistingReportId());
        assertTrue(r.getReason().contains("Daily - P1 - 2026-11-23"));
        assertEquals("DRAFT", w.store.recs.get(second).state);
        // one real change and it goes through
        DailyReportBody changed = fixed(10L, "2026-11-24");
        w.service.update(w.a.getEmail(), second, new DailyReportBody(10L, changed.sprint(), changed.sprintStart(), changed.sprintEnd(), changed.date(), changed.preparedBy(),
                changed.reviewedBy(), changed.status(), "a different summary", changed.scope(), changed.devSummary(), changed.qaSummary(), changed.tests(), changed.defects(),
                changed.blockers(), changed.plan(), 0L));
        w.service.submit(w.a.getEmail(), second);
    }

    @Test
    void aDraftOrASentBackReportIsNeverComparedAndTheDateIsNeverPartOfIt() {
        filed(w.a, "2026-11-23");
        // a live sent-back report by someone else, same project, carrying content X
        DailyReportBody x = fixed(10L, "2026-11-25");
        long other = w.store.insert(10, 99, "Daily - P1 - 2026-11-25", x, DailyReportContent.hash(x));
        w.store.force(other, "SENT_BACK");
        long mine = w.service.create(w.a.getEmail(), fixed(10L, "2026-11-24")).id();
        w.service.submit(w.a.getEmail(), mine); // content X again, but only SUBMITTED / APPROVED reports are compared
        assertEquals("SUBMITTED", w.store.recs.get(mine).state);
    }

    /* ----------------------------------------------------------------------------------------- read scoping */

    @Test
    void anotherProjectsEmployeePmOrLeadGets403WithNoContentLeak() {
        DailyReportBody secret = DailyFixtures.valid(10L, "2026-11-23");
        long id = w.service.create(w.a.getEmail(), new DailyReportBody(10L, secret.sprint(), secret.sprintStart(), secret.sprintEnd(), secret.date(), secret.preparedBy(),
                secret.reviewedBy(), secret.status(), "SECRET-SUMMARY", secret.scope(), secret.devSummary(), secret.qaSummary(), secret.tests(), secret.defects(),
                secret.blockers(), secret.plan(), null)).id();
        for (var who : List.of(w.b, w.pm2, w.lead2)) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> w.service.get(who.getEmail(), id));
            assertEquals(403, ex.getStatusCode().value());
            assertEquals(StatusReportPolicy.CANNOT_SEE, ex.getReason());
            assertFalse(String.valueOf(ex.getMessage()).contains("SECRET"));
            assertFalse(String.valueOf(ex.getMessage()).contains("Daily"));
            assertStatus(403, () -> w.service.list(who.getEmail(), 10L, null));
            assertStatus(403, () -> w.service.board(who.getEmail(), 10L));
            assertStatus(403, () -> w.service.board(who.getEmail(), null));
        }
        assertEquals(List.of(), w.service.list(w.b.getEmail(), null, null)); // the unfiltered list leaks nothing either
        for (var who : List.of(w.a, w.pm1, w.lead1, w.admin, w.superAdmin)) assertEquals("SECRET-SUMMARY", w.service.get(who.getEmail(), id).body().summary());
        w.pm1.setStatus(com.nforceone.sync.auth.AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.service.get(w.pm1.getEmail(), id)); // a deactivated PM is nobody
    }

    @Test
    void aMissingReportIs404() {
        assertStatus(404, () -> w.service.get(w.a.getEmail(), 424242));
    }

    @Test
    void theBoardWithoutAProjectGivesAStripPerProjectTheUserIsPocOfAndWithOneItIsScoped() {
        w.setPoc(w.p3, w.a);
        w.allocate(w.p3, w.a);
        Board all = w.service.board(w.a.getEmail(), null);
        assertEquals(List.of(10L, 30L), all.projects().stream().map(DailyReportDtos.ProjectStrip::projectId).toList());
        assertEquals(1, w.service.board(w.a.getEmail(), 30L).projects().size());
        assertStatus(403, () -> w.service.board(w.a.getEmail(), 20L)); // not a POC project
        assertEquals(4, all.projects().get(0).days().size());          // from the project start, 23..26 Nov
        assertEquals(LocalDate.of(2026, 11, 26), all.today());
        assertEquals(0, all.counts().get("DRAFT"));
    }

    @Test
    void theListIsOwnPlusPocProjectsAndSearchableByProjectOrDate() {
        draft(w.a, "2026-11-23");
        assertEquals(1, w.service.list(w.a.getEmail(), null, "P1").size());
        assertEquals(1, w.service.list(w.a.getEmail(), null, "2026-11-23").size());
        assertEquals(0, w.service.list(w.a.getEmail(), null, "nothing").size());
        assertTrue(w.service.list(w.a.getEmail(), null, null).get(0).editable());
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        assertEquals(1, w.service.list(w.b.getEmail(), null, null).size());              // the new POC sees the project's reports
        assertFalse(w.service.list(w.b.getEmail(), null, null).get(0).editable());
        assertFalse(w.service.list(w.a.getEmail(), null, null).get(0).editable());       // the old POC sees their own, read-only
    }

    /* ------------------------------------------------------------------------------------ business-day clock */

    @Test
    void theDayRollsOverAt0030IstNotAtUtcMidnight() {
        // 00:30 IST on 26 Nov = 19:00 UTC on 25 Nov
        StatusReportWorld after = new StatusReportWorld(Instant.parse("2026-11-25T19:00:00Z"));
        after.setPoc(after.p4, after.a);
        after.allocate(after.p4, after.a);
        assertEquals(LocalDate.of(2026, 11, 26), after.service.board(after.a.getEmail(), null).today());
        long id = after.service.create(after.a.getEmail(), DailyFixtures.valid(40L, "2026-11-26")).id(); // today: allowed
        assertNotNull(after.store.recs.get(id));

        // 23:59 IST on 25 Nov = 18:29 UTC: 26 Nov is still the future
        StatusReportWorld before = new StatusReportWorld(Instant.parse("2026-11-25T18:29:00Z"));
        before.setPoc(before.p4, before.a);
        before.allocate(before.p4, before.a);
        StatusReportRejection r = rejection(() -> before.service.create(before.a.getEmail(), DailyFixtures.valid(40L, "2026-11-26")));
        assertEquals(List.of("future"), ruleCodes(r));
        assertEquals(LocalDate.of(2026, 11, 25), before.service.board(before.a.getEmail(), null).today());
    }

    @Test
    void theFilingPocRuleAlsoUsesTheBusinessDay() {
        // allocated only from 26 Nov (the allocation mock answers per call; here: not allocated at all before the moment)
        StatusReportWorld wd = new StatusReportWorld(Instant.parse("2026-11-25T19:00:00Z"));
        wd.setPoc(wd.p4, wd.a); // not allocated
        assertStatus(403, () -> wd.service.create(wd.a.getEmail(), DailyFixtures.valid(40L, "2026-11-26")));
    }

    /* ------------------------------------------------------------------------------------------- day rules */

    @Test
    void futureOutsideWindowWeekendHolidayAndDuplicateAreRefusedWithTheirCodes() {
        assertEquals(List.of("future"), ruleCodes(rejection(() -> draft(w.a, "2026-11-27"))));
        assertEquals(List.of("outside_window"), ruleCodes(rejection(() -> draft(w.a, "2026-11-20"))));
        w.holidayDates.add(LocalDate.of(2026, 11, 25));
        filed(w.a, "2026-11-23");
        filed(w.a, "2026-11-24");
        assertEquals(List.of("holiday"), ruleCodes(rejection(() -> draft(w.a, "2026-11-25"))));

        w.setPoc(w.p6, w.a);
        w.allocate(w.p6, w.a);
        assertEquals(List.of("weekend"), ruleCodes(rejection(() -> w.service.create(w.a.getEmail(), DailyFixtures.valid(60L, "2026-11-21")))));
    }

    @Test
    void aSecondLiveReportForTheSameDayIsRefusedWithAPointerToTheFirst() {
        long first = draft(w.a, "2026-11-23");
        StatusReportRejection r = rejection(() -> draft(w.a, "2026-11-23"));
        assertEquals(List.of("duplicate"), ruleCodes(r));
        assertEquals(first, r.getExistingReportId());
    }

    @Test
    void earlierDaysMustBeFiledFirstAndAnAdminExcuseClearsAGap() {
        assertEquals(List.of("missed_days"), ruleCodes(rejection(() -> draft(w.a, "2026-11-24"))));
        w.store.excuse(10, LocalDate.of(2026, 11, 23));   // e.g. the project was On Hold that day
        long id = draft(w.a, "2026-11-24");
        w.store.unexcuse(10, LocalDate.of(2026, 11, 23)); // gone again: the submit re-checks everything
        assertEquals(List.of("missed_days"), ruleCodes(rejection(() -> w.service.submit(w.a.getEmail(), id))));
    }

    /* --------------------------------------------------------------------------------- validation and states */

    @Test
    void aHalfFilledDraftSavesButUnstorableValuesAndAnIncompleteSubmitAreRefused() {
        var saved = w.service.create(w.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23"));
        assertFalse(saved.issues().isEmpty());
        assertEquals(0, saved.version());

        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-24");
        StatusReportRejection tooLong = rejection(() -> w.service.create(w.a.getEmail(), new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(),
                v.preparedBy(), v.reviewedBy(), v.status(), "x".repeat(4001), v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), null)));
        assertEquals(422, tooLong.getStatusCode().value());
        assertEquals("VALIDATION", tooLong.getCode());
        assertEquals(422, rejection(() -> w.service.create(w.a.getEmail(), new DailyReportBody(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null))).getStatusCode().value());

        StatusReportRejection incomplete = rejection(() -> w.service.submit(w.a.getEmail(), saved.id()));
        assertEquals(422, incomplete.getStatusCode().value());
        // project and date were given: 6 details + 4 summary + 1 test rows + 5 defects + 1 plan = 17 left to fix
        assertEquals(17, incomplete.getIssues().size());
        assertEquals("DRAFT", w.store.recs.get(saved.id()).state);
    }

    @Test
    void updateRefusesAMovedProjectAndAMissingVersion() {
        long id = draft(w.a, "2026-11-23");
        DailyReportBody v = DailyFixtures.valid(20L, "2026-11-23");
        assertEquals("PROJECT_FIXED", rejection(() -> w.service.update(w.a.getEmail(), id, new DailyReportBody(20L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(),
                v.reviewedBy(), v.status(), v.summary(), v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), 0L))).getCode());
        assertEquals("VERSION_REQUIRED", rejection(() -> w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23"))).getCode());
        assertEquals("STALE_VERSION", rejection(() -> w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(5L))).getCode());
    }

    @Test
    void theStateMachineDraftSubmittedAndItsGuards() {
        long id = draft(w.a, "2026-11-23");
        var saved = w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L));
        assertEquals(1, saved.version());
        assertTrue(saved.issues().isEmpty());
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
        assertEquals("BAD_STATE", rejection(() -> w.service.submit(w.a.getEmail(), id)).getCode());
        assertEquals("BAD_STATE", rejection(() -> w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(2L))).getCode());
        assertEquals("BAD_STATE", rejection(() -> w.service.delete(w.a.getEmail(), id)).getCode());
        w.store.force(id, "APPROVED");
        assertTrue(rejection(() -> w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(2L))).getReason().contains("approved"));
        long copy = w.service.copy(w.a.getEmail(), id).id(); // an approved report can be reused
        assertEquals("DRAFT", w.store.recs.get(copy).state);
        assertEquals(w.a.getId(), w.store.recs.get(copy).ownerId);
    }

    @Test
    void aSentBackReportCanBeEditedAndResubmittedAndADraftCanBeDeleted() {
        long id = filed(w.a, "2026-11-23");
        w.store.force(id, "SENT_BACK");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(1L));
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);

        long d = draft(w.a, "2026-11-24");
        w.service.delete(w.a.getEmail(), d);
        assertStatus(404, () -> w.service.get(w.a.getEmail(), d));
    }

    @Test
    void replacingThePocLeavesEveryReportWithItsOriginalOwnerAndState() {
        long done = filed(w.a, "2026-11-23");
        long open = draft(w.a, "2026-11-24");
        var before = List.of(w.store.recs.get(done).ownerId + w.store.recs.get(done).state + w.store.recs.get(done).version,
                w.store.recs.get(open).ownerId + w.store.recs.get(open).state + w.store.recs.get(open).version);
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        var after = List.of(w.store.recs.get(done).ownerId + w.store.recs.get(done).state + w.store.recs.get(done).version,
                w.store.recs.get(open).ownerId + w.store.recs.get(open).state + w.store.recs.get(open).version);
        assertEquals(before, after);
        assertEquals(w.a.getId(), w.store.recs.get(done).ownerId);
        assertEquals(w.a.getId(), w.store.recs.get(open).ownerId);
    }

    @Test
    void aReportCarriesTheBusinessZoneIdSoTheScreenCanShowItsTimesInThatZone() {
        long id = draft(w.a, "2026-11-23");
        String zone = w.service.get(w.a.getEmail(), id).businessZone();
        assertEquals(w.clock.zone().getId(), zone);
        assertTrue(zone != null && !zone.isBlank());
    }
}
