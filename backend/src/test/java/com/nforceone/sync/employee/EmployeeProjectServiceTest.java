package com.nforceone.sync.employee;

import com.nforceone.sync.project.Allocation;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.project.dto.ProjectFullDto;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmployeeProjectServiceTest {

    private static Allocation alloc(LocalDate from, LocalDate to) {
        Allocation a = new Allocation();
        a.setEffectiveFrom(from);
        a.setEffectiveTo(to);
        return a;
    }

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 19);

    @Test
    void picksTheAllocationActiveToday() {
        Allocation past = alloc(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 8, 31));
        Allocation current = alloc(LocalDate.of(2026, 10, 1), null);
        assertEquals(current, EmployeeProjectService.pickAllocation(List.of(past, current), TODAY).orElseThrow());
    }

    @Test
    void fallsBackToMostRecentWhenNoneIsActive() {
        Allocation older = alloc(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31));
        Allocation newer = alloc(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30));
        assertEquals(newer, EmployeeProjectService.pickAllocation(List.of(older, newer), TODAY).orElseThrow());
    }

    @Test
    void emptyWhenNoAllocations() {
        assertTrue(EmployeeProjectService.pickAllocation(List.of(), TODAY).isEmpty());
    }

    /** SYNC-924: an open allocation end falls back to the project's end date, so an ended project does not read "Ongoing". */
    @Test
    void theEndDateFallsBackToTheProjectsWhenTheAllocationHasNone() {
        ProjectRepository projects = mock(ProjectRepository.class);
        AllocationRepository allocations = mock(AllocationRepository.class);
        AppUserRepository users = mock(AppUserRepository.class);
        AppUser me = new AppUser();
        me.setId(5L);
        when(users.findByEmailAndDeletedAtIsNull("e@example.test")).thenReturn(Optional.of(me));
        Project p = new Project();
        p.setId(9L);
        p.setStatus(Project.Status.COMPLETED);
        p.setEndDate(LocalDate.of(2026, 10, 10));
        Allocation open = alloc(LocalDate.of(2026, 9, 1), null);
        open.setProject(p);
        Allocation closed = alloc(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 10, 15));
        closed.setProject(p);
        when(projects.findAllocatedToTeamLeadOnDate(5L, TODAY)).thenReturn(List.of(p));
        EmployeeProjectService service = new EmployeeProjectService(projects, allocations, users);

        when(allocations.findByEmployeeId(5L)).thenReturn(List.of(open));
        ProjectFullDto dto = service.listMyProjects("e@example.test", TODAY).get(0);
        assertEquals(LocalDate.of(2026, 10, 10), dto.endDate());
        assertEquals(LocalDate.of(2026, 9, 1), dto.startDate());

        when(allocations.findByEmployeeId(5L)).thenReturn(List.of(closed));
        assertEquals(LocalDate.of(2026, 10, 15), service.listMyProjects("e@example.test", TODAY).get(0).endDate());
    }
}
