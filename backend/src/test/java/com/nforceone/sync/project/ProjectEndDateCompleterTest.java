package com.nforceone.sync.project;

import com.nforceone.sync.config.BusinessClock;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SYNC-924: a project becomes COMPLETED on its configured end date itself. */
class ProjectEndDateCompleterTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

    ProjectRepository projects = mock(ProjectRepository.class);
    PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-12-16T19:00:00Z"), ZoneOffset.UTC));   // 17-12 01:00 IST
    ProjectEndDateCompleter completer = new ProjectEndDateCompleter(projects, clock, tx);

    static Project project(long id, Project.Status status, LocalDate end) {
        Project p = new Project();
        p.setId(id);
        p.setStatus(status);
        p.setEndDate(end);
        return p;
    }

    @Test
    void aProjectWhoseEndDateIsTodayIsCompletedOnThatDay() {
        Project p = project(1, Project.Status.ACTIVE, TODAY);
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenReturn(List.of(p));
        when(projects.findById(1L)).thenReturn(Optional.of(p));

        assertEquals(1, completer.complete(TODAY));

        assertEquals(Project.Status.COMPLETED, p.getStatus());
        verify(projects).save(p);
    }

    @Test
    void anOnHoldProjectPastItsEndDateIsCompletedToo() {
        Project p = project(2, Project.Status.ON_HOLD, TODAY.minusDays(3));
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenReturn(List.of(p));
        when(projects.findById(2L)).thenReturn(Optional.of(p));
        assertEquals(1, completer.complete(TODAY));
        assertEquals(Project.Status.COMPLETED, p.getStatus());
    }

    @Test
    void aProjectThatChangedOrWhoseEndDateMovedBetweenTheListAndTheUpdateIsLeftAlone() {
        Project listed = project(3, Project.Status.ACTIVE, TODAY);
        Project reread = project(3, Project.Status.ACTIVE, TODAY.plusDays(10));      // an Admin pushed the end date out meanwhile
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenReturn(List.of(listed));
        when(projects.findById(3L)).thenReturn(Optional.of(reread));
        assertEquals(0, completer.complete(TODAY));
        assertEquals(Project.Status.ACTIVE, reread.getStatus());
        verify(projects, never()).save(any(Project.class));
    }

    @Test
    void nothingDueMeansNothingIsTouched() {
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenReturn(List.of());
        assertEquals(0, completer.complete(TODAY));
        verify(projects, never()).save(any(Project.class));
    }

    @Test
    void oneFailureDoesNotStopTheOthers() {
        Project bad = project(4, Project.Status.ACTIVE, TODAY);
        Project good = project(5, Project.Status.ACTIVE, TODAY);
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenReturn(List.of(bad, good));
        when(projects.findById(4L)).thenReturn(Optional.of(bad));
        when(projects.findById(5L)).thenReturn(Optional.of(good));
        doThrow(new IllegalStateException("db down")).when(projects).save(bad);
        assertEquals(1, completer.complete(TODAY));
        assertEquals(Project.Status.COMPLETED, good.getStatus());
    }

    @Test
    void runUsesTheBusinessDayAndNeverThrows() {
        when(projects.findByStatusInAndEndDateLessThanEqual(ProjectEndDateCompleter.OPEN, TODAY)).thenThrow(new IllegalStateException("down"));
        completer.run("test");     // logged, not thrown
    }
}
