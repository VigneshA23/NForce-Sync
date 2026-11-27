package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * PocWriter's contract on its own: the change and its audit row are one unit (the audit failing must fail the change), the
 * audit is written only after the update actually matched a row, and clearing uses the clear statement.
 *
 * Mockito cannot show a real database rolling back, only that the failure propagates out of a method that is
 * {@code @Transactional}; the real rollback needs the database-backed IT (a local test database), which is not shipped yet.
 */
class PocWriterTest {

    ProjectRepository projects = mock(ProjectRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);
    AuditLogRepository audit = mock(AuditLogRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    PocWriter writer = new PocWriter(projects, users, audit, clock, JsonMapper.builder().build(), events);

    AppUser actor = user(1L, "Priya Nair");
    AppUser ravi = user(2L, "Ravi Kumar");
    Project project = new Project();

    static AppUser user(Long id, String name) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        return u;
    }

    @BeforeEach
    void setUp() {
        project.setId(7L);
        project.setStatus(Project.Status.ACTIVE);
        ReflectionTestUtils.setField(project, "statusReportPocId", null);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", 0);
        when(projects.findById(7L)).thenReturn(Optional.of(project));
        when(users.findById(2L)).thenReturn(Optional.of(ravi));
    }

    @Test
    void anAuditFailureFailsTheWholeChange() {
        when(projects.compareAndSetStatusReportPoc(7L, 2L, 0)).thenReturn(1);
        when(audit.save(any(AuditLog.class))).thenThrow(new IllegalStateException("audit table unavailable"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL));
        assertEquals("audit table unavailable", e.getMessage());
    }

