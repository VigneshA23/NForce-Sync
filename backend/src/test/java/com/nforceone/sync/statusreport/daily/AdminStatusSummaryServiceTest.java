package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingProject;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingToday;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Summary;
import com.nforceone.sync.statusreport.admin.AdminStatusReportRepository;
import com.nforceone.sync.statusreport.admin.AdminStatusSummaryService;
import com.nforceone.sync.statusreport.admin.BusinessDayBounds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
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
 * The Daily "Status summary" tiles: what each count is built from, and which projects are "missing today". The SQL itself is pinned
 * in AdminStatusReportRepositorySqlTest (parity of the count and the list) and, against a real database, in StatusReportDbTest.
 * Same package as the other Status Report service tests so it can use {@link StatusReportWorld}.
 */
class AdminStatusSummaryServiceTest {

    StatusReportWorld w;                                   // today = Thursday 26 Nov 2026, 10:30 IST
    AdminStatusReportRepository repo = mock(AdminStatusReportRepository.class);
    AdminStatusSummaryService svc;

    @BeforeEach
    void setUp() {
        w = new StatusReportWorld();
        svc = build();
    }

    private AdminStatusSummaryService build() {
        return new AdminStatusSummaryService(repo, w.store, w.projects, w.users, w.holidays, new ReportingWindow(""), w.validity, w.clock);
    }

    private static MissingProject cand(Project p, AppUser poc) {
        return new MissingProject(p.getId(), p.getName(), poc.getId(), poc.getFullName(), "Tara TL", "Pat PM");
    }

    private void filed(long... projectIds) {
        Set<Long> ids = new LinkedHashSet<>();
        for (long id : projectIds) ids.add(id);
        when(repo.projectIdsWithFiledDailyOn(LocalDate.of(2026, 11, 26))).thenReturn(ids);
    }

    /* ----------------------------------------------------------------------------------------------- the counts */

    @Test
    void eachTileIsBuiltFromTheRightQueryAndTheSameFiltersAsTheList() {
        when(repo.countSubmittedToday(any(), any())).thenReturn(4);
        when(repo.counts(any(), any())).thenReturn(Map.of("PENDING_TL", 1, "PENDING_PM", 1, "ESCALATED", 0, "APPROVED", 3, "REJECTED", 1));
        when(repo.missingCandidates(any())).thenReturn(List.of());
        filed();

        Filters asked = new Filters(7L, 3L, 4L, 5L, "APPROVED", "2026-11-01", "2026-11-25", "alpha");   // the page's filters (state is ignored)
        Summary s = svc.summary("daily", asked);

        assertEquals(4, s.submittedToday());
        assertEquals(2, s.pending());
        assertEquals(3, s.approved());
        assertEquals(1, s.rejected());
        assertEquals(0, s.escalated());
        assertEquals(1, s.pendingWithTl());
        assertEquals(1, s.pendingWithPm());
        assertEquals(0, s.missingToday());
        assertTrue(s.workingDay());
        assertEquals("Asia/Kolkata", s.zone());
        assertEquals(w.clock.instant(), s.asOf());

        // Pending / Approved / Rejected: the list's own grouped counts with the SAME filters and the date range, no "submitted today"
        ArgumentCaptor<Filters> counted = ArgumentCaptor.forClass(Filters.class);
        verify(repo).counts(org.mockito.ArgumentMatchers.eq("DAILY"), counted.capture());
        assertEquals(7L, counted.getValue().project());
        assertEquals(3L, counted.getValue().poc());
        assertEquals(4L, counted.getValue().tl());
        assertEquals(5L, counted.getValue().pm());
        assertEquals("alpha", counted.getValue().q());
        assertEquals("2026-11-01", counted.getValue().from());
        assertEquals("2026-11-25", counted.getValue().to());
        assertFalse(counted.getValue().isSubmittedToday());

        // Submitted today: honours the other filters, IGNORES the date range, and carries today's IST day bounds
        ArgumentCaptor<Filters> submitted = ArgumentCaptor.forClass(Filters.class);
        verify(repo).countSubmittedToday(org.mockito.ArgumentMatchers.eq("DAILY"), submitted.capture());
        Filters sf = submitted.getValue();
        assertTrue(sf.isSubmittedToday());
        assertEquals(7L, sf.project());
        assertEquals(3L, sf.poc());
        assertEquals(null, sf.from());
        assertEquals(null, sf.to());
        BusinessDayBounds today = BusinessDayBounds.of(LocalDate.of(2026, 11, 26), w.clock.zone());
        assertEquals(today.start(), sf.todayStart());
        assertEquals(today.end(), sf.todayEnd());
        assertEquals(Instant.parse("2026-11-25T18:30:00Z"), sf.todayStart());                        // midnight IST, not midnight UTC
    }

