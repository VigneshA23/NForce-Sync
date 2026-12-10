package com.nforceone.sync.project;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.dto.CreateAllocationRequest;
import com.nforceone.sync.project.dto.UpdateAllocationRequest;
import com.nforceone.sync.statusreport.PocAutoClearer;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** SYNC-756: an allocation cannot start before the employee's joining date (create, and an edit that moves the start). */
@ExtendWith(MockitoExtension.class)
class AllocationJoiningDateTest {

    static final String MESSAGE = "Project allocation start date cannot be earlier than the employee's joining date.";

    @Mock private AllocationRepository allocationRepository;
    @Mock private ProjectRepository projectRepository;
    @Mock private AppUserRepository appUserRepository;
    @Mock private PmScopeService pmScopeService;
    @Mock private PocAutoClearer pocAutoClearer;

    private AllocationService service;
    private AppUser employee;
    private Project project;

    @BeforeEach
    void setUp() {
        service = new AllocationService(allocationRepository, projectRepository, appUserRepository, pmScopeService, pocAutoClearer);
        ReflectionTestUtils.setField(service, "entityManager", mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS));
        employee = new AppUser();
        employee.setId(1L);
        employee.setFullName("Asha Rao");
        employee.setRole(AppUser.Role.EMPLOYEE);
        employee.setJoiningDate(LocalDate.of(2026, 12, 10));
        project = new Project();
        project.setId(100L);
        project.setCode("P1");
        project.setName("P1 project");
        project.setStatus(Project.Status.ACTIVE);
        lenient().when(appUserRepository.findById(1L)).thenReturn(Optional.of(employee));
        lenient().when(projectRepository.findById(100L)).thenReturn(Optional.of(project));
        lenient().when(allocationRepository.saveAndFlush(any(Allocation.class))).thenAnswer(i -> i.getArgument(0));
    }

    private ResponseStatusException createRefused(String from) {
        return assertThrows(ResponseStatusException.class,
                () -> service.create(new CreateAllocationRequest(1L, 100L, LocalDate.parse(from), null, 50)));
    }

    @Test
    void create_startBeforeJoining_isRefusedWithTheTicketMessage() {
        ResponseStatusException ex = createRefused("2026-12-05");
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals(MESSAGE, ex.getReason());
        verify(allocationRepository, never()).saveAndFlush(any());
    }

    @Test
    void create_startOnTheJoiningDay_isAccepted() {
        assertDoesNotThrow(() -> service.create(new CreateAllocationRequest(1L, 100L, LocalDate.of(2026, 12, 10), null, 50)));
        verify(allocationRepository).saveAndFlush(any(Allocation.class));
    }

    @Test
    void create_withNoJoiningDateOnFile_isNotBlocked() {
        employee.setJoiningDate(null);
        assertDoesNotThrow(() -> service.create(new CreateAllocationRequest(1L, 100L, LocalDate.of(2020, 1, 1), null, 50)));
    }

    @Test
    void update_movingTheStartBeforeJoining_isRefused() {
        Allocation row = row("2026-12-12");
        when(allocationRepository.findById(10L)).thenReturn(Optional.of(row));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.update(10L, new UpdateAllocationRequest(LocalDate.of(2026, 12, 5), null, 50, null)));
        assertEquals(MESSAGE, ex.getReason());
        assertEquals(LocalDate.of(2026, 12, 12), row.getEffectiveFrom());
    }

    @Test
    void update_changingOnlyOtherFields_onARowStartingBeforeJoining_isStillRefused() {
        Allocation row = row("2026-12-05");          // already on file before the rule existed
        when(allocationRepository.findById(10L)).thenReturn(Optional.of(row));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.update(10L, new UpdateAllocationRequest(LocalDate.of(2026, 12, 5), null, 60, null)));
        assertEquals(MESSAGE, ex.getReason());
        assertEquals(50, row.getAllocationPct());
    }

    @Test
    void update_otherFields_onARowStartingOnOrAfterJoining_isAccepted() {
        Allocation row = row("2026-12-10");
        when(allocationRepository.findById(10L)).thenReturn(Optional.of(row));
        assertDoesNotThrow(() -> service.update(10L, new UpdateAllocationRequest(LocalDate.of(2026, 12, 10), null, 60, null)));
        assertEquals(60, row.getAllocationPct());
    }

    private Allocation row(String from) {
        Allocation a = new Allocation();
        a.setId(10L);
        a.setEmployee(employee);
        a.setProject(project);
        a.setEffectiveFrom(LocalDate.parse(from));
        a.setAllocationPct(50);
        return a;
    }
}