    @Test
    void changeRunsInsideATransactionSoThatFailureRollsTheUpdateBack() throws Exception {
        var method = PocWriter.class.getMethod("change", Long.class, int.class, Long.class, AppUser.class, PocChangeReason.class);
        Transactional tx = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);
        assertNotNull(tx, "PocWriter.change must be @Transactional: the update and the audit row commit or roll back together");
        assertTrue(tx.rollbackFor().length == 0 && !tx.readOnly(), "default rollback on RuntimeException, and not read-only");
    }

    @Test
    void theAuditRowIsWrittenAfterTheUpdateAndOnlyWhenARowMatched() {
        when(projects.compareAndSetStatusReportPoc(7L, 2L, 0)).thenReturn(1);
        writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL);
        InOrder order = inOrder(projects, audit);
        order.verify(projects).compareAndSetStatusReportPoc(7L, 2L, 0);
        order.verify(audit).save(any(AuditLog.class));
    }

    @Test
    void aLostRaceWritesNoAuditRowAndSurfacesTheCurrentState() {
        when(projects.compareAndSetStatusReportPoc(7L, 2L, 0)).thenReturn(0);
        PocRejection rejection = assertThrows(PocRejection.class, () -> writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL));
        assertEquals(409, rejection.getStatusCode().value());
        assertEquals("VERSION_CONFLICT", rejection.getCode());
        assertNotNull(rejection.getCurrent());
        verifyNoInteractions(audit);
    }

    @Test
    void clearingUsesTheClearStatementAndAuditsANullNewPoc() {
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", 3);
        when(projects.compareAndClearStatusReportPoc(7L, 3)).thenReturn(1);

        writer.change(7L, 3, null, null /* the system */, PocChangeReason.USER_DEACTIVATED);

        verify(projects).compareAndClearStatusReportPoc(7L, 3);
        verify(projects, never()).compareAndSetStatusReportPoc(anyLong(), anyLong(), anyInt());
        org.mockito.ArgumentCaptor<AuditLog> captor = org.mockito.ArgumentCaptor.forClass(AuditLog.class);
        verify(audit).save(captor.capture());
        assertNull(captor.getValue().getActor(), "an automatic clear has no human actor");
        assertEquals("{\"statusReportPocId\":2,\"statusReportPocName\":\"Ravi Kumar\",\"version\":3}", captor.getValue().getBeforeValue());
        assertEquals("{\"statusReportPocId\":null,\"statusReportPocName\":null,\"version\":4,\"reason\":\"USER_DEACTIVATED\"}",
                captor.getValue().getAfterValue());
    }

    @Test
    void theSamePocIsANoOp() {
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL);
        verify(projects, never()).compareAndSetStatusReportPoc(anyLong(), anyLong(), anyInt());
        verifyNoInteractions(audit);
        verifyNoInteractions(events);
    }

    // ------------------------------------------------------------------------------ Story 2: the PocChanged event

    @Test
    void aRealChangePublishesExactlyOnePocChangedWithEverythingResolvedBeforeCommit() {
        project.setCode("PX");
        project.setName("Apollo");
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", 1);
        AppUser asha = user(3L, "Asha Rao");
        when(users.findById(3L)).thenReturn(Optional.of(asha));
        when(projects.compareAndSetStatusReportPoc(7L, 3L, 1)).thenReturn(1);

        writer.change(7L, 1, 3L, actor, PocChangeReason.MANUAL);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.times(1)).publishEvent(captor.capture());
        assertEquals(new PocChanged(7L, "PX", "Apollo", 2L, 3L, 1L, "Priya Nair", PocChangeReason.MANUAL, null, "Ravi Kumar"), captor.getValue());
    }

    @Test
    void clearingAlsoPublishesWithANullNewPoc() {
        project.setCode("PX");
        project.setName("Apollo");
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", 3);
        when(projects.compareAndClearStatusReportPoc(7L, 3)).thenReturn(1);

        writer.change(7L, 3, null, actor, PocChangeReason.MANUAL);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        assertEquals(new PocChanged(7L, "PX", "Apollo", 2L, null, 1L, "Priya Nair", PocChangeReason.MANUAL, null, "Ravi Kumar"), captor.getValue());
    }

    @Test
    void clearingAnAlreadyEmptyProjectIsANoOpWithNoAuditAndNoEvent() {
        writer.change(7L, 0, null, actor, PocChangeReason.MANUAL);   // the project has no POC (setUp)
        verify(projects, never()).compareAndClearStatusReportPoc(anyLong(), anyInt());
        verifyNoInteractions(audit);
        verifyNoInteractions(events);
    }

    @Test
    void aLostRaceAndAFailedAuditPublishNothing() {
        when(projects.compareAndSetStatusReportPoc(7L, 2L, 0)).thenReturn(0);
        assertThrows(PocRejection.class, () -> writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL));
        verifyNoInteractions(events);

        when(projects.compareAndSetStatusReportPoc(7L, 2L, 0)).thenReturn(1);
        when(audit.save(any(AuditLog.class))).thenThrow(new IllegalStateException("audit table unavailable"));
        assertThrows(IllegalStateException.class, () -> writer.change(7L, 0, 2L, actor, PocChangeReason.MANUAL));
        verifyNoInteractions(events);
    }

    @Test
    void theAutomaticClearHasNoActorOnTheEvent() {
        ReflectionTestUtils.setField(project, "statusReportPocId", 2L);
        when(projects.compareAndClearStatusReportPoc(7L, 0)).thenReturn(1);
        writer.change(7L, 0, null, null, PocChangeReason.USER_DEACTIVATED);
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(captor.capture());
        PocChanged e = (PocChanged) captor.getValue();
        assertNull(e.actorId());
        assertNull(e.actorName());
    }

    // ------------------------------------------------------------------------------ Story 3: clearIfStillPoc

    private void pocIs(long userId, int version) {
        project.setCode("PX");
        project.setName("Apollo");
        project.setPm(user(9L, "The PM"));
        ReflectionTestUtils.setField(project, "statusReportPocId", userId);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", version);
    }

    @Test
    void clearIfStillPocClearsWithTheCurrentVersionAuditsTheReasonAndPublishesOnce() {
        pocIs(2L, 4);
        when(projects.compareAndClearStatusReportPoc(7L, 4)).thenReturn(1);

        assertTrue(writer.clearIfStillPoc(7L, 2L, actor, PocChangeReason.ALLOCATION_REMOVED));

        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(audit).save(row.capture());
        assertEquals(actor, row.getValue().getActor());
        assertEquals("{\"statusReportPocId\":2,\"statusReportPocName\":\"Ravi Kumar\",\"version\":4}", row.getValue().getBeforeValue());
        assertEquals("{\"statusReportPocId\":null,\"statusReportPocName\":null,\"version\":5,\"reason\":\"ALLOCATION_REMOVED\"}",
                row.getValue().getAfterValue());
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.times(1)).publishEvent(event.capture());
        assertEquals(new PocChanged(7L, "PX", "Apollo", 2L, null, 1L, "Priya Nair", PocChangeReason.ALLOCATION_REMOVED, 9L, "Ravi Kumar"),
                event.getValue());
    }

    @Test
    void theSystemIsTheAuditActorWhenNoPersonTriggeredIt() {
        pocIs(2L, 0);
        when(projects.compareAndClearStatusReportPoc(7L, 0)).thenReturn(1);
        assertTrue(writer.clearIfStillPoc(7L, 2L, null, PocChangeReason.PROJECT_CLOSED));
        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(audit).save(row.capture());
        assertNull(row.getValue().getActor());
    }

    @Test
    void itDoesNothingWhenThePocIsAlreadySomeoneElseOrEmpty() {
        pocIs(3L, 4);                                                                    // POC is Asha, we were asked about Ravi
        assertEquals(false, writer.clearIfStillPoc(7L, 2L, actor, PocChangeReason.USER_DEACTIVATED));
        ReflectionTestUtils.setField(project, "statusReportPocId", null);
        assertEquals(false, writer.clearIfStillPoc(7L, 2L, actor, PocChangeReason.USER_DEACTIVATED));
        verify(projects, never()).compareAndClearStatusReportPoc(anyLong(), anyInt());
        verifyNoInteractions(audit);
        verifyNoInteractions(events);
    }

    @Test
    void aLostRaceWritesNoAuditRowAndPublishesNothing() {
        pocIs(2L, 4);
        when(projects.compareAndClearStatusReportPoc(7L, 4)).thenReturn(0);              // the version moved under us
        assertEquals(false, writer.clearIfStillPoc(7L, 2L, actor, PocChangeReason.ALLOCATION_ENDED));
        verifyNoInteractions(audit);
        verifyNoInteractions(events);
    }

    @Test
    void anAuditFailureFailsTheClearAndPublishesNothing() {
        pocIs(2L, 4);
        when(projects.compareAndClearStatusReportPoc(7L, 4)).thenReturn(1);
        when(audit.save(any(AuditLog.class))).thenThrow(new IllegalStateException("audit table unavailable"));
        assertThrows(IllegalStateException.class, () -> writer.clearIfStillPoc(7L, 2L, actor, PocChangeReason.NOT_ALLOCATED));
        verifyNoInteractions(events);
    }

    @Test
    void clearIfStillPocJoinsTheCallersTransactionAndNeverStartsItsOwn() throws Exception {
        var method = PocWriter.class.getMethod("clearIfStillPoc", Long.class, Long.class, AppUser.class, PocChangeReason.class);
        Transactional tx = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);
        assertNotNull(tx);
        assertEquals(org.springframework.transaction.annotation.Propagation.REQUIRED, tx.propagation());
    }
}
