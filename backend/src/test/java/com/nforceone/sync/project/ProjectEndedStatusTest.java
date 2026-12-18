package com.nforceone.sync.project;

import com.nforceone.sync.config.BusinessClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** SYNC-924: saving an end date that is today or past completes the project at once. */
class ProjectEndedStatusTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);
    ProjectService service = new ProjectService(null, null, null, null, null, null, null, null);

    ProjectEndedStatusTest() {
        service.setClock(new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-12-16T19:00:00Z"), ZoneOffset.UTC)));   // 17-12 01:00 IST
    }

    @Test
    void anEndDateOfTodayOrEarlierCompletesAnOpenProject() {
        assertEquals(Project.Status.COMPLETED, service.endedStatus(Project.Status.ACTIVE, TODAY));
        assertEquals(Project.Status.COMPLETED, service.endedStatus(Project.Status.ON_HOLD, TODAY.minusDays(5)));
    }

    @Test
    void aFutureOrMissingEndDateChangesNothing() {
        assertEquals(Project.Status.ACTIVE, service.endedStatus(Project.Status.ACTIVE, TODAY.plusDays(1)));
        assertEquals(Project.Status.ACTIVE, service.endedStatus(Project.Status.ACTIVE, null));
    }

    @Test
    void anInactiveOrCompletedProjectIsLeftAsItIs() {
        assertEquals(Project.Status.INACTIVE, service.endedStatus(Project.Status.INACTIVE, TODAY));
        assertEquals(Project.Status.COMPLETED, service.endedStatus(Project.Status.COMPLETED, TODAY));
    }

    @Test
    void withoutAClockNothingChanges() {
        ProjectService bare = new ProjectService(null, null, null, null, null, null, null, null);
        assertEquals(Project.Status.ACTIVE, bare.endedStatus(Project.Status.ACTIVE, TODAY));
    }
}
