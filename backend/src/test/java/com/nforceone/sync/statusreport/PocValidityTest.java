package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The one validity rule: what it checks, in what order, and that "today" is the business day. */
class PocValidityTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    AllocationRepository allocations = mock(AllocationRepository.class);
    // 00:30 IST on the 25th = 19:00 UTC on the 24th
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    PocValidity validity = new PocValidity(allocations, clock);

    Project project = new Project();
    AppUser user = new AppUser();

    PocValidityTest() {
        project.setId(7L);
        project.setStatus(Project.Status.ACTIVE);
        user.setId(2L);
        user.setStatus(AppUser.Status.ACTIVE);
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(true);
    }

    @Test
    void anActiveAllocatedPersonOnAnActiveProjectIsValid() {
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));
        assertEquals(Optional.empty(), validity.personFailure(project, user, TODAY));
    }

    @Test
    void everyProjectStatusKeepsItsPoc_butOnlyAnActiveOneCanBeFiledFor_SYNC922() {
        project.setStatus(Project.Status.ON_HOLD);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));
        assertFalse(validity.isFilingValid(project, user, TODAY));
        project.setStatus(Project.Status.COMPLETED);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));
        assertFalse(validity.isFilingValid(project, user, TODAY));
        project.setStatus(Project.Status.INACTIVE);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));
        assertFalse(validity.isFilingValid(project, user, TODAY));
        // the person-level half says nothing about the project's status
        assertEquals(Optional.empty(), validity.personFailure(project, user, TODAY));
        // a closed project does not ask for the allocation any more: the POC stays
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(false);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));
    }

    @Test
    void aProjectIsNotFiledForFromItsEndDateEvenBeforeItsStatusIsSwitched_SYNC924() {
        project.setEndDate(TODAY);
        assertFalse(validity.isFilingValid(project, user, TODAY), "the end date itself is already closed for filing");
        when(allocations.isAllocatedOn(7L, 2L, TODAY.minusDays(1))).thenReturn(true);
        assertTrue(validity.isFilingValid(project, user, TODAY.minusDays(1)));
        project.setEndDate(TODAY.plusDays(1));
        assertTrue(validity.isFilingValid(project, user, TODAY));
        project.setEndDate(null);
        assertTrue(validity.isFilingValid(project, user, TODAY));
    }

    @Test
    void failuresAreReportedInTheDocumentedOrder() {
        user.setDeletedAt(OffsetDateTime.now());
        user.setStatus(AppUser.Status.INACTIVE);
        project.setStatus(Project.Status.COMPLETED);
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(false);
        assertEquals(Optional.of(PocValidity.Failure.USER_DELETED), validity.failure(project, user, TODAY));
        user.setDeletedAt(null);
        assertEquals(Optional.of(PocValidity.Failure.USER_INACTIVE), validity.failure(project, user, TODAY));
        user.setStatus(AppUser.Status.ACTIVE);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY));     // SYNC-922: closed = kept, whatever the allocation
        project.setStatus(Project.Status.ACTIVE);
        assertEquals(Optional.of(PocValidity.Failure.NOT_ALLOCATED), validity.failure(project, user, TODAY));
    }

    @Test
    void anInactiveOrDeletedPersonIsJudgedBeforeTheAllocationIsEvenLookedAt() {
        user.setStatus(AppUser.Status.INACTIVE);
        assertEquals(Optional.of(PocValidity.Failure.USER_INACTIVE), validity.personFailure(project, user, TODAY));
        org.mockito.Mockito.verifyNoMoreInteractions(allocations);   // only the setUp stubbing; no query was made
    }

    // ---- the FILING rule: the retention rule plus "the project is ACTIVE" (an On Hold project keeps its POC but nobody files)

    @Test
    void filingNeedsAnActiveProjectWhileRetentionAlsoAcceptsOnHold() {
        assertTrue(validity.isFilingValid(project, user, TODAY));
        project.setStatus(Project.Status.ON_HOLD);
        assertEquals(Optional.empty(), validity.failure(project, user, TODAY), "retention keeps an On Hold POC");
        org.junit.jupiter.api.Assertions.assertFalse(validity.isFilingValid(project, user, TODAY), "but filing does not");
        project.setStatus(Project.Status.COMPLETED);
        org.junit.jupiter.api.Assertions.assertFalse(validity.isFilingValid(project, user, TODAY));
    }

    @Test
    void filingStillNeedsAnActiveAllocatedPerson() {
        user.setStatus(AppUser.Status.INACTIVE);
        org.junit.jupiter.api.Assertions.assertFalse(validity.isFilingValid(project, user, TODAY));
        user.setStatus(AppUser.Status.ACTIVE);
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(false);
        org.junit.jupiter.api.Assertions.assertFalse(validity.isFilingValid(project, user, TODAY));
    }

    @Test
    void todayIsTheBusinessDayNotTheJvmDay() {
        assertEquals(TODAY, validity.today());
        assertTrue(Instant.parse("2026-11-24T19:00:00Z").atZone(ZoneOffset.UTC).toLocalDate().isBefore(TODAY));
    }

    @Test
    void theAllocationQuestionIsAskedThroughTheOneSharedRepositoryMethod() {
        validity.allocatedOn(7L, 2L, TODAY);
        verify(allocations).isAllocatedOn(7L, 2L, TODAY);
    }
}
