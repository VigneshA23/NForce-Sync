package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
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
    void afterAPocChangeTheNewPocCanViewEditAndSubmitTheOldPocsDraft_andBecomesItsOwner() {
        long id = draft(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        String a = w.a.getEmail(), b = w.b.getEmail();
        // the old POC is no longer the POC: they cannot file, submit or delete, but can still read what they started
        assertStatus(403, () -> w.service.create(a, DailyFixtures.valid(10L, "2026-11-24")));
        assertStatus(403, () -> w.service.submit(a, id));
        assertStatus(403, () -> w.service.delete(a, id));
        Report asOwner = w.service.get(a, id);
        assertTrue(asOwner.ownedByMe());
        assertFalse(asOwner.editable());
        assertEquals("NOT_POC", asOwner.readOnlyReason());
        // the new POC is responsible for it now: they see it and may edit it, whoever started it
        Report asPoc = w.service.get(b, id);
        assertFalse(asPoc.ownedByMe());
        assertTrue(asPoc.editable());
        assertNull(asPoc.readOnlyReason());
        assertTrue(w.service.list(b, null, null).get(0).editable());
        assertEquals(w.a.getId(), w.store.recs.get(id).ownerId);          // viewing changes nothing
        // saving it hands it to them: filed, prepared and (once submitted) answered for by the new POC
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-23");
        w.service.update(b, id, new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(), v.status(),
                "carried on by the new POC", v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), 0L));
        assertEquals(w.b.getId(), w.store.recs.get(id).ownerId);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("TAKEOVER:10:" + id)));
        assertTrue(w.service.get(b, id).ownedByMe());
        w.service.submit(b, id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
        assertEquals(w.b.getFullName(), w.store.recs.get(id).body.preparedBy());
        assertStatus(403, () -> w.service.update(a, id, v));              // and the old POC still cannot touch it
    }

    @Test
    void theNewPocCanDeleteAnOldPocsDraft() {
        long id = draft(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        w.service.delete(w.b.getEmail(), id);
        assertStatus(404, () -> w.service.get(w.b.getEmail(), id));
    }

    /* ----------------------------------------------------------------------------------------- orphaned days */

    @Test
    void aDraftLeftByAPreviousPocShowsAsADraftOnTheNewPocsBoard_andAnotherReportForThatDayIsADuplicate() {
        long left = draft(w.a, "2026-11-23");
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);

        Board board = w.service.board(w.b.getEmail(), null);
        DailyReportCalendar.Day day = board.projects().get(0).days().stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 23))).findFirst().orElseThrow();
        assertEquals("draft", day.status());
        assertFalse(day.orphaned());
        assertEquals(left, day.reportId());
        assertEquals(LocalDate.of(2026, 11, 23), board.projects().get(0).nextRequired());

        StatusReportRejection rej = rejection(() -> w.service.create(w.b.getEmail(), DailyFixtures.valid(10L, "2026-11-23")));
        assertEquals(List.of("duplicate"), ruleCodes(rej));
        assertEquals(left, rej.getExistingReportId());
        assertFalse(w.store.recs.get(left).superseded);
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
    void theNewPocResubmitsAPreviousPocsSentBackReportAfterFixingIt() {
        long source = w.service.create(w.a.getEmail(), fixed(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), source);
        w.store.force(source, "SENT_BACK"); // (sending back arrives in Phase 2)
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        assertTrue(w.service.get(w.b.getEmail(), source).editable());
        DailyReportBody v = fixed(10L, "2026-11-23");
        long version = w.store.recs.get(source).version;
        w.service.update(w.b.getEmail(), source, new DailyReportBody(10L, v.sprint(), v.sprintStart(), v.sprintEnd(), v.date(), v.preparedBy(), v.reviewedBy(),
                v.status(), "fixed after the rejection", v.scope(), v.devSummary(), v.qaSummary(), v.tests(), v.defects(), v.blockers(), v.plan(), version));
        w.service.submit(w.b.getEmail(), source);
        assertEquals("SUBMITTED", w.store.recs.get(source).state);
        assertEquals(w.b.getId(), w.store.recs.get(source).ownerId);
    }

    @Test
    void cloneMakesADraftWithAllTheContentAndNoDate_thePocThenPicksTheDay() {
        long source = filed(w.a, "2026-11-23");
        long copy = w.service.copy(w.a.getEmail(), source).id();
        Report c = w.service.get(w.a.getEmail(), copy);
        Report o = w.service.get(w.a.getEmail(), source);
        assertEquals("DRAFT", c.state());
        assertNull(c.body().date());                                  // to be picked
        assertEquals(o.body().summary(), c.body().summary());         // nothing to retype
        assertEquals(o.body().devSummary(), c.body().devSummary());
        assertEquals(o.body().status(), c.body().status());
        assertEquals(o.body().tests(), c.body().tests());
        assertEquals("SUBMITTED", w.store.recs.get(source).state);    // the source is untouched
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("CLONE:10:" + copy)));
        // the new day, same words: saved as a draft, then the identical-content rule asks for the day's real information at submit
        DailyReportBody v = DailyFixtures.valid(10L, "2026-11-24");
        long version = w.store.recs.get(copy).version;
        w.service.update(w.a.getEmail(), copy, new DailyReportBody(10L, c.body().sprint(), c.body().sprintStart(), c.body().sprintEnd(), "2026-11-24",
                c.body().preparedBy(), c.body().reviewedBy(), c.body().status(), c.body().summary(), c.body().scope(), c.body().devSummary(),
                c.body().qaSummary(), c.body().tests(), c.body().defects(), c.body().blockers(), c.body().plan(), version));
        assertEquals("2026-11-24", w.service.get(w.a.getEmail(), copy).body().date());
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
        assertTrue(r.getReason().contains("Daily - P1 - 23-11-2026"));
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
        long other = w.store.insert(10, 99, "Daily - P1 - 25-11-2026", x, DailyReportContent.hash(x));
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
        assertEquals("SECRET-SUMMARY", w.service.get(w.a.getEmail(), id).body().summary());          // the owner reads their draft
        for (var who : List.of(w.pm1, w.lead1, w.admin, w.superAdmin)) assertStatus(404, () -> w.service.get(who.getEmail(), id)); // nobody else does
        w.service.submit(w.a.getEmail(), id);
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
        assertEquals(1, w.service.list(w.a.getEmail(), null, "23-11-2026").size());
        assertEquals(0, w.service.list(w.a.getEmail(), null, "nothing").size());
        assertTrue(w.service.list(w.a.getEmail(), null, null).get(0).editable());
        w.setPoc(w.p1, w.b);
        w.allocate(w.p1, w.b);
        assertEquals(1, w.service.list(w.b.getEmail(), null, null).size());              // the new POC sees the project's reports
        assertTrue(w.service.list(w.b.getEmail(), null, null).get(0).editable());        // and may edit it: they are responsible now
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
    void anyOwedDayCanBeFiledAndSubmittedInAnyOrder_earlierUnfiledDaysBlockNothing() {
        // 23, 24 and 25 Nov have nothing filed, and the 26th (today) is submitted first
        long thursday = filed(w.a, "2026-11-26");
        assertEquals("SUBMITTED", w.store.recs.get(thursday).state);
        // then a day in the middle, and only afterwards the first one: no order is required
        long tuesday = filed(w.a, "2026-11-24");
        long monday = filed(w.a, "2026-11-23");
        for (long id : new long[]{thursday, tuesday, monday}) assertEquals("SUBMITTED", w.store.recs.get(id).state);
        // the other day rules still hold: a second report for a held day, a future day, a weekend
        assertEquals(List.of("duplicate"), ruleCodes(rejection(() -> draft(w.a, "2026-11-24"))));
        assertEquals(List.of("future"), ruleCodes(rejection(() -> draft(w.a, "2026-11-27"))));
        // the calendar still shows the day nobody has filed as missed (information only, it blocks nothing)
        assertEquals("missed", w.service.board(w.a.getEmail(), null).projects().get(0).days().stream()
                .filter(d -> d.date().equals(LocalDate.of(2026, 11, 25))).findFirst().orElseThrow().status());
    }

    @Test
    void theLiveRulesCheckDoesNotMentionEarlierDays() {
        var check = w.service.rulesCheck(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-26"), null);
        assertEquals(true, check.ok());
        assertEquals(List.of(), check.issues());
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
        // project and date were given, and the server fills Prepared by / Reviewed by itself: 4 details + 4 summary + 1 test rows + 5 defects + 1 plan = 15 left to fix
        assertEquals(15, incomplete.getIssues().size());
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

    /* ------------------------------------------------------------------------------------------------ withdraw */

    @Test
    void thePocCanWithdrawASubmittedReportBackToADraftAndSubmitItAgainAsAResubmission() {
        long id = filed(w.a, "2026-11-23");
        assertTrue(w.service.get(w.a.getEmail(), id).canWithdraw());

        w.service.withdraw(w.a.getEmail(), id);

        var r = w.store.recs.get(id);
        assertEquals("DRAFT", r.state);
        assertNull(r.approverId);          // the approver, the escalation and the submit time are cleared
        assertNull(r.escalatedAt);
        assertNull(r.submittedAt);
        assertTrue(w.store.events.stream().anyMatch(e -> e.contains("WITHDRAW")), w.store.events.toString());
        var dto = w.service.get(w.a.getEmail(), id);
        assertTrue(dto.editable());
        assertFalse(dto.canWithdraw());

        w.service.submit(w.a.getEmail(), id);                 // it can go again
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
        assertEquals(2, w.store.countEvents(id, "SUBMIT"));   // so the audit shows the second one as a resubmit
    }

    @Test
    void aWithdrawIsRecordedWithTheActorAndTellsTheApproverOnly() {
        long id = filed(w.a, "2026-11-23");
        w.published.clear();
        w.service.withdraw(w.a.getEmail(), id);
        var n = notices();
        assertEquals(1, n.size());
        assertEquals(StatusReportNotice.Kind.WITHDRAWN, n.get(0).kind());
        assertEquals(w.a.getId(), n.get(0).actorId());
        assertEquals(id, n.get(0).reportId());
    }

    @Test
    void onlyTheCurrentFilingPocMayWithdrawAndNoRoleIsExempt() {
        long id = filed(w.a, "2026-11-23");
        for (var who : List.of(w.b, w.pm1, w.admin, w.superAdmin, w.lead1, w.pm2)) {
            String e = who.getEmail();
            assertStatus(403, () -> w.service.withdraw(e, id));
        }
        assertEquals("SUBMITTED", w.store.recs.get(id).state);   // nothing happened
        assertFalse(w.service.get(w.a.getEmail(), id).superseded());
    }

    @Test
    void anApprovedOrSentBackOrDraftReportCannotBeWithdrawn() {
        long id = filed(w.a, "2026-11-23");
        w.store.force(id, "APPROVED");
        assertTrue(rejection(() -> w.service.withdraw(w.a.getEmail(), id)).getReason().contains("approved"));
        w.store.force(id, "SENT_BACK");
        assertEquals("BAD_STATE", rejection(() -> w.service.withdraw(w.a.getEmail(), id)).getCode());
        long d = draft(w.a, "2026-11-24");
        assertEquals("BAD_STATE", rejection(() -> w.service.withdraw(w.a.getEmail(), d)).getCode());
        assertFalse(w.service.get(w.a.getEmail(), id).canWithdraw());
    }

    @Test
    void aReportDecidedWhileTheWithdrawWasInFlightIsA409AndStaysDecided() {
        long id = filed(w.a, "2026-11-23");
        w.store.force(id, "APPROVED");                       // the approver won the race: the version the service read is stale for this state
        assertEquals("BAD_STATE", rejection(() -> w.service.withdraw(w.a.getEmail(), id)).getCode());
        assertEquals("APPROVED", w.store.recs.get(id).state);
    }

    @Test
    void anEscalatedReportCanStillBeWithdrawnAndLeavesNoEscalationBehind() {
        long id = filed(w.a, "2026-11-23");
        w.store.escalate(id);
        w.service.withdraw(w.a.getEmail(), id);
        assertEquals("DRAFT", w.store.recs.get(id).state);
        assertNull(w.store.recs.get(id).escalatedAt);
    }

    @Test
    void aWithdrawOfAnUnknownReportIs404() {
        assertStatus(404, () -> w.service.withdraw(w.a.getEmail(), 9999L));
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

    /* ------------------------------------------------------------------ the sprint plan: an unplanned sprint number blocks the SUBMIT */

    private void plan(Long projectId, int... numbers) {
        java.util.List<DailyReportDtos.Sprint> sprints = new java.util.ArrayList<>();
        for (int n : numbers) sprints.add(new DailyReportDtos.Sprint(n, LocalDate.of(2026, 11, 2).plusDays((n - 3) * 28L), LocalDate.of(2026, 11, 2).plusDays((n - 3) * 28L + 25)));   // sprint 3 = 2 to 27 Nov, as DailyFixtures
        w.store.sprints.put(projectId, sprints);
    }

    private DailyReportBody withSprint(String sprint) {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-23");
        return new DailyReportBody(b.projectId(), sprint, b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(), b.status(), b.summary(),
                b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null);
    }

    @Test
    void aSprintNumberNotInThePlanRefusesTheSubmitWithThePlannedNumbers() {
        plan(10L, 3, 4);
        long id = w.service.create(w.a.getEmail(), withSprint("5")).id();
        StatusReportRejection r = rejection(() -> w.service.submit(w.a.getEmail(), id));
        assertEquals(409, r.getStatusCode().value());
        assertEquals(List.of("sprint_unknown"), ruleCodes(r));
        assertEquals("Sprint 5 has not been added to the sprint plan for P1 (planned: 3, 4). Please request your Project Manager to add it.", ((RuleIssue) r.getRules().get(0)).message());
        assertEquals("DRAFT", w.store.recs.get(id).state);
    }

    @Test
    void aDraftWithAnUnplannedNumberStillSaves_soItCanBeTypedFreely() {
        plan(10L, 3, 4);
        long id = w.service.create(w.a.getEmail(), withSprint("5")).id();
        w.service.update(w.a.getEmail(), id, withSprint("6").withExpected(0L));
        assertEquals("6", w.service.get(w.a.getEmail(), id).body().sprint());
    }

    @Test
    void aPlannedNumberSubmitsWhetherTypedAs3OrSprint3() {
        plan(10L, 3, 4);
        long a = w.service.create(w.a.getEmail(), withSprint("Sprint 3")).id();
        w.service.submit(w.a.getEmail(), a);
        assertEquals("SUBMITTED", w.store.recs.get(a).state);
    }

    @Test
    void sync755_aProjectWithNoPlanRefusesTheSubmitWithTheTicketMessage_whateverTheSprintNumber() {
        w.store.sprints.remove(10L);
        long id = w.service.create(w.a.getEmail(), withSprint("42")).id();      // a draft still saves
        StatusReportRejection r = rejection(() -> w.service.submit(w.a.getEmail(), id));
        assertEquals(409, r.getStatusCode().value());
        assertEquals(List.of("sprint_plan_missing"), ruleCodes(r));
        assertEquals("Sprint details have not been configured for this project. Please contact your Project Manager to configure the sprint details before submitting your daily status report.",
                ((RuleIssue) r.getRules().get(0)).message());
        assertEquals("DRAFT", w.store.recs.get(id).state);
        assertEquals(List.of("sprint_plan_missing"), w.service.rulesCheck(w.a.getEmail(), withSprint(null), id).issues().stream().map(RuleIssue::code).toList());
    }

    @Test
    void sync755_theSprintDatesAreTheManagersNeverThePocs_evenIfTheClientSendsOthers() {
        plan(10L, 3, 4);
        DailyReportBody b = withSprint("4");                                      // fixture carries sprint 3's dates; the plan says 30 Nov - 25 Dec
        long id = w.service.create(w.a.getEmail(), new DailyReportBody(b.projectId(), "4", "2026-01-01", "2026-01-05", "2026-11-24", b.preparedBy(), b.reviewedBy(),
                b.status(), b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null)).id();
        assertEquals("2026-11-30", w.service.get(w.a.getEmail(), id).body().sprintStart());
        assertEquals("2026-12-25", w.service.get(w.a.getEmail(), id).body().sprintEnd());
        w.service.update(w.a.getEmail(), id, new DailyReportBody(b.projectId(), "9", "2026-11-30", "2026-12-25", "2026-11-24", b.preparedBy(), b.reviewedBy(),
                b.status(), b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), 0L));
        assertNull(w.service.get(w.a.getEmail(), id).body().sprintStart(), "not a planned sprint: no dates");
        assertNull(w.service.get(w.a.getEmail(), id).body().sprintEnd());
    }

    @Test
    void sync755_aPlanAddedAfterTheDraftWasSavedFillsTheDatesAtSubmit() {
        w.store.sprints.remove(10L);
        long id = w.service.create(w.a.getEmail(), withSprint("3")).id();
        assertNull(w.service.get(w.a.getEmail(), id).body().sprintStart());
        plan(10L, 3);
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
        assertEquals("2026-11-02", w.service.get(w.a.getEmail(), id).body().sprintStart());
    }

    @Test
    void anotherProjectsPlanDoesNotMatter() {
        w.store.sprints.remove(10L);
        plan(20L, 7);                                   // P2 has a plan, P1 has none: P1 still cannot submit
        long id = w.service.create(w.a.getEmail(), withSprint("3")).id();
        assertEquals(List.of("sprint_plan_missing"), ruleCodes(rejection(() -> w.service.submit(w.a.getEmail(), id))));
    }

    @Test
    void theLiveRulesCheckReportsTheUnplannedSprintToo_evenBeforeADateIsTyped() {
        plan(10L, 3, 4);
        var check = w.service.rulesCheck(w.a.getEmail(), withSprint("5"), null);
        assertEquals(false, check.ok());
        assertEquals(List.of("sprint_unknown"), check.issues().stream().map(DailyReportRules.RuleIssue::code).toList());
        var noDate = w.service.rulesCheck(w.a.getEmail(), withSprint("5").withDate(null), null);
        assertEquals(List.of("sprint_unknown"), noDate.issues().stream().map(DailyReportRules.RuleIssue::code).toList());
        assertEquals(true, w.service.rulesCheck(w.a.getEmail(), withSprint("4"), null).ok());
        assertEquals(true, w.service.rulesCheck(w.a.getEmail(), withSprint("not a number"), null).ok(), "that is the validator's business");
        assertEquals(true, w.service.rulesCheck(w.a.getEmail(), withSprint(null), null).ok());
    }

    /* ------------------------------------------------------------------ SYNC-703: my status reports */

    private DailyReportDtos.ReportRow row(List<DailyReportDtos.ReportRow> rows, long id) {
        return rows.stream().filter(r -> r.id() == id).findFirst().orElseThrow();
    }

    @Test
    void aResubmissionAfterASendBackIsPublishedAsTheNextSubmission() {
        long id = filed(w.a, "2026-11-23");
        List<StatusReportNotice> first = w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
        assertEquals(1, first.get(first.size() - 1).submission(), "the first submit is submission 1");

        w.review.sendBack(w.lead1.getEmail(), id, (long) w.store.recs.get(id).version, "Add the failed ids");
        w.published.clear();
        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);

        List<StatusReportNotice> again = w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
        assertEquals(1, again.size());
        assertEquals(StatusReportNotice.Kind.SUBMITTED, again.get(0).kind());
        assertEquals(2, again.get(0).submission(), "the resubmission is version 2");
    }

    @Test
    void aRejectedReportCannotBeResubmittedUnchangedButCanOnceItIsEdited_SYNC923() {
        long id = filed(w.a, "2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) w.store.recs.get(id).version, "Add the failed ids");

        StatusReportRejection e = org.junit.jupiter.api.Assertions.assertThrows(StatusReportRejection.class, () -> w.service.submit(w.a.getEmail(), id));
        assertEquals("UNCHANGED_SINCE_REJECTION", e.getCode());
        assertEquals("SENT_BACK", w.store.recs.get(id).state, "still rejected: nothing was submitted");

        w.store.touchContent(id);
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    private List<StatusReportNotice> notices() {
        return w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
    }

    @Test
    void aReportThePmSentBackAfterEscalationGoesBackToTheTeamLeadFirst() {
        long id = filed(w.a, "2026-11-23");
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId, "first submit: the Team Lead");
        w.store.escalate(id);                                                      // 48 hours without a decision: the PM may decide
        w.review.sendBack(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version, "PM: add the failed ids");
        w.published.clear();

        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);                                      // the POC resubmits

        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId, "the Team Lead is the approver again");
        assertEquals(null, w.store.recs.get(id).escalatedAt, "a fresh clock: the escalation is cleared");
        StatusReportNotice n = notices().get(0);
        assertEquals(w.lead1.getId(), n.approverId(), "the notice names the Team Lead, so the Team Lead is told");
        assertEquals(2, n.submission());
    }

    @Test
    void aReportTheTeamLeadSentBackStillGoesBackToTheTeamLead() {
        long id = filed(w.a, "2026-11-23");
        w.review.sendBack(w.lead1.getEmail(), id, (long) w.store.recs.get(id).version, "TL: add the failed ids");
        w.published.clear();

        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);

        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);
        assertEquals(w.lead1.getId(), notices().get(0).approverId());
    }

    @Test
    void theListNamesEveryStageWhoMustDecideWhoDecidedAndTheFullRejectionComment() {
        long pending = filed(w.a, "2026-11-23");                       // submitted, waiting for the Team Lead
        long escalated = filed(w.a, "2026-11-24");
        long approved = filed(w.a, "2026-11-25");
        long rejected = filed(w.a, "2026-11-26");
        w.store.escalate(escalated);
        w.review.approve(w.lead1.getEmail(), approved, (long) w.store.recs.get(approved).version);
        String comment = "The test numbers do not add up.\nPlease re-check the Payments row and the defect count before sending it again. " + "x".repeat(600);
        w.review.sendBack(w.lead1.getEmail(), rejected, (long) w.store.recs.get(rejected).version, comment);

        var rows = w.service.list(w.a.getEmail(), null, null);
        assertEquals("PENDING_TL", row(rows, pending).stage());
        assertEquals(w.lead1.getFullName(), row(rows, pending).approverName());
        assertNull(row(rows, pending).decidedByName());
        assertEquals("ESCALATED_PM", row(rows, escalated).stage());
        assertEquals("APPROVED", row(rows, approved).stage());
        assertEquals(w.lead1.getFullName(), row(rows, approved).decidedByName());
        assertNull(row(rows, approved).approverName(), "a decided report has no pending approver");
        var r = row(rows, rejected);
        assertEquals("REJECTED", r.stage());
        assertEquals(w.lead1.getFullName(), r.decidedByName());
        assertEquals(comment.strip(), r.reviewComment(), "the whole comment, not a shortened one");
        assertTrue(r.editable(), "the POC can edit it and send it again");
    }

    @Test
    void aDraftHasStageDraftAndNothingElse() {
        long id = draft(w.a, "2026-11-23");
        var row = row(w.service.list(w.a.getEmail(), null, null), id);
        assertEquals("DRAFT", row.stage());
        assertNull(row.approverName());
        assertNull(row.decidedByName());
        assertNull(row.reviewComment());
        assertEquals("DRAFT", w.service.get(w.a.getEmail(), id).stage());
    }

    @Test
    void whenThePocIsTheTeamLeadTheReportIsPendingWithThePm() {
        w.setPoc(w.p1, w.lead1);
        w.allocate(w.p1, w.lead1);
        long id = w.service.create(w.lead1.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.lead1.getEmail(), id);
        var row = row(w.service.list(w.lead1.getEmail(), null, null), id);
        assertEquals("PENDING_PM", row.stage());
        assertEquals(w.pm1.getFullName(), row.approverName());
        assertEquals("PENDING_PM", w.service.get(w.lead1.getEmail(), id).stage());
        w.store.escalate(id);
        assertEquals("ESCALATED_PM", row(w.service.list(w.lead1.getEmail(), null, null), id).stage());
    }

    @Test
    void theSingleReportCarriesItsStageAndApproverToo() {
        long id = filed(w.a, "2026-11-23");
        var pendingReport = w.service.get(w.a.getEmail(), id);
        assertEquals("PENDING_TL", pendingReport.stage());
        assertEquals(w.lead1.getFullName(), pendingReport.approverName());
        w.store.escalate(id);
        assertEquals("ESCALATED_PM", w.service.get(w.a.getEmail(), id).stage());
        w.review.sendBack(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version, "Fix it");
        var back = w.service.get(w.a.getEmail(), id);
        assertEquals("REJECTED", back.stage());
        assertNull(back.approverName());
        assertEquals(w.pm1.getFullName(), back.decidedByName());
    }

    @Test
    void theCountersSplitWaitingForTheTeamLeadFromEscalated() {
        filed(w.a, "2026-11-23");
        long escalated = filed(w.a, "2026-11-24");
        long approved = filed(w.a, "2026-11-25");
        long rejected = filed(w.a, "2026-11-26");
        w.store.escalate(escalated);
        w.review.approve(w.lead1.getEmail(), approved, (long) w.store.recs.get(approved).version);
        w.review.sendBack(w.lead1.getEmail(), rejected, (long) w.store.recs.get(rejected).version, "Not good");
        var counts = w.service.board(w.a.getEmail(), null).counts();
        assertEquals(1, counts.get("SUBMITTED"));
        assertEquals(1, counts.get("ESCALATED"));
        assertEquals(1, counts.get("APPROVED"));
        assertEquals(1, counts.get("SENT_BACK"));
        assertEquals(0, counts.get("DRAFT"));
    }

    @Test
    void theCalendarShowsAnEscalatedDayAsItsOwnStatus() {
        long first = filed(w.a, "2026-11-23");
        long second = filed(w.a, "2026-11-24");
        w.store.escalate(second);
        var days = w.service.board(w.a.getEmail(), null).projects().get(0).days();
        assertEquals("submitted", days.stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 23))).findFirst().orElseThrow().status());
        assertEquals("escalated", days.stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 24))).findFirst().orElseThrow().status());
        assertNotNull(first);
    }

    /* ------------------------------------------------------------------ SYNC-699: the Excel download */

    @Test
    void theExcelIsPrivateWhileADraftAndOpenToTheReviewersOnceSubmitted() throws Exception {
        long id = draft(w.a, "2026-11-23");
        var own = w.service.excel(w.a.getEmail(), id);
        assertEquals("Daily-Report-P1-23-11-2026.xlsx", own.filename());
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(own.bytes()))) {
            assertEquals(DailyReportExcel.SHEET_NAME, wb.getSheetAt(0).getSheetName());
        }
        for (AppUser no : new AppUser[]{w.lead1, w.pm1, w.admin, w.superAdmin}) assertStatus(404, () -> w.service.excel(no.getEmail(), id));
        for (AppUser out : new AppUser[]{w.b, w.pm2, w.lead2}) assertStatus(403, () -> w.service.excel(out.getEmail(), id));
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L));
        w.service.submit(w.a.getEmail(), id);
        for (AppUser ok : new AppUser[]{w.a, w.lead1, w.pm1, w.admin, w.superAdmin}) assertNotNull(w.service.excel(ok.getEmail(), id).bytes(), ok.getFullName());
        for (AppUser out : new AppUser[]{w.b, w.pm2, w.lead2}) assertStatus(403, () -> w.service.excel(out.getEmail(), id));
        assertStatus(404, () -> w.service.excel(w.a.getEmail(), 424242));
    }

    @Test
    void theExcelFileNameIsSafeWhateverTheProjectIsCalled() {
        assertEquals("Daily-Report-Alpha-Platform-24-11-2026.xlsx", StatusReportService.excelFilename("Alpha Platform", "2026-11-24", 5));
        assertEquals("Daily-Report-A-B-24-11-2026.xlsx", StatusReportService.excelFilename("../A\"; B\r\n", "2026-11-24", 5));
        assertEquals("Daily-Report-Project-report-5.xlsx", StatusReportService.excelFilename("   ", null, 5));
        assertEquals("Daily-Report-X-report-5.xlsx", StatusReportService.excelFilename("X", "not a date", 5));
        assertTrue(StatusReportService.excelFilename("x".repeat(300), "2026-11-24", 5).length() < 80);
    }

    /* ------------------------------------------------------------------ SYNC-700: drafts are private */

    @Test
    void aDraftIsInvisibleToTheTeamLeadPmAndAdmins_evenByItsId_andOnlyTheOwnerEditsOrDeletesIt() {
        long id = draft(w.a, "2026-11-23");
        assertEquals("DRAFT", w.service.get(w.a.getEmail(), id).state());                     // the owner reads it
        for (AppUser no : new AppUser[]{w.lead1, w.pm1, w.admin, w.superAdmin}) {
            assertStatus(404, () -> w.service.get(no.getEmail(), id));                       // it does not exist to them
        }
        assertStatus(404, () -> w.service.get(w.lead1.getEmail(), 424242));                    // exactly the answer for a report that is not there
        assertStatus(403, () -> w.service.update(w.lead1.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L)));
        assertStatus(403, () -> w.service.delete(w.pm1.getEmail(), id));
        assertStatus(403, () -> w.service.submit(w.admin.getEmail(), id));
        assertStatus(403, () -> w.service.copy(w.lead1.getEmail(), id).id());                   // only the filing POC copies, and that is checked first
        // submitted, the same people can read it
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected(0L));
        w.service.submit(w.a.getEmail(), id);
        for (AppUser ok : new AppUser[]{w.lead1, w.pm1, w.admin, w.superAdmin}) assertEquals("SUBMITTED", w.service.get(ok.getEmail(), id).state(), ok.getFullName());
    }

    @Test
    void aDraftIsNeverInAnotherPeoplesListOrQueue() {
        draft(w.a, "2026-11-23");
        assertEquals(1, w.service.list(w.a.getEmail(), null, null).size());
        assertEquals(List.of(), w.service.list(w.lead1.getEmail(), 10L, null));   // the Team Lead's own list never holds the POC's draft
        assertEquals(List.of(), w.review.queue(w.admin.getEmail(), null, null, null));
        assertEquals(List.of(), w.review.queue(w.lead1.getEmail(), null, null, null));
        assertEquals(List.of(), w.review.queue(w.pm1.getEmail(), null, null, null));
    }

    /* ------------------------------------------------------------------ SYNC-698: Prepared by / Reviewed by / sprint plan */

    @Test
    void preparedByIsThePocAndReviewedByTheTeamLead_whateverTheClientSends() {
        DailyReportBody forged = DailyFixtures.valid(10L, "2026-11-23").withPeople("Somebody Else", "Another Person");
        long id = w.service.create(w.a.getEmail(), forged).id();
        DailyReportBody stored = w.service.get(w.a.getEmail(), id).body();
        assertEquals(w.a.getFullName(), stored.preparedBy());
        assertEquals(w.lead1.getFullName(), stored.reviewedBy());
        // an edit that tries to change them is ignored too
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withPeople("X", "Y").withExpected(0L));
        DailyReportBody edited = w.service.get(w.a.getEmail(), id).body();
        assertEquals(w.a.getFullName(), edited.preparedBy());
        assertEquals(w.lead1.getFullName(), edited.reviewedBy());
        // even a draft with nothing filled in carries them
        StatusReportWorld other = new StatusReportWorld().withPocA();
        long empty = other.service.create(other.a.getEmail(), DailyFixtures.draftOnly(10L, "2026-11-23")).id();
        assertEquals(other.a.getFullName(), other.service.get(other.a.getEmail(), empty).body().preparedBy());
        assertEquals(other.lead1.getFullName(), other.service.get(other.a.getEmail(), empty).body().reviewedBy());
    }

    @Test
    void whenThePocIsTheTeamLeadReviewedByIsThePm() {
        w.setPoc(w.p1, w.lead1);
        w.allocate(w.p1, w.lead1);
        long id = w.service.create(w.lead1.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        DailyReportBody stored = w.service.get(w.lead1.getEmail(), id).body();
        assertEquals(w.lead1.getFullName(), stored.preparedBy());
        assertEquals(w.pm1.getFullName(), stored.reviewedBy());
    }

    @Test
    void submitSetsBothNamesAgainFromTheApproverItFixes_soATeamLeadChangeAfterSavingIsReflected() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        assertEquals(w.lead1.getFullName(), w.service.get(w.a.getEmail(), id).body().reviewedBy());
        w.p1.setLead(w.lead2);                                   // the project gets a new Team Lead before the POC submits
        w.service.submit(w.a.getEmail(), id);
        assertEquals(w.lead2.getId(), w.store.recs.get(id).approverId);
        assertEquals(w.lead2.getFullName(), w.service.get(w.a.getEmail(), id).body().reviewedBy());
        assertEquals("SUBMITTED", w.store.recs.get(id).state);
    }

    @Test
    void aProjectWithNobodyToReviewItRefusesTheSubmitWithNoApprover() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.p1.setLead(null);
        w.pm1.setStatus(AppUser.Status.INACTIVE);
        assertEquals("NO_APPROVER", rejection(() -> w.service.submit(w.a.getEmail(), id)).getCode());
        assertEquals("DRAFT", w.store.recs.get(id).state);
    }

    @Test
    void theContextGivesBothNamesAndTheSprintPlanToTheFilingPocOnly() {
        w.store.sprints.put(10L, List.of(new DailyReportDtos.Sprint(3, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 27)),
                new DailyReportDtos.Sprint(4, LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 11))));
        var ctx = w.service.context(w.a.getEmail(), 10L);
        assertEquals(10L, ctx.projectId());
        assertEquals("P1", ctx.projectName());
        assertEquals(w.a.getFullName(), ctx.preparedBy());
        assertEquals(w.lead1.getFullName(), ctx.reviewedBy());
        assertEquals(List.of(3, 4), ctx.sprints().stream().map(DailyReportDtos.Sprint::number).toList());
        assertEquals(LocalDate.of(2026, 11, 2), ctx.sprints().get(0).startDate());
        // a project with no plan answers an empty list
        w.store.sprints.remove(20L);
        w.setPoc(w.p2, w.b);
        w.allocate(w.p2, w.b);
        assertEquals(List.of(), w.service.context(w.b.getEmail(), 20L).sprints());
        // nobody else, and not for another project or an unknown one, with one and the same answer
        for (AppUser no : new AppUser[]{w.b, w.pm1, w.lead1, w.admin, w.superAdmin}) assertStatus(403, () -> w.service.context(no.getEmail(), 10L));
        assertStatus(403, () -> w.service.context(w.a.getEmail(), 20L));
        assertStatus(403, () -> w.service.context(w.a.getEmail(), 999L));
        assertStatus(422, () -> w.service.context(w.a.getEmail(), null));
    }
}
