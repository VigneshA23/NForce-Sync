package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.ListResponse;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Options;
import com.nforceone.sync.statusreport.views.ScopedStatusReportRepository;
import com.nforceone.sync.statusreport.views.ScopedStatusReportRepository.Stored;
import com.nforceone.sync.statusreport.views.ScopedStatusReportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Team Lead / PM "Status Reports" list: the SCOPE (own projects only, 403 for anything else) and the per-row {@code canDecide}.
 * The SQL (drafts excluded, buckets, filters) is the repository's own concern; here the repository is a mock so the scope that reaches it can be asserted.
 */
class ScopedStatusReportServiceTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();
    ScopedStatusReportRepository repo = mock(ScopedStatusReportRepository.class);
    ScopedStatusReportService service = new ScopedStatusReportService(w.users, w.projects, w.leads, w.store, w.policy, repo);

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static Stored row(long id, long projectId, String bucket, Long approverId, boolean escalated, long pocId) {
        return new Stored(id, projectId, "P", pocId, "Emp", LocalDate.of(2026, 11, 24), bucket, Instant.parse("2026-11-24T10:00:00Z"),
                null, null, null, null, approverId, escalated);
    }

    private void repoReturns(Stored... rows) {
        when(repo.list(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(rows));
        when(repo.counts(any(), any(), any())).thenReturn(Map.of());
        when(repo.options(any(), any())).thenReturn(new Options(List.of(), List.of()));
    }

    @SuppressWarnings("unchecked")
    private Set<Long> scopeSentToRepo() {
        ArgumentCaptor<Collection<Long>> c = ArgumentCaptor.forClass(Collection.class);
        verify(repo).list(c.capture(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
        return Set.copyOf(c.getValue());
    }

    private Long approverSentToRepo() {
        ArgumentCaptor<Long> c = ArgumentCaptor.forClass(Long.class);
        verify(repo).list(any(), c.capture(), any(), org.mockito.ArgumentMatchers.anyInt());
        return c.getValue();
    }

    /* ------------------------------------------------------------------------------------------------ SYNC-773 */

    @Test
    void aReplacedTeamLeadStillLeadingAnotherProjectKeepsOnlyTheirOwnRoutedReports_SYNC886() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), id);               // routed to lead1
        w.p1.setLead(w.lead2);                              // only P1 moves; lead1 still leads P3, P4, P6
        repoReturns();

        service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null));
        assertEquals(Set.of(30L, 40L, 60L), scopeSentToRepo());   // P1 is out of scope; the approver grant below keeps only the reports routed to lead1
        assertEquals(w.lead1.getId(), approverSentToRepo());
    }

    @Test
    void aReplacedTeamLeadStillGetsTheReportsWaitingOnThemAndTheirProject() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), id);               // routed to lead1
        w.p1.setLead(w.lead2);                              // the User Admin changes P1's Team Lead
        w.p3.setLead(w.lead2); w.p4.setLead(w.lead2); w.p6.setLead(w.lead2);   // lead1 now leads nothing
        repoReturns();

        service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null));   // no longer a 403
        assertEquals(Set.of(), scopeSentToRepo());                  // no project of their own; the approver grant below keeps only the reports routed to them ...
        assertEquals(w.lead1.getId(), approverSentToRepo());
    }

    @Test
    void theApproverGrantIsAskedForOnlyWhenSomethingIsWaitingOnThem() {
        repoReturns();
        service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null));
        assertEquals(null, approverSentToRepo());
    }

    @Test
    void aReplacedTeamLeadMayFilterByTheProjectTheirReportIsOn_butNotByAnother() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), id);
        w.p1.setLead(w.lead2); w.p3.setLead(w.lead2); w.p4.setLead(w.lead2); w.p6.setLead(w.lead2);
        repoReturns();
        service.list(w.lead1.getEmail(), "tl", new Filters(10L, null, null, null, null));
        assertStatus(403, () -> service.list(w.lead1.getEmail(), "tl", new Filters(30L, null, null, null, null)));
    }

    @Test
    void bothTheNewAndThePreviousTeamLeadCanDecideAPendingReport_thePmWaitsForEscalation() {
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")).id();
        w.service.submit(w.a.getEmail(), id);
        w.p1.setLead(w.lead2);
        repoReturns(row(1, 10, "PENDING_TL", w.lead1.getId(), false, w.a.getId()));
        assertTrue(service.list(w.lead2.getEmail(), "tl", new Filters(null, null, null, null, null)).rows().get(0).canDecide());   // SYNC-773: both TLs
        assertFalse(service.list(w.pm1.getEmail(), "pm", new Filters(null, null, null, null, null)).rows().get(0).canDecide());
        assertTrue(service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null)).rows().get(0).canDecide());
    }

    /* ------------------------------------------------------------------------------------------------ scope */

    @Test
    void aTeamLeadIsScopedToTheProjectsTheyLeadAndNothingElse() {
        repoReturns();
        service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null));
        assertEquals(Set.of(10L, 30L, 40L, 60L), scopeSentToRepo());   // lead1 leads P1, P3, P4, P6, not P2
    }

    @Test
    void aPmIsScopedToTheProjectsTheyManage() {
        repoReturns();
        service.list(w.pm2.getEmail(), "pm", new Filters(null, null, null, null, null));
        assertEquals(Set.of(20L), scopeSentToRepo());
    }

    @Test
    void anotherProjectsIdIsA403AndTheDatabaseIsNeverAsked() {
        assertStatus(403, () -> service.list(w.lead1.getEmail(), "tl", new Filters(20L, null, null, null, null)));
        assertStatus(403, () -> service.list(w.pm1.getEmail(), "pm", new Filters(20L, null, null, null, null)));
        verify(repo, never()).list(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void someoneWhoLeadsOrManagesNothingIsRefused() {
        assertStatus(403, () -> service.list(w.a.getEmail(), "tl", new Filters(null, null, null, null, null)));
        assertStatus(403, () -> service.list(w.a.getEmail(), "pm", new Filters(null, null, null, null, null)));
        assertStatus(403, () -> service.list(w.pm1.getEmail(), "tl", new Filters(null, null, null, null, null)));   // a PM who leads no project
        assertStatus(403, () -> service.list(w.lead1.getEmail(), "pm", new Filters(null, null, null, null, null))); // a lead who manages none
        assertStatus(403, () -> service.list(w.admin.getEmail(), "tl", new Filters(null, null, null, null, null)));
        assertStatus(403, () -> service.list(w.admin.getEmail(), "pm", new Filters(null, null, null, null, null)));
        assertStatus(403, () -> service.list("nobody@example.test", "tl", new Filters(null, null, null, null, null)));
    }

    @Test
    void badInputIsA422() {
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "admin", new Filters(null, null, null, null, null)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, "DRAFT", null, null)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, "24-11-2026", null)));
        assertStatus(422, () -> service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, "2026-11-30", "2026-11-01")));
    }

    /* ------------------------------------------------------------------------------------------------ canDecide */

    @Test
    void reviewIsOfferedOnlyToTheViewerWhoCanDecideAndOnlyWhileTheReportIsPending() {
        repoReturns(
                row(1, 10, "PENDING_TL", w.lead1.getId(), false, w.a.getId()),
                row(2, 10, "APPROVED", w.lead1.getId(), false, w.a.getId()),
                row(3, 10, "ESCALATED", w.lead1.getId(), true, w.a.getId()));

        ListResponse asLead = service.list(w.lead1.getEmail(), "tl", new Filters(null, null, null, null, null));
        assertEquals(List.of(true, false, true), asLead.rows().stream().map(r -> r.canDecide()).toList());
    }

    @Test
    void theProjectPmMayReviewOnlyOnceTheReportHasEscalated() {
        repoReturns(
                row(1, 10, "PENDING_TL", w.lead1.getId(), false, w.a.getId()),
                row(3, 10, "ESCALATED", w.lead1.getId(), true, w.a.getId()));

        ListResponse asPm = service.list(w.pm1.getEmail(), "pm", new Filters(null, null, null, null, null));
        assertFalse(asPm.rows().get(0).canDecide());
        assertTrue(asPm.rows().get(1).canDecide());
    }
}