    @Test
    void thePendingTilesNeverOverlapAndPendingIsTheirSum() {
        when(repo.counts(any(), any())).thenReturn(Map.of("PENDING_TL", 4, "PENDING_PM", 3, "ESCALATED", 2, "APPROVED", 7, "REJECTED", 1));
        when(repo.missingCandidates(any())).thenReturn(List.of());
        filed();
        Summary s = svc.summary("daily", null);
        assertEquals(4, s.pendingWithTl());
        assertEquals(3, s.pendingWithPm());
        assertEquals(2, s.escalated());
        assertEquals(9, s.pending());                   // with the TL + with the PM + escalated: each submitted report counted once
        assertEquals(7, s.approved());
        assertEquals(1, s.rejected());
    }

    @Test
    void anEmptyCountsMapGivesZeroesNotAFailure() {
        when(repo.counts(any(), any())).thenReturn(Map.of());
        when(repo.missingCandidates(any())).thenReturn(List.of());
        filed();
        Summary s = svc.summary("daily", null);
        assertEquals(0, s.pending() + s.pendingWithTl() + s.pendingWithPm() + s.escalated() + s.approved() + s.rejected());
    }

    @Test
    void theSummaryIsDailyOnlyAndWeeklyIs400() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> svc.summary("weekly", null));
        assertEquals(400, e.getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> svc.missingToday("weekly", null));
        assertEquals(0, org.mockito.Mockito.mockingDetails(repo).getInvocations().size());          // nothing was even counted
    }

    @Test
    void badDatesAreRefusedLikeTheList() {
        assertThrows(ResponseStatusException.class, () -> svc.summary("daily", new Filters(null, null, null, null, null, "31-12-2026", null, null)));
    }

    /* ------------------------------------------------------------------------------------------ missing today */

    private AppUser pocFor(Project p, AppUser who, boolean allocated) {
        w.setPoc(p, who);
        if (allocated) w.allocate(p, who);
        return who;
    }

    @Test
    void missingTodayIncludesAnOwingProjectWithAValidPocAndNoSubmittedReportAndADraftOnlyProject() {
        pocFor(w.p1, w.a, true);        // owes today, nothing filed: missing
        pocFor(w.p3, w.b, true);        // only a DRAFT exists (it is not in the filed set): missing
        when(repo.missingCandidates(any())).thenReturn(List.of(cand(w.p1, w.a), cand(w.p3, w.b)));
        filed();

        MissingToday m = svc.missingToday("daily", null);
        assertTrue(m.workingDay());
        assertEquals(List.of(10L, 30L), m.projects().stream().map(MissingProject::projectId).toList());
        assertEquals("Emp A", m.projects().get(0).pocName());
        assertEquals("Tara TL", m.projects().get(0).tlName());
        assertEquals("Pat PM", m.projects().get(0).pmName());
        assertEquals(m.projects().size(), svc.summary("daily", null).missingToday());             // the tile count IS the list size
    }

    @Test
    void aProjectThatAlreadyHasASubmittedApprovedOrSentBackReportForTodayIsNotMissing() {
        pocFor(w.p1, w.a, true);
        pocFor(w.p3, w.b, true);
        pocFor(w.p2, w.a, true);
        when(repo.missingCandidates(any())).thenReturn(List.of(cand(w.p1, w.a), cand(w.p2, w.a), cand(w.p3, w.b)));
        filed(10L, 20L);                                // 10 submitted or approved, 20 SENT BACK (the repository set holds all three states)
        assertEquals(List.of(30L), svc.missingToday("daily", null).projects().stream().map(MissingProject::projectId).toList());
    }

    @Test
    void missingTodayExcludesExcusedProjectsProjectsNotYetStartedAndProjectsWithoutAValidPoc() {
        pocFor(w.p1, w.a, true);                         // control: missing
        pocFor(w.p2, w.a, true);                         // excused today
        w.store.excuse(20, LocalDate.of(2026, 11, 26));
        pocFor(w.p3, w.b, true);                         // starts tomorrow
        w.p3.setStartDate(LocalDate.of(2026, 11, 27));
        pocFor(w.p4, w.b, false);                        // POC set but NOT allocated today: no valid POC
        pocFor(w.p6, w.a, true);                         // On Hold: nobody files
        w.p6.setStatus(Project.Status.ON_HOLD);
        when(repo.missingCandidates(any())).thenReturn(List.of(cand(w.p1, w.a), cand(w.p2, w.a), cand(w.p3, w.b), cand(w.p4, w.b), cand(w.p6, w.a)));
        filed();
        assertEquals(List.of(10L), svc.missingToday("daily", null).projects().stream().map(MissingProject::projectId).toList());
    }

    @Test
    void aPocWhoIsInactiveOrDeletedMeansNoValidPoc() {
        pocFor(w.p1, w.a, true);
        pocFor(w.p2, w.b, true);
        w.a.setStatus(AppUser.Status.INACTIVE);
        w.b.setDeletedAt(java.time.OffsetDateTime.now());
        when(repo.missingCandidates(any())).thenReturn(List.of(cand(w.p1, w.a), cand(w.p2, w.b)));
        filed();
        assertTrue(svc.missingToday("daily", null).projects().isEmpty());
    }

    @Test
    void aWeekendOrACompanyHolidayOwesNothingAndSaysSo() {
        pocFor(w.p1, w.a, true);
        when(repo.missingCandidates(any())).thenReturn(List.of(cand(w.p1, w.a)));
        filed();
        // Saturday 28 Nov 2026
        w.at(Instant.parse("2026-11-28T05:00:00Z"));
        MissingToday weekend = new AdminStatusSummaryService(repo, w.store, w.projects, w.users, w.holidays, new ReportingWindow(""), w.validity, w.clock)
                .missingToday("daily", null);
        assertFalse(weekend.workingDay());
        assertTrue(weekend.projects().isEmpty());
        // a company holiday on Thursday 26 Nov
        w.at(StatusReportWorld.TEN_THIRTY_IST_26_NOV);
        w.holidayDates.add(LocalDate.of(2026, 11, 26));
        MissingToday holiday = build().missingToday("daily", null);
        assertFalse(holiday.workingDay());
        assertTrue(holiday.projects().isEmpty());
        verify(repo, never()).missingCandidates(any());     // not even asked: nothing is owed on a non-working day
    }

    @Test
    void thePageFiltersReachTheCandidateQuery() {
        when(repo.missingCandidates(any())).thenReturn(List.of());
        filed();
        svc.missingToday("daily", new Filters(10L, 1L, 4L, 3L, null, null, null, null));
        ArgumentCaptor<Filters> f = ArgumentCaptor.forClass(Filters.class);
        verify(repo).missingCandidates(f.capture());
        assertEquals(10L, f.getValue().project());
        assertEquals(1L, f.getValue().poc());
        assertEquals(4L, f.getValue().tl());
        assertEquals(3L, f.getValue().pm());
    }
}
