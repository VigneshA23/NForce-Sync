package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The 48-hour job: who is escalated, who is skipped (and noted once), and that a run is idempotent. */
class StatusReportEscalationSchedulerTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();
    StatusReportEscalationScheduler scheduler = new StatusReportEscalationScheduler(w.store, w.projects, w.clock, w.publisher);

    private long submittedHoursAgo(AppUser poc, String date, long hours) {
        long id = w.service.create(poc.getEmail(), DailyFixtures.valid(10L, date)).id();
        w.service.submit(poc.getEmail(), id);
        w.store.submittedAt(id, w.clock.instant().minus(hours, ChronoUnit.HOURS));
        return id;
    }

    private List<StatusReportNotice> notices() {
        return w.published.stream().filter(StatusReportNotice.class::isInstance).map(StatusReportNotice.class::cast).toList();
    }

    @Test
    void aReportWaitingLongerThanTheLimitIsEscalatedToThePmOnce_andOneWithinTheLimitIsNot() {
        long late = submittedHoursAgo(w.a, "2026-11-23", 49);
        long fresh = submittedHoursAgo(w.a, "2026-11-24", 47);
        w.published.clear();

        assertEquals(1, scheduler.escalateStale());
        assertNotNull(w.store.recs.get(late).escalatedAt);
        assertNull(w.store.recs.get(fresh).escalatedAt);
        assertTrue(w.store.events.stream().anyMatch(e -> e.startsWith("ESCALATE:10:" + late + ":" + w.pm1.getId() + ":system:")));
        assertEquals(1, notices().size());
        StatusReportNotice n = notices().get(0);
        assertEquals(StatusReportNotice.Kind.ESCALATED, n.kind());
        assertEquals(late, n.reportId());
        assertEquals(w.lead1.getId(), n.approverId());
        assertEquals(48, n.hoursWaiting(), "the message says how long it waited");

        assertEquals(0, scheduler.escalateStale());                 // idempotent: already escalated
        assertEquals(1, notices().size());
    }

    @Test
    void onceEscalatedThePmMayDecideItAndAnAdminStillMayNot() {
        long id = submittedHoursAgo(w.a, "2026-11-23", 50);
        assertThrows(ResponseStatusException.class, () -> w.review.approve(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version));
        scheduler.escalateStale();
        assertThrows(ResponseStatusException.class, () -> w.review.approve(w.admin.getEmail(), id, (long) w.store.recs.get(id).version));
        w.review.approve(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version);   // the version is unchanged by escalation
        assertEquals("APPROVED", w.store.recs.get(id).state);
    }

    @Test
    void theLimitComesFromTheStatusReportSetting() {
        w.store.slaHours = 24;
        long id = submittedHoursAgo(w.a, "2026-11-23", 25);
        assertEquals(1, scheduler.escalateStale());
        assertNotNull(w.store.recs.get(id).escalatedAt);
    }

    @Test
    void aDecidedOrDraftOrSupersededReportIsNeverEscalated() {
        long approved = submittedHoursAgo(w.a, "2026-11-23", 60);
        w.review.approve(w.lead1.getEmail(), approved, (long) w.store.recs.get(approved).version);
        long draft = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id();
        w.store.submittedAt(draft, w.clock.instant().minus(90, ChronoUnit.HOURS));
        assertEquals(0, scheduler.escalateStale());
        assertNull(w.store.recs.get(approved).escalatedAt);
        assertNull(w.store.recs.get(draft).escalatedAt);
    }

    @Test
    void aReportAlreadyWithThePmBecauseThePocIsTheTeamLeadIsNotEscalated() {
        w.setPoc(w.p1, w.lead1);
        w.allocate(w.p1, w.lead1);
        long id = submittedHoursAgo(w.lead1, "2026-11-23", 72);
        assertEquals(w.pm1.getId(), w.store.recs.get(id).approverId);
        w.published.clear();
        assertEquals(0, scheduler.escalateStale());
        assertNull(w.store.recs.get(id).escalatedAt);
        assertEquals(List.of(), notices());
    }

    @Test
    void withoutAnActivePmTheReportIsSkippedWithOneNoteNotOnePerRun() {
        long id = submittedHoursAgo(w.a, "2026-11-23", 72);
        w.p1.setPm(null);
        w.published.clear();
        assertEquals(0, scheduler.escalateStale());
        assertEquals(0, scheduler.escalateStale());
        assertEquals(1, w.store.events.stream().filter(e -> e.startsWith("ESCALATION_SKIPPED_NO_PM:10:" + id + ":")).count());
        assertNull(w.store.recs.get(id).escalatedAt);
        assertEquals(List.of(), notices());
        w.p1.setPm(w.pm1);
        w.pm1.setStatus(AppUser.Status.INACTIVE);                   // an inactive PM is the same as none
        assertEquals(0, scheduler.escalateStale());
        assertEquals(1, w.store.events.stream().filter(e -> e.startsWith("ESCALATION_SKIPPED_NO_PM:10:" + id + ":")).count());
    }

    @Test
    void aPmWhoOwnsTheReportIsNotAskedToDecideIt() {
        w.setPoc(w.p1, w.pm1);
        w.allocate(w.p1, w.pm1);
        long id = submittedHoursAgo(w.pm1, "2026-11-23", 72);
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);   // the TL still decides a PM's own report
        assertEquals(0, scheduler.escalateStale());
        assertEquals(0, scheduler.escalateStale());
        assertEquals(1, w.store.events.stream().filter(e -> e.startsWith("ESCALATION_SKIPPED_PM_IS_OWNER:10:" + id + ":")).count());
        assertFalse(w.store.recs.get(id).escalatedAt != null);
    }

    @Test
    void aResubmitRestartsTheClock() {
        long id = submittedHoursAgo(w.a, "2026-11-23", 60);
        scheduler.escalateStale();
        w.review.sendBack(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version, "Fix it");
        w.service.update(w.a.getEmail(), id, DailyFixtures.valid(10L, "2026-11-23").withExpected((long) w.store.recs.get(id).version));
        w.store.touchContent(id);                                                  // SYNC-923: a rejected report must be edited before it is resubmitted
        w.service.submit(w.a.getEmail(), id);
        w.store.submittedAt(id, w.clock.instant().minus(1, ChronoUnit.HOURS));
        assertNull(w.store.recs.get(id).escalatedAt);
        assertEquals(0, scheduler.escalateStale());                 // only one hour since the resubmit
    }

    @Test
    void aWeeklyReportFollowsTheSameFlow_teamLeadFirst_escalatedToThePmAfterTheLimit_andAfterThePmRejectsItGoesBackToTheTeamLeadWithAFreshClock() {
        w.at(WeeklyReportServiceTest.FRI_27_NOV);
        scheduler = new StatusReportEscalationScheduler(w.store, w.projects, w.clock, w.publisher);   // w.at replaces the clock
        long id = w.weekly.create(w.a.getEmail(), WeeklyReportServiceTest.week(10L, "2026-11-23", "The week")).id();
        w.weekly.submit(w.a.getEmail(), id);
        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);              // the Team Lead first
        w.store.submittedAt(id, w.clock.instant().minus(49, ChronoUnit.HOURS));
        w.published.clear();

        assertEquals(1, scheduler.escalateStale());
        assertNotNull(w.store.recs.get(id).escalatedAt);
        StatusReportNotice n = notices().get(0);
        assertEquals(StatusReportNotice.Kind.ESCALATED, n.kind());
        assertTrue(n.weekly(), "the escalation notice says weekly");

        // the PM rejects it after the escalation; the POC fixes and resubmits
        w.review.sendBack(w.pm1.getEmail(), id, (long) w.store.recs.get(id).version, "Add the risks");
        w.weekly.update(w.a.getEmail(), id, WeeklyReportServiceTest.week(10L, "2026-11-23", "The week, with risks").withExpected((long) w.store.recs.get(id).version));
        w.published.clear();
        w.weekly.submit(w.a.getEmail(), id);
        w.store.submittedAt(id, w.clock.instant().minus(1, ChronoUnit.HOURS));       // the real store stamps NOW() on every submit

        assertEquals(w.lead1.getId(), w.store.recs.get(id).approverId);              // back to the Team Lead, not the PM
        assertNull(w.store.recs.get(id).escalatedAt);                                // a fresh count
        assertEquals(0, scheduler.escalateStale());
        assertEquals(java.util.Set.of(w.lead1.getId()), notices().stream().map(StatusReportNotice::approverId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, notices().get(0).submission(), "it is the first resubmission");
        w.store.submittedAt(id, w.clock.instant().minus(49, ChronoUnit.HOURS));
        assertEquals(1, scheduler.escalateStale());                                  // and it can escalate again, once the new 48 hours have passed
    }
}
