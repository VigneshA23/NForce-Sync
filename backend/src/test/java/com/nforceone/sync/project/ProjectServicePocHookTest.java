package com.nforceone.sync.project;

import com.nforceone.sync.approval2.EodProjectApprovalRepository;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.org.ProjectType;
import com.nforceone.sync.org.ProjectTypeRepository;
import com.nforceone.sync.project.dto.ProjectFullDto;
import com.nforceone.sync.project.dto.UpdateProjectRequest;
import com.nforceone.sync.statusreport.PocAutoClearer;
import com.nforceone.sync.statusreport.ProjectLeadChanged;
import com.nforceone.sync.statusreport.ProjectPmChanged;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Story 3, the project hooks of ProjectService.update: closing a project (COMPLETED or INACTIVE) clears its Status Report POC in
 * the same transaction; changing the Project Manager leaves the POC alone and publishes an event that tells the NEW Project
 * Manager (after the commit). Which POC, the audit row and the notice text are tested in PocAutoClearerTest / PocNotifierTest and
 * the database-backed tests; this pins WHEN ProjectService asks and what it hands over.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProjectServicePocHookTest {

    @Mock ProjectRepository projectRepository;
    @Mock AllocationRepository allocationRepository;
    @Mock AppUserRepository appUserRepository;
    @Mock ProjectTypeRepository projectTypeRepository;
    @Mock EodProjectApprovalRepository pieceRepository;
    @Mock PmScopeService pmScopeService;
    @Mock PocAutoClearer pocAutoClearer;
    @Mock ApplicationEventPublisher events;
    @Mock ProjectRecordDates recordDates;

    ProjectService service;
    ProjectType type;
    AppUser lead, pm, newPm, admin;
    Project project;

    @BeforeEach
    void setUp() {
        service = new ProjectService(projectRepository, allocationRepository, appUserRepository, projectTypeRepository,
                pieceRepository, pmScopeService, pocAutoClearer, events);

        type = ProjectType.builder().id(5L).name("Internal").requiresClient(false).active(true).build();
        lead = user(10L, "Lee Lead", AppUser.Role.EMPLOYEE);
        pm = user(20L, "Priya Nair", AppUser.Role.PM);
        newPm = user(21L, "Nora New", AppUser.Role.PM);
        admin = user(30L, "Ada Admin", AppUser.Role.ADMIN);
        when(appUserRepository.findByEmailAndDeletedAtIsNull("ada@x.com")).thenReturn(Optional.of(admin));
        when(appUserRepository.findById(10L)).thenReturn(Optional.of(lead));
        when(appUserRepository.findById(20L)).thenReturn(Optional.of(pm));
        when(appUserRepository.findById(21L)).thenReturn(Optional.of(newPm));
        when(appUserRepository.findById(30L)).thenReturn(Optional.of(admin));
        when(projectTypeRepository.findById(5L)).thenReturn(Optional.of(type));

        project = new Project();
        project.setId(7L);
        project.setCode("PX");
        project.setName("Apollo");
        project.setProjectType(type);
        project.setStatus(Project.Status.ACTIVE);
        project.setLead(lead);
        project.setPm(pm);
        project.setStartDate(LocalDate.of(2026, 1, 1));
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        when(projectRepository.findById(7L)).thenReturn(Optional.of(project));
        when(projectRepository.save(any(Project.class))).thenAnswer(i -> i.getArgument(0));
        when(appUserRepository.findById(2L)).thenReturn(Optional.of(user(2L, "Ravi Kumar", AppUser.Role.EMPLOYEE)));
    }

    static AppUser user(long id, String name, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        return u;
    }

    UpdateProjectRequest req(String status, Long pmId) {
        LocalDate end = "COMPLETED".equals(status) ? LocalDate.of(2026, 11, 30) : null;
        return new UpdateProjectRequest("PX", "Apollo", null, 5L, status, LocalDate.of(2026, 1, 1), end, 10L, pmId);
    }

    // ------------------------------------------------------------------------------ closing the project

    @Test
    void closingAsCompletedLeavesThePocAlone_SYNC922() {
        service.update(7L, req("COMPLETED", 20L), "ada@x.com");

        verify(projectRepository).save(project);
        verify(pocAutoClearer, never()).onProjectClosed(anyLong());
        assertEquals(2L, project.getStatusReportPocId());
    }

    @Test
    void closingAsInactiveLeavesItAloneToo_SYNC922() {
        service.update(7L, req("INACTIVE", 20L), "ada@x.com");
        verify(pocAutoClearer, never()).onProjectClosed(anyLong());
        assertEquals(2L, project.getStatusReportPocId());
    }

    @Test
    void anActiveOrOnHoldEditNeverClearsThePoc() {
        service.update(7L, req("ACTIVE", 20L), "ada@x.com");
        service.update(7L, req("ON_HOLD", 20L), "ada@x.com");
        verify(pocAutoClearer, never()).onProjectClosed(anyLong());
    }

    @Test
    void reopeningAClosedProjectNeverRestoresOrTouchesAPoc() {
        project.setStatus(Project.Status.COMPLETED);
        service.update(7L, req("ACTIVE", 20L), "ada@x.com");
        verifyNoInteractions(pocAutoClearer);
    }

    @Test
    void aCloseThatIsRefusedBecauseApprovalsArePendingClearsNothing() {
        when(pieceRepository.countPendingByProjectId(7L)).thenReturn(2L);
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.update(7L, req("COMPLETED", 20L), "ada@x.com"));
        assertEquals(409, e.getStatusCode().value());
        verifyNoInteractions(pocAutoClearer);
        verifyNoInteractions(events);
    }

    @Test
    void theResultIsBuiltBeforeTheClearerRuns_becauseClearingDetachesWhatWasLoaded() {
        doAnswer(inv -> {
            project.setName(null);
            project.setPm(null);          // what a cleared persistence context could leave behind
            return false;
        }).when(pocAutoClearer).onProjectClosed(7L);

        ProjectFullDto dto = service.update(7L, req("COMPLETED", 20L), "ada@x.com");

        assertEquals("Apollo", dto.name());
        assertEquals(20L, dto.pmId());
    }

    // ------------------------------------------------------------------------------ the Project Manager changed

    @Test
    void changingThePmPublishesOneEventForTheNewPmAndLeavesThePocAlone() {
        service.update(7L, req("ACTIVE", 21L), "ada@x.com");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(1)).publishEvent(captor.capture());
        assertEquals(new ProjectPmChanged(7L, "PX", "Apollo", 21L, 30L, "Ravi Kumar", 20L), captor.getValue());
        verify(pocAutoClearer, never()).onProjectClosed(anyLong());
        verify(pocAutoClearer, never()).onUserLeft(any(), any());
        verify(pocAutoClearer, never()).onAllocationChanged(any(), any(), any(), any());
        assertEquals(2L, ReflectionTestUtils.getField(project, "statusReportPocId"));
    }

    @Test
    void aProjectWithNoPocSaysSoInTheEvent() {
        ReflectionTestUtils.setField(project, "statusReportPocId", null);
        service.update(7L, req("ACTIVE", 21L), "ada@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        assertNull(((ProjectPmChanged) captor.getValue()).pocName());
    }

    @Test
    void anEditThatKeepsThePmPublishesNothing() {
        service.update(7L, req("ACTIVE", 20L), "ada@x.com");
        verifyNoInteractions(events);
    }

    @Test
    void theEditorIsOnTheEventSoTheyAreNeverTold_evenWhenTheyMadeThemselfThePm() {
        AppUser self = user(31L, "Self Assigner", AppUser.Role.PM);
        when(appUserRepository.findByEmailAndDeletedAtIsNull("self@x.com")).thenReturn(Optional.of(self));
        when(appUserRepository.findById(31L)).thenReturn(Optional.of(self));
        service.update(7L, req("ACTIVE", 31L), "self@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        ProjectPmChanged e = (ProjectPmChanged) captor.getValue();
        assertEquals(31L, e.newPmId());
        assertEquals(31L, e.actorId());
    }

    @Test
    void theTwoArgumentFormHasNoEditorOnTheEvent() {
        service.update(7L, req("ACTIVE", 21L));
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        assertNull(((ProjectPmChanged) captor.getValue()).actorId());
    }

    @Test
    void changingThePmAndClosingInOneEditKeepsThePoc_SYNC922() {
        service.update(7L, req("COMPLETED", 21L), "ada@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        assertEquals("Ravi Kumar", ((ProjectPmChanged) captor.getValue()).pocName());
        verify(pocAutoClearer, never()).onProjectClosed(anyLong());
    }

    // ------------------------------------------------------------------------------ the Team Lead changed (SYNC-890 / SYNC-891)

    UpdateProjectRequest reqWithLead(Long leadId) {
        return new UpdateProjectRequest("PX", "Apollo", null, 5L, "ACTIVE", LocalDate.of(2026, 1, 1), null, leadId, 20L);
    }

    @Test
    void replacingTheTeamLeadInEditPublishesOneEventForTheNewLead_SYNC891() {
        AppUser newLead = user(11L, "Nina New", AppUser.Role.EMPLOYEE);
        when(appUserRepository.findById(11L)).thenReturn(Optional.of(newLead));

        service.update(7L, reqWithLead(11L), "ada@x.com");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(1)).publishEvent(captor.capture());
        assertEquals(new ProjectLeadChanged(7L, "PX", "Apollo", 11L, 30L, 10L), captor.getValue());
    }

    @Test
    void anEditThatKeepsTheTeamLeadPublishesNoLeadEvent_SYNC891() {
        service.update(7L, reqWithLead(10L), "ada@x.com");
        verifyNoInteractions(events);
    }

    @Test
    void creatingAProjectWithATeamLeadPublishesAnEventForThem_SYNC890() {
        var created = new com.nforceone.sync.project.dto.CreateProjectRequest("PY", "Zeus", null, 5L, LocalDate.of(2026, 1, 1), null, 10L, 20L);

        service.create(created, "ada@x.com");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(2)).publishEvent(captor.capture());       // the Team Lead's and the Project Manager's
        ProjectLeadChanged e = captor.getAllValues().stream().filter(ProjectLeadChanged.class::isInstance).map(ProjectLeadChanged.class::cast).findFirst().orElseThrow();
        assertEquals(10L, e.newLeadId());
        assertEquals(30L, e.actorId());
        assertEquals("Zeus", e.projectName());
    }

    @Test
    void creatingAProjectPublishesAnEventForTheProjectManager_SYNC892() {
        var created = new com.nforceone.sync.project.dto.CreateProjectRequest("PY", "Zeus", null, 5L, LocalDate.of(2026, 1, 1), null, 10L, 20L);

        service.create(created, "ada@x.com");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(2)).publishEvent(captor.capture());
        ProjectPmChanged e = captor.getAllValues().stream().filter(ProjectPmChanged.class::isInstance).map(ProjectPmChanged.class::cast).findFirst().orElseThrow();
        assertEquals(20L, e.newPmId());
        assertEquals(30L, e.actorId());
        assertEquals("Zeus", e.projectName());
        assertNull(e.pocName());
    }

    @Test
    void assigningALeadThroughTheAssignEndpointPublishesOnlyWhenItChanges_SYNC891() {
        AppUser newLead = user(11L, "Nina New", AppUser.Role.EMPLOYEE);
        when(appUserRepository.findById(11L)).thenReturn(Optional.of(newLead));
        when(allocationRepository.countActiveByEmployeeIdAndProjectId(anyLong(), anyLong(), any())).thenReturn(1L);

        service.assignLead(7L, 10L, "ada@x.com");          // already the lead
        verifyNoInteractions(events);

        service.assignLead(7L, 11L, "ada@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, times(1)).publishEvent(captor.capture());
        assertEquals(11L, ((ProjectLeadChanged) captor.getValue()).newLeadId());
        assertEquals(10L, ((ProjectLeadChanged) captor.getValue()).previousLeadId());
    }

    @Test
    void replacingTheTeamLeadCarriesThePreviousLeadSoTheyCanBeToldTheyWereRemoved_SYNC916() {
        AppUser newLead = user(11L, "Nina New", AppUser.Role.EMPLOYEE);
        when(appUserRepository.findById(11L)).thenReturn(Optional.of(newLead));
        service.update(7L, reqWithLead(11L), "ada@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        assertEquals(10L, ((ProjectLeadChanged) captor.getValue()).previousLeadId());
    }

    @Test
    void clearingTheTeamLeadPublishesAnEventForThePreviousLead_SYNC916() {
        service.clearLead(7L, "ada@x.com");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        ProjectLeadChanged e = (ProjectLeadChanged) captor.getValue();
        assertNull(e.newLeadId());
        assertEquals(10L, e.previousLeadId());
    }

    // ------------------------------------------------------------------------------ the end date vs existing records (SYNC-925)

    ProjectService withRecordCheck() {
        return new ProjectService(projectRepository, allocationRepository, appUserRepository, projectTypeRepository,
                pieceRepository, pmScopeService, pocAutoClearer, events, recordDates);
    }

    UpdateProjectRequest reqEnding(LocalDate end) {
        return new UpdateProjectRequest("PX", "Apollo", null, 5L, "ACTIVE", LocalDate.of(2026, 1, 1), end, 10L, 20L);
    }

    @Test
    void anEndDateBeforeTheLatestStatusReportOrEodIsRefusedWithTheDates_SYNC925() {
        when(recordDates.latestStatusReportDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));
        var e = org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 15)), "ada@x.com"));
        assertEquals(400, e.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertTrue(e.getReason().contains("17-12-2026"), e.getReason());
        org.junit.jupiter.api.Assertions.assertTrue(e.getReason().contains("Daily status report") && e.getReason().contains("EOD"), e.getReason());
        verify(projectRepository, never()).save(any(Project.class));
    }

    @Test
    void anEodAloneOrAReportAloneIsEnoughToRefuse_SYNC925() {
        when(recordDates.latestStatusReportDate(7L)).thenReturn(Optional.empty());
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 15)), "ada@x.com"));
        when(recordDates.latestStatusReportDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.empty());
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 15)), "ada@x.com"));
    }

    @Test
    void anEndDateOnOrAfterTheLatestRecordIsSaved_SYNC925() {
        when(recordDates.latestStatusReportDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 16)));
        withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 17)), "ada@x.com");
        verify(projectRepository).save(project);
    }

    @Test
    void noRecordsAfterTheEndDateMeansItIsSaved_andAnUnchangedEndDateIsNotRechecked_SYNC925() {
        when(recordDates.latestStatusReportDate(7L)).thenReturn(Optional.empty());
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.empty());
        withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 15)), "ada@x.com");

        project.setEndDate(LocalDate.of(2026, 12, 15));
        when(recordDates.latestEodDate(7L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 17)));   // older data beyond the unchanged end date
        withRecordCheck().update(7L, reqEnding(LocalDate.of(2026, 12, 15)), "ada@x.com");        // still saves
    }
}
