package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Admin POC-coverage list: which projects appear, why, in what order, and that it only ever reads. */
class StatusReportPocAdminServiceTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    ProjectRepository projects = mock(ProjectRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    StatusReportPocAdminService service = new StatusReportPocAdminService(projects, users, new PocValidity(allocations, clock));

    AppUser pm = person(20, "Priya Nair", AppUser.Status.ACTIVE);

    static AppUser person(long id, String name, AppUser.Status status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setStatus(status);
        return u;
    }

    Project project(long id, String name, Project.Status status, Long pocId) {
        Project p = new Project();
        p.setId(id);
        p.setCode("P" + id);
        p.setName(name);
        p.setStatus(status);
        p.setPm(pm);
        ReflectionTestUtils.setField(p, "statusReportPocId", pocId);
        return p;
    }

    void serve(Project... ps) {
        when(projects.findByStatusInOrderByNameAsc(any())).thenReturn(List.of(ps));
        List<Long> pocIds = java.util.Arrays.stream(ps).map(Project::getStatusReportPocId).filter(i -> i != null).toList();
        when(users.findAllById(any())).thenAnswer(inv -> {
            Collection<Long> asked = inv.getArgument(0);
            return asked.stream().map(id -> person(id, "POC " + id, AppUser.Status.ACTIVE)).toList();
        });
    }

    @Test
    void itAsksOnlyForActiveAndOnHoldProjectsSortedByName() {
        serve();
        service.missing(TODAY);
        ArgumentCaptor<Collection<Project.Status>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(projects).findByStatusInOrderByNameAsc(statuses.capture());
        assertEquals(Set.of(Project.Status.ACTIVE, Project.Status.ON_HOLD), Set.copyOf(statuses.getValue()),
                "COMPLETED and INACTIVE projects are never listed");
    }

    @Test
    void aProjectWithNoPocIsListedAsNoPocWithItsStatusAndPm_activeAndOnHoldAlike() {
        serve(project(1, "Alpha", Project.Status.ACTIVE, null), project(2, "Beta", Project.Status.ON_HOLD, null));
        List<MissingPocProjectDto> rows = service.missing(TODAY);
        assertEquals(List.of(
                new MissingPocProjectDto(1L, "P1", "Alpha", "ACTIVE", 20L, "Priya Nair", "NO_POC", null),
                new MissingPocProjectDto(2L, "P2", "Beta", "ON_HOLD", 20L, "Priya Nair", "NO_POC", null)), rows);
    }

    @Test
    void aValidPocMeansNotListed_includingAnOnHoldProjectThatKeepsItsPoc() {
        serve(project(1, "Alpha", Project.Status.ACTIVE, 5L), project(2, "Beta", Project.Status.ON_HOLD, 6L));
        when(allocations.isAllocatedOn(1L, 5L, TODAY)).thenReturn(true);
        when(allocations.isAllocatedOn(2L, 6L, TODAY)).thenReturn(true);
        assertEquals(List.of(), service.missing(TODAY));
    }

    @Test
    void aStoredPocWhoNoLongerQualifiesIsListedAsPocNoLongerValidWithTheirName() {
        serve(project(1, "Alpha", Project.Status.ACTIVE, 5L), project(2, "Beta", Project.Status.ACTIVE, 6L));
        when(allocations.isAllocatedOn(1L, 5L, TODAY)).thenReturn(false);            // allocation ended
        when(allocations.isAllocatedOn(2L, 6L, TODAY)).thenReturn(true);
        List<MissingPocProjectDto> rows = service.missing(TODAY);
        assertEquals(1, rows.size());
        assertEquals("POC_NO_LONGER_VALID", rows.get(0).reason());
        assertEquals("POC 5", rows.get(0).pocName());
        assertEquals(1L, rows.get(0).projectId());
    }

    @Test
    void aDeletedOrInactivePocIsNoLongerValid_andAMissingUserRowToo() {
        Project a = project(1, "Alpha", Project.Status.ACTIVE, 5L);
        Project b = project(2, "Beta", Project.Status.ACTIVE, 6L);
        Project c = project(3, "Gamma", Project.Status.ACTIVE, 7L);
        when(projects.findByStatusInOrderByNameAsc(any())).thenReturn(List.of(a, b, c));
        AppUser inactive = person(5, "Inactive One", AppUser.Status.INACTIVE);
        AppUser deleted = person(6, "Deleted One", AppUser.Status.INACTIVE);
        deleted.setDeletedAt(OffsetDateTime.now());
        when(users.findAllById(any())).thenReturn(List.of(inactive, deleted));        // 7 has no row at all
        when(allocations.isAllocatedOn(any(), any(), any())).thenReturn(true);

        List<MissingPocProjectDto> rows = service.missing(TODAY);

        assertEquals(List.of("POC_NO_LONGER_VALID", "POC_NO_LONGER_VALID", "POC_NO_LONGER_VALID"), rows.stream().map(MissingPocProjectDto::reason).toList());
        assertNull(rows.get(2).pocName());
    }

    @Test
    void theRepositoryOrderIsKeptSoTheListStaysSortedByProjectName() {
        serve(project(9, "Apollo", Project.Status.ACTIVE, null), project(3, "Zeus", Project.Status.ACTIVE, null));
        assertEquals(List.of("Apollo", "Zeus"), service.missing(TODAY).stream().map(MissingPocProjectDto::name).toList());
    }

    @Test
    void aProjectWithNoPmStillListsWithNullPmFields() {
        Project p = project(1, "Orphan", Project.Status.ACTIVE, null);
        p.setPm(null);
        serve(p);
        MissingPocProjectDto row = service.missing(TODAY).get(0);
        assertNull(row.pmId());
        assertNull(row.pmName());
    }

    @Test
    void itUsesTheBusinessDayNotTheJvmDay() {
        serve(project(1, "Alpha", Project.Status.ACTIVE, 5L));
        when(allocations.isAllocatedOn(1L, 5L, TODAY)).thenReturn(true);
        assertEquals(List.of(), service.missing());                                  // the no-argument form uses BusinessClock's today
        verify(allocations).isAllocatedOn(1L, 5L, TODAY);
    }
}
