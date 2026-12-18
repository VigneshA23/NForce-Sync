package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The Story 3 clearing logic with every collaborator mocked: when it clears, when it must not, what reason it records, how it
 * behaves after a lost race, and that it never starts a transaction of its own. The real SQL, the shared definition of "allocated
 * today" and the rollback behaviour are covered by the database-backed tests.
 *
 * <p>"Today" is fixed at 00:30 IST on 2026-11-25, which is still 24 November in UTC: a JVM-zone implementation would see the
 * wrong day.
 */
class PocAutoClearerTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
    static final long PROJECT = 7L, RAVI = 2L, ASHA = 3L;

    ProjectRepository projects = mock(ProjectRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);
    PocWriter writer = mock(PocWriter.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    PocValidity validity = new PocValidity(allocations, clock);
    PocAutoClearer clearer = new PocAutoClearer(projects, users, writer, validity);

    AppUser admin = person(8L, "Ada Admin", AppUser.Status.ACTIVE);
    Project project = new Project();

    static AppUser person(long id, String name, AppUser.Status status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setStatus(status);
        return u;
    }

    PocAutoClearerTest() {
        project.setId(PROJECT);
        project.setStatus(Project.Status.ACTIVE);
        setPoc(RAVI);
        when(projects.findById(PROJECT)).thenReturn(Optional.of(project));
    }

    void setPoc(Long id) {
        ReflectionTestUtils.setField(project, "statusReportPocId", id);
        ReflectionTestUtils.setField(project, "statusReportPocVersion", 3);
    }

    // ------------------------------------------------------------------------------ an allocation changed

    @Test
    void clearsWhenThePocHasNoAllocationRowCoveringTodayAfterTheChange() {
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(false);
        when(writer.clearIfStillPoc(PROJECT, RAVI, admin, PocChangeReason.ALLOCATION_REMOVED)).thenReturn(true);

        assertTrue(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));

        verify(writer).clearIfStillPoc(PROJECT, RAVI, admin, PocChangeReason.ALLOCATION_REMOVED);
    }

    @Test
    void doesNotClearWhenAnyRowStillCoversToday_soAPercentageOnlyEditOrAReplacementRowKeepsThePoc() {
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(true);
        assertFalse(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verifyNoInteractions(writer);
    }

    @Test
    void judgesTheBusinessDayNotTheJvmDay() {
        // 00:30 IST on the 25th is still the 24th in UTC: only the 25th is allocated, so a UTC "today" would wrongly clear
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(true);
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY.minusDays(1))).thenReturn(false);
        assertFalse(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verify(allocations).isAllocatedOn(PROJECT, RAVI, TODAY);
        verify(allocations, never()).isAllocatedOn(eq(PROJECT), eq(RAVI), eq(TODAY.minusDays(1)));
    }

    @Test
    void doesNothingWhenThePersonWhoseAllocationChangedIsNotThePoc() {
        assertFalse(clearer.onAllocationChanged(ASHA, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verifyNoInteractions(writer);
        verifyNoInteractions(allocations);
    }

    @Test
    void doesNothingWhenTheProjectHasNoPoc() {
        setPoc(null);
        assertFalse(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verifyNoInteractions(writer);
    }

    @Test
    void aLostRaceIsRetriedAfterReReadingAndAnotherPersonBeingPocEndsIt() {
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(false);
        // first attempt loses; before the second read the POC has become Asha, so there is nothing left to do for Ravi
        when(writer.clearIfStillPoc(PROJECT, RAVI, admin, PocChangeReason.ALLOCATION_REMOVED)).thenAnswer(inv -> {
            setPoc(ASHA);
            return false;
        });
        assertFalse(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verify(writer, times(1)).clearIfStillPoc(anyLong(), anyLong(), any(), any());
    }

    @Test
    void aLostRaceThatLeavesTheSamePocIsRetriedAndThenSucceeds() {
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(false);
        when(writer.clearIfStillPoc(PROJECT, RAVI, admin, PocChangeReason.ALLOCATION_REMOVED)).thenReturn(false, true);
        assertTrue(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verify(writer, times(2)).clearIfStillPoc(PROJECT, RAVI, admin, PocChangeReason.ALLOCATION_REMOVED);
    }

    @Test
    void givesUpAfterTheBoundedNumberOfAttempts() {
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(false);
        when(writer.clearIfStillPoc(anyLong(), anyLong(), any(), any())).thenReturn(false);
        assertFalse(clearer.onAllocationChanged(RAVI, PROJECT, PocChangeReason.ALLOCATION_REMOVED, admin));
        verify(writer, times(PocAutoClearer.MAX_ATTEMPTS)).clearIfStillPoc(anyLong(), anyLong(), any(), any());
    }

    // ------------------------------------------------------------------------------ a user left

    @Test
    void aUserWhoIsPocOfSeveralProjectsIsClearedFromEachInAscendingProjectIdOrder() {
        Project p5 = projectWithPoc(5L, RAVI);
        Project p9 = projectWithPoc(9L, RAVI);
        when(projects.findProjectIdsWherePocIs(RAVI)).thenReturn(List.of(5L, 9L));            // the query orders by id
        when(projects.findById(5L)).thenReturn(Optional.of(p5));
        when(projects.findById(9L)).thenReturn(Optional.of(p9));
        when(writer.clearIfStillPoc(anyLong(), eq(RAVI), eq(null), eq(PocChangeReason.USER_DEACTIVATED))).thenReturn(true);

        assertEquals(2, clearer.onUserLeft(RAVI, PocChangeReason.USER_DEACTIVATED));

        InOrder order = inOrder(writer);
        order.verify(writer).clearIfStillPoc(5L, RAVI, null, PocChangeReason.USER_DEACTIVATED);
        order.verify(writer).clearIfStillPoc(9L, RAVI, null, PocChangeReason.USER_DEACTIVATED);
    }

    @Test
    void aUserWhoIsPocOfNothingClearsNothing() {
        when(projects.findProjectIdsWherePocIs(ASHA)).thenReturn(List.of());
        assertEquals(0, clearer.onUserLeft(ASHA, PocChangeReason.USER_DELETED));
        verifyNoInteractions(writer);
    }

    // ------------------------------------------------------------------------------ the project closed

    @Test
    void closingAProjectClearsItsPocWithTheProjectClosedReasonAndNoActor() {
        when(writer.clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.PROJECT_CLOSED)).thenReturn(true);
        assertTrue(clearer.onProjectClosed(PROJECT));
        verify(writer).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.PROJECT_CLOSED);
    }

    @Test
    void closingAProjectWithNoPocDoesNothing() {
        setPoc(null);
        assertFalse(clearer.onProjectClosed(PROJECT));
        verifyNoInteractions(writer);
    }

    // ------------------------------------------------------------------------------ the full re-check (daily job)

    private void pocIs(AppUser u) {
        setPoc(u.getId());
        when(users.findById(u.getId())).thenReturn(Optional.of(u));
    }

    @Test
    void aStillValidPocIsLeftAlone() {
        pocIs(person(RAVI, "Ravi", AppUser.Status.ACTIVE));
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(true);
        assertFalse(clearer.revalidate(PROJECT, TODAY));
        verifyNoInteractions(writer);
    }

    @Test
    void aPocOnAnOnHoldProjectStaysValid() {
        project.setStatus(Project.Status.ON_HOLD);
        pocIs(person(RAVI, "Ravi", AppUser.Status.ACTIVE));
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(true);
        assertFalse(clearer.revalidate(PROJECT, TODAY));
    }

    @Test
    void theReasonSaysWhichPartOfTheRuleFailed() {
        when(writer.clearIfStillPoc(anyLong(), anyLong(), any(), any())).thenReturn(true);
        // deleted (also inactive: deleted wins)
        AppUser deleted = person(RAVI, "Ravi", AppUser.Status.INACTIVE);
        deleted.setDeletedAt(java.time.OffsetDateTime.now());
        pocIs(deleted);
        clearer.revalidate(PROJECT, TODAY);
        verify(writer).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.USER_DELETED);

        pocIs(person(RAVI, "Ravi", AppUser.Status.INACTIVE));
        clearer.revalidate(PROJECT, TODAY);
        verify(writer).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.USER_DEACTIVATED);

        project.setStatus(Project.Status.COMPLETED);
        pocIs(person(RAVI, "Ravi", AppUser.Status.ACTIVE));
        clearer.revalidate(PROJECT, TODAY);
        verify(writer, never()).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.PROJECT_CLOSED);   // SYNC-922: a closed project keeps its POC

        project.setStatus(Project.Status.ACTIVE);
        when(allocations.isAllocatedOn(PROJECT, RAVI, TODAY)).thenReturn(false);
        when(allocations.existsEndedBefore(PROJECT, RAVI, TODAY)).thenReturn(true);       // their window simply ran out
        clearer.revalidate(PROJECT, TODAY);
        verify(writer).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.ALLOCATION_ENDED);

        when(allocations.existsEndedBefore(PROJECT, RAVI, TODAY)).thenReturn(false);      // no such history at all
        clearer.revalidate(PROJECT, TODAY);
        verify(writer).clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.NOT_ALLOCATED);
    }

    @Test
    void aLostRaceInTheReCheckReReadsAndDoesNotWriteAnythingItself() {
        pocIs(person(RAVI, "Ravi", AppUser.Status.INACTIVE));
        when(writer.clearIfStillPoc(PROJECT, RAVI, null, PocChangeReason.USER_DEACTIVATED)).thenAnswer(inv -> {
            setPoc(null);                // the PM (or another instance) cleared it first
            return false;
        });
        assertFalse(clearer.revalidate(PROJECT, TODAY));
        verify(writer, times(1)).clearIfStillPoc(anyLong(), anyLong(), any(), any());   // re-read found no POC: no second try
    }

    @Test
    void aProjectWithNoPocIsSkipped() {
        setPoc(null);
        assertFalse(clearer.revalidate(PROJECT, TODAY));
        verifyNoInteractions(writer);
        verifyNoInteractions(users);
    }

    // ------------------------------------------------------------------------------ transaction behaviour

    @Test
    void itJoinsTheCallersTransactionAndNeverStartsItsOwn() {
        Transactional tx = AnnotatedElementUtils.findMergedAnnotation(PocAutoClearer.class, Transactional.class);
        assertNotNull(tx);
        assertEquals(Propagation.REQUIRED, tx.propagation());
        assertFalse(tx.readOnly());
    }

    private static Project projectWithPoc(long id, long pocId) {
        Project p = new Project();
        p.setId(id);
        p.setStatus(Project.Status.ACTIVE);
        ReflectionTestUtils.setField(p, "statusReportPocId", pocId);
        ReflectionTestUtils.setField(p, "statusReportPocVersion", 0);
        return p;
    }
}
