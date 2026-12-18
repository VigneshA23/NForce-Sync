package com.nforceone.sync.ai.data;

import com.nforceone.sync.ai.contract.AssistantRequestContext;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos;
import com.nforceone.sync.statusreport.admin.AdminStatusReportService;
import com.nforceone.sync.statusreport.daily.StatusReportReviewService;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos;
import com.nforceone.sync.statusreport.daily.WeeklyReportService;
import com.nforceone.sync.statusreport.views.MyStatusHistoryService;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos;
import com.nforceone.sync.statusreport.views.ScopedStatusReportService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * SYNC-832. Every status report provider reaches the SAME service method the screen uses, with only the caller's own email, and a screen's
 * 403 means no section. Fixtures use @example.test only.
 */
class StatusReportDataProvidersTest {

    private static AssistantRequestContext ctx(AppUser.Role role, String email, String... caps) {
        return new AssistantRequestContext(5L, email, role, "x", null, null, Set.of(caps));
    }

    private static final AssistantRequestContext POC = ctx(AppUser.Role.EMPLOYEE, "poc@example.test", AssistantDataProvider.CAPABILITY_STATUS_POC);
    private static final AssistantRequestContext TL = ctx(AppUser.Role.EMPLOYEE, "tl@example.test", AssistantDataProvider.CAPABILITY_LEADS_PROJECT);
    private static final AssistantRequestContext PM = ctx(AppUser.Role.PM, "pm@example.test", AssistantDataProvider.CAPABILITY_MANAGES_PROJECT);
    private static final AssistantRequestContext ADMIN = ctx(AppUser.Role.ADMIN, "admin@example.test");
    private static final AssistantRequestContext SA = ctx(AppUser.Role.SUPERADMIN, "sa@example.test");
    private static final AssistantRequestContext PLAIN = ctx(AppUser.Role.EMPLOYEE, "plain@example.test");

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "You cannot see this report.");
    }

    private static ScopedStatusReportDtos.Row scopedRow(String project, String state, boolean canDecide) {
        return new ScopedStatusReportDtos.Row(1, 1, project, 2, "Pat Poc", LocalDate.of(2026, 12, 11), state, Instant.now(),
                null, null, null, null, canDecide);
    }

    private static ScopedStatusReportDtos.ListResponse scoped(List<ScopedStatusReportDtos.Row> rows) {
        return new ScopedStatusReportDtos.ListResponse("tl", rows, Map.of("PENDING", rows.size()),
                new ScopedStatusReportDtos.Options(List.of(), List.of()), false);
    }

    /* ---------------------------------------------------------------- self-scope: exact calls */

    @Test
    void pocProviderCallsOnlyTheOwnHistoryAndOwnWeeklyListWithTheCallersEmail() {
        MyStatusHistoryService daily = mock(MyStatusHistoryService.class);
        WeeklyReportService weekly = mock(WeeklyReportService.class);
        when(daily.list(eq(POC.email()), any())).thenReturn(new MyStatusHistoryService.Response(List.of(
                new MyStatusHistoryService.Row(9, 3, "Apollo", LocalDate.of(2026, 12, 12), "REJECTED", "Lena Lead", Instant.now(), "Add the blockers")),
                Map.of(), List.of(), false));
        when(weekly.list(eq(POC.email()), isNull(), isNull())).thenReturn(List.of(
                new WeeklyReportDtos.Row(4, 3, "Apollo", 5L, "Pat Poc", true, "SUBMITTED", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 11), "t", Instant.now(), false)));

        String out = new StatusReportDataProviders.PocReportsProvider(daily, weekly).fetch(POC).orElseThrow();

        verify(daily).list(eq(POC.email()), any());
        verify(weekly).list(eq(POC.email()), isNull(), isNull());
        verifyNoMoreInteractions(daily, weekly);
        assertTrue(out.contains("Daily | Apollo | 12-12-2026 | Rejected"), out);
        assertTrue(out.contains("reviewer/decided by Lena Lead"), out);
        assertTrue(out.contains("reason: Add the blockers"), out);
        assertTrue(out.contains("Weekly | Apollo | week 07-12-2026 to 11-12-2026 | Pending approval"), out);
        assertTrue(out.contains("cannot share"), "the scope note must tell the model to refuse other projects");
    }

    @Test
    void leadProviderCallsOnlyTheTlScopedListWithTheCallersEmail() {
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(eq(TL.email()), eq("tl"), any())).thenReturn(scoped(List.of(scopedRow("Apollo", "PENDING_TL", true))));

        String out = new StatusReportDataProviders.LeadReportsProvider(svc).fetch(TL).orElseThrow();

        verify(svc).list(eq(TL.email()), eq("tl"), any());
        verifyNoMoreInteractions(svc);
        assertTrue(out.contains("Apollo | 11-12-2026 | Pending Team Lead | POC Pat Poc | this user can decide it"), out);
    }

    @Test
    void pmProviderCallsOnlyThePmScopedListWithTheCallersEmail() {
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(eq(PM.email()), eq("pm"), any())).thenReturn(scoped(List.of(scopedRow("Apollo", "ESCALATED", true))));

        String out = new StatusReportDataProviders.PmReportsProvider(svc).fetch(PM).orElseThrow();

        verify(svc).list(eq(PM.email()), eq("pm"), any());
        verifyNoMoreInteractions(svc);
        assertTrue(out.contains("Escalated to the PM"), out);
    }

    @Test
    void weeklyReviewProviderCallsOnlyTheWeeklyQueueWithTheCallersEmail() {
        StatusReportReviewService svc = mock(StatusReportReviewService.class);
        when(svc.queue(eq(TL.email()), eq("weekly"), isNull(), isNull(), isNull())).thenReturn(List.of());

        assertTrue(new StatusReportDataProviders.WeeklyReviewProvider(svc).fetch(TL).isEmpty());

        verify(svc).queue(eq(TL.email()), eq("weekly"), isNull(), isNull(), isNull());
        verifyNoMoreInteractions(svc);
    }

    /* ---------------------------------------------------------------- Admin: role gate, both types */

    @Test
    void adminProviderListsDailyAndWeeklyForAdminAndSuperAdmin() {
        for (AssistantRequestContext c : List.of(ADMIN, SA)) {
            AdminStatusReportService svc = mock(AdminStatusReportService.class);
            when(svc.list(eq("daily"), any())).thenReturn(adminList("daily"));
            when(svc.list(eq("weekly"), any())).thenReturn(adminList("weekly"));

            String out = new StatusReportDataProviders.AdminReportsProvider(svc).fetch(c).orElseThrow();

            verify(svc).list(eq("daily"), any());
            verify(svc).list(eq("weekly"), any());
            verifyNoMoreInteractions(svc);
            assertTrue(out.contains("Daily | Apollo"), out);
            assertTrue(out.contains("Weekly | Apollo | week"), out);
            assertTrue(out.contains("decided by Lena Lead (Team Lead)"), out);
        }
    }

    @Test
    void adminProviderNeverRunsForAnyoneElseEvenIfAskedDirectly() {
        AdminStatusReportService svc = mock(AdminStatusReportService.class);
        var p = new StatusReportDataProviders.AdminReportsProvider(svc);
        for (AssistantRequestContext c : List.of(POC, TL, PM, PLAIN)) {
            assertTrue(p.fetch(c).isEmpty());
        }
        verifyNoInteractions(svc);
    }

    private static AdminStatusReportDtos.ListResponse adminList(String type) {
        var row = new AdminStatusReportDtos.Row(1, 3, "Apollo", "Lena Lead", "Pam Pm", 2, "Pat Poc", LocalDate.of(2026, 12, 7),
                LocalDate.of(2026, 12, 11), "APPROVED", "Lena Lead", "Team Lead", Instant.parse("2026-12-11T10:00:00Z"), null);
        return new AdminStatusReportDtos.ListResponse(type, List.of(row), Map.of(), new AdminStatusReportDtos.Options(List.of(), List.of(), List.of(), List.of()), false, 100);
    }

    @Test
    void adminProviderDeclaresOnlyAdminRolesAndNoCapabilities() {
        var p = new StatusReportDataProviders.AdminReportsProvider(mock(AdminStatusReportService.class));
        assertEquals(Set.of(AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN), p.audienceRoles());
        assertTrue(p.audienceCapabilities().isEmpty());
    }

    /* ---------------------------------------------------------------- 403, empty, cap */

    @Test
    void aScreen403GivesNoSectionAndNoHint() {
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(any(), any(), any())).thenThrow(forbidden());
        assertTrue(new StatusReportDataProviders.LeadReportsProvider(svc).fetch(TL).isEmpty());
    }

    @Test
    void noRowsGivesNoSection() {
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(any(), any(), any())).thenReturn(scoped(List.of()));
        assertEquals(Optional.empty(), new StatusReportDataProviders.PmReportsProvider(svc).fetch(PM));
    }

    @Test
    void longListsAreCappedWithAMoreLine() {
        List<ScopedStatusReportDtos.Row> rows = new ArrayList<>();
        for (int i = 0; i < StatusReportDataProviders.MAX_ROWS + 4; i++) rows.add(scopedRow("P" + i, "APPROVED", false));
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(any(), any(), any())).thenReturn(scoped(rows));

        String out = new StatusReportDataProviders.LeadReportsProvider(svc).fetch(TL).orElseThrow();

        assertTrue(out.contains("and 4 more"), out);
        assertFalse(out.contains("P" + StatusReportDataProviders.MAX_ROWS + " |"), out);
    }

    /* ---------------------------------------------------------------- eligibility metadata */

    @Test
    void capabilityGatingMatchesTheStory() {
        var daily = mock(MyStatusHistoryService.class);
        var weekly = mock(WeeklyReportService.class);
        var scopedSvc = mock(ScopedStatusReportService.class);
        var review = mock(StatusReportReviewService.class);

        assertEquals(Set.of(AssistantDataProvider.CAPABILITY_STATUS_POC), new StatusReportDataProviders.PocReportsProvider(daily, weekly).audienceCapabilities());
        assertEquals(Set.of(AssistantDataProvider.CAPABILITY_LEADS_PROJECT), new StatusReportDataProviders.LeadReportsProvider(scopedSvc).audienceCapabilities());
        assertEquals(Set.of(AssistantDataProvider.CAPABILITY_MANAGES_PROJECT), new StatusReportDataProviders.PmReportsProvider(scopedSvc).audienceCapabilities());
        assertEquals(Set.of(AssistantDataProvider.CAPABILITY_LEADS_PROJECT, AssistantDataProvider.CAPABILITY_MANAGES_PROJECT),
                new StatusReportDataProviders.WeeklyReviewProvider(review).audienceCapabilities());
        // none of the role-less providers is eligible by role: a plain employee matches nothing
        assertTrue(new StatusReportDataProviders.PocReportsProvider(daily, weekly).audienceRoles().isEmpty());
        assertTrue(new StatusReportDataProviders.LeadReportsProvider(scopedSvc).audienceRoles().isEmpty());
    }

    // ---- SYNC-912: "am I a POC?" must come from the assignments, not from having reports ----

    private static com.nforceone.sync.project.Project project(String name) {
        var p = mock(com.nforceone.sync.project.Project.class);
        when(p.getName()).thenReturn(name);
        return p;
    }

    private StatusReportDataProviders.ProjectRolesProvider rolesProvider(List<Long> pocIds, List<String> poc, List<String> lead, List<String> pm) {
        var users = mock(com.nforceone.sync.auth.AppUserRepository.class);
        var pocSvc = mock(com.nforceone.sync.statusreport.PocCapabilityService.class);
        var projects = mock(com.nforceone.sync.project.ProjectRepository.class);
        var user = mock(AppUser.class);
        when(users.findById(5L)).thenReturn(Optional.of(user));
        when(pocSvc.forUser(user)).thenReturn(new com.nforceone.sync.statusreport.PocCapabilityService.PocCapability(pocIds, true));
        var pocProjects = poc.stream().map(StatusReportDataProvidersTest::project).toList();
        var leadProjects = lead.stream().map(StatusReportDataProvidersTest::project).toList();
        var pmProjects = pm.stream().map(StatusReportDataProvidersTest::project).toList();
        when(projects.findAllById(pocIds)).thenReturn(pocProjects);
        when(projects.findByLeadIdOrderByNameAsc(5L)).thenReturn(leadProjects);
        when(projects.findByPmIdOrderByNameAsc(5L)).thenReturn(pmProjects);
        return new StatusReportDataProviders.ProjectRolesProvider(users, pocSvc, projects);
    }

    @Test
    void projectRolesNamesAPocWhoHasNoReportsYet() {
        String out = rolesProvider(List.of(9L), List.of("Sync"), List.of(), List.of()).fetch(POC).orElseThrow();
        assertTrue(out.contains("status report POC of Sync"), out);
    }

    @Test
    void projectRolesSaysPlainlyWhenNoAssignments() {
        String out = rolesProvider(List.of(), List.of(), List.of(), List.of()).fetch(PLAIN).orElseThrow();
        assertTrue(out.contains("not the POC, Team Lead or PM of any project"), out);
    }

    @Test
    void projectRolesListsEveryCapacityAndUsesOnlyTheCallersId() {
        String out = rolesProvider(List.of(9L), List.of("Alpha"), List.of("Beta"), List.of("Gamma")).fetch(PM).orElseThrow();
        assertTrue(out.contains("POC of Alpha") && out.contains("Team Lead of Beta") && out.contains("PM of Gamma"), out);
    }

    // ---- SYNC-921: a capped list of Approved rows must never read as "all Approved" ----

    @Test
    void pocProviderStatesTotalsPerStateEvenWhenRejectedRowsFallOutsideTheRowCap() {
        MyStatusHistoryService daily = mock(MyStatusHistoryService.class);
        WeeklyReportService weekly = mock(WeeklyReportService.class);
        List<MyStatusHistoryService.Row> rows = new ArrayList<>();
        for (int i = 0; i < StatusReportDataProviders.MAX_ROWS + 3; i++) {            // newest first: lots of Approved
            rows.add(new MyStatusHistoryService.Row(100 + i, 3, "Apollo", LocalDate.of(2026, 12, 15).minusDays(i), "APPROVED", "Lena Lead", Instant.now(), null));
        }
        rows.add(new MyStatusHistoryService.Row(1, 3, "Apollo", LocalDate.of(2026, 1, 2), "REJECTED", "Lena Lead", Instant.now(), "Add the blockers"));
        rows.add(new MyStatusHistoryService.Row(2, 3, "Apollo", LocalDate.of(2026, 1, 1), "REJECTED", "Lena Lead", Instant.now(), "Add the blockers"));
        when(daily.list(eq(POC.email()), any())).thenReturn(new MyStatusHistoryService.Response(rows, Map.of(), List.of(), false));
        when(weekly.list(eq(POC.email()), isNull(), isNull())).thenReturn(List.of());

        String out = new StatusReportDataProviders.PocReportsProvider(daily, weekly).fetch(POC).orElseThrow();

        assertTrue(out.contains("Daily | Apollo = 18 Approved, 2 Rejected"), out);
        assertTrue(out.contains("never say all reports are in one state"), out);
    }

    @Test
    void leadProviderAlsoStatesTotalsPerProjectAndState() {
        ScopedStatusReportService svc = mock(ScopedStatusReportService.class);
        when(svc.list(eq(TL.email()), eq("tl"), any())).thenReturn(scoped(List.of(
                scopedRow("Apollo", "APPROVED", false), scopedRow("Apollo", "APPROVED", false), scopedRow("Apollo", "REJECTED", false))));

        String out = new StatusReportDataProviders.LeadReportsProvider(svc).fetch(TL).orElseThrow();

        assertTrue(out.contains("Daily | Apollo = 2 Approved, 1 Rejected"), out);
    }
}
