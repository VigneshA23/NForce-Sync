package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.SprintPlanDto;
import com.nforceone.sync.statusreport.dto.SprintRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The sprint plan: who may change it (only the project's own PM), every rule with its message, closed projects, and the audit trail. */
class SprintPlanServiceTest {

    final AppUserRepository users = mock(AppUserRepository.class);
    final ProjectRepository projects = mock(ProjectRepository.class);
    final AuditLogRepository audit = mock(AuditLogRepository.class);
    final InMemorySprintPlanStore store = new InMemorySprintPlanStore();
    final BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-26T05:00:00Z"), ZoneOffset.UTC));
    final StatusReportPocPolicy policy = new StatusReportPocPolicy(users, projects, mock(AllocationRepository.class), clock);
    final SprintPlanService service = new SprintPlanService(policy, store, audit, clock, JsonMapper.builder().build());

    final AppUser pm = user(3, "PM One", "pm1@example.test", AppUser.Role.PM);
    final AppUser otherPm = user(4, "PM Two", "pm2@example.test", AppUser.Role.PM);
    final AppUser admin = user(5, "Admin", "admin@example.test", AppUser.Role.ADMIN);
    final AppUser superAdmin = user(6, "Super", "super@example.test", AppUser.Role.SUPERADMIN);
    final AppUser employee = user(7, "Emp", "emp@example.test", AppUser.Role.EMPLOYEE);
    final Project project = project(10, pm, Project.Status.ACTIVE);

    SprintPlanServiceTest() {
        when(projects.findById(anyLong())).thenAnswer(i -> (Long) i.getArgument(0) == 10L ? Optional.of(project) : Optional.empty());
    }

    private AppUser user(long id, String name, String email, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setEmail(email);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        when(users.findByEmailAndDeletedAtIsNull(email)).thenReturn(Optional.of(u));
        return u;
    }

    private static Project project(long id, AppUser pm, Project.Status status) {
        Project p = new Project();
        p.setId(id);
        p.setCode("P" + id);
        p.setName("Alpha Platform");
        p.setStatus(status);
        p.setStartDate(LocalDate.of(2026, 11, 2));
        p.setPm(pm);
        return p;
    }

    private static SprintRequest dates(String start, String end) { return new SprintRequest(start, end); }

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static PocRejection rejection(Executable e) { return (PocRejection) assertThrows(PocRejection.class, e); }

    /* ---------------------------------------------------------------------------------------------------- who may */

    @Test
    void onlyTheProjectsOwnPmMayReadOrChangeThePlan_everyoneElseGetsTheSame403() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13"));
        for (AppUser no : new AppUser[]{otherPm, admin, superAdmin, employee}) {
            assertStatus(403, () -> service.get(no.getEmail(), 10L));
            assertStatus(403, () -> service.save(no.getEmail(), 10L, 2, dates("2026-11-16", "2026-11-27")));
            assertStatus(403, () -> service.remove(no.getEmail(), 10L, 1));
        }
        assertEquals(1, store.list(10L).size(), "nothing was changed by the refused calls");
        assertStatus(403, () -> service.get(pm.getEmail(), 999L));    // an unknown project is the same answer
        assertStatus(401, () -> service.get("nobody@example.test", 10L));
    }

    @Test
    void anAdminWhoIsNamedAsTheProjectsPmStillCannot_andAnInactivePmCannot() {
        project.setPm(admin);
        assertStatus(403, () -> service.get(admin.getEmail(), 10L));
        project.setPm(pm);
        pm.setStatus(AppUser.Status.INACTIVE);
        assertStatus(403, () -> service.get(pm.getEmail(), 10L));
    }

    @Test
    void theAuthorizationAnswerComesBeforeAnythingAboutTheBody() {
        assertStatus(403, () -> service.save(otherPm.getEmail(), 10L, 1, null));
        assertStatus(400, () -> service.save(pm.getEmail(), 10L, 1, null));
    }

    /* ----------------------------------------------------------------------------------------------- reading/saving */

    @Test
    void theReadAnswersTheProjectStartAndTheSprintsInNumberOrder() {
        service.save(pm.getEmail(), 10L, 4, dates("2026-11-30", "2026-12-11"));
        SprintPlanDto plan = service.save(pm.getEmail(), 10L, 3, dates("2026-11-02", "2026-11-27"));
        assertEquals(List.of(3, 4), plan.sprints().stream().map(s -> s.number()).toList());
        SprintPlanDto read = service.get(pm.getEmail(), 10L);
        assertEquals(10L, read.projectId());
        assertEquals("Alpha Platform", read.projectName());
        assertEquals("ACTIVE", read.projectStatus());
        assertEquals(LocalDate.of(2026, 11, 2), read.projectStartDate());
        assertEquals(false, read.closed());
        assertEquals(LocalDate.of(2026, 11, 2), read.sprints().get(0).startDate());
        assertEquals(pm.getId(), store.createdBy.get("10:3"));
    }

    @Test
    void savingAnExistingNumberChangesThatSprint() {
        service.save(pm.getEmail(), 10L, 3, dates("2026-11-02", "2026-11-13"));
        SprintPlanDto changed = service.save(pm.getEmail(), 10L, 3, dates("2026-11-03", "2026-11-20"));
        assertEquals(1, changed.sprints().size());
        assertEquals(LocalDate.of(2026, 11, 20), changed.sprints().get(0).endDate());
        // a sprint may be edited without tripping over its OWN old dates
        assertEquals(1, service.save(pm.getEmail(), 10L, 3, dates("2026-11-03", "2026-11-21")).sprints().size());
    }

    /* --------------------------------------------------------------------------------------------------------- rules */

    @Test
    void theSprintNumberIsAWholeNumberFrom1To999() {
        for (Integer bad : new Integer[]{0, -1, 1000, null}) {
            PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, bad, dates("2026-11-02", "2026-11-13")));
            assertEquals(422, r.getStatusCode().value());
            assertEquals(SprintPlanService.BAD_NUMBER, r.getCode());
            assertEquals("Sprint number must be a whole number from 1 to 999", r.getReason());
        }
        service.save(pm.getEmail(), 10L, 999, dates("2026-11-02", "2026-11-13"));   // the limit itself is fine
        assertEquals(1, store.list(10L).size());
    }

    @Test
    void bothDatesMustBeRealDates() {
        for (SprintRequest bad : new SprintRequest[]{dates(null, "2026-11-13"), dates("2026-11-02", null), dates("", ""), dates("tomorrow", "2026-11-13"),
                dates("2026-02-30", "2026-03-10"), dates("13-11-2026", "20-11-2026")}) {
            PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 1, bad));
            assertEquals(SprintPlanService.BAD_DATES, r.getCode());
            assertEquals("Sprint start and end must be valid dates", r.getReason());
        }
    }

    @Test
    void theEndCannotBeBeforeTheStart_andOneDayIsFine() {
        PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 1, dates("2026-11-10", "2026-11-09")));
        assertEquals(SprintPlanService.END_BEFORE_START, r.getCode());
        assertEquals("Sprint end cannot be before the sprint start", r.getReason());
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-10", "2026-11-10"));
    }

    @Test
    void aSprintIsAtMostSixtyDaysCountingBothEnds() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-12-31"));       // exactly 60 days
        PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 2, dates("2027-01-01", "2027-03-02")));   // 61 days
        assertEquals(SprintPlanService.TOO_LONG, r.getCode());
        assertEquals("A sprint cannot be longer than 60 days", r.getReason());
    }

    @Test
    void aSprintCannotStartBeforeTheProject() {
        PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 3, dates("2026-11-01", "2026-11-13")));
        assertEquals(SprintPlanService.BEFORE_PROJECT, r.getCode());
        assertEquals("Sprint 3 cannot start (01-11-2026) before the project starts (02-11-2026).", r.getReason());
        service.save(pm.getEmail(), 10L, 3, dates("2026-11-02", "2026-11-13"));       // the project's first day is fine
    }

    @Test
    void sprintsOfAProjectCannotOverlap_butDaysNextToEachOtherAreFine() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13"));
        PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 2, dates("2026-11-13", "2026-11-27")));      // shares 13 Nov
        assertEquals(SprintPlanService.OVERLAP, r.getCode());
        assertEquals("Sprint 2 (13-11-2026 to 27-11-2026) overlaps sprint 1 (02-11-2026 to 13-11-2026). Change the dates, or remove that sprint first.", r.getReason());
        assertEquals(422, r.getStatusCode().value());
        rejection(() -> service.save(pm.getEmail(), 10L, 2, dates("2026-11-05", "2026-11-09")));                         // inside sprint 1
        rejection(() -> service.save(pm.getEmail(), 10L, 2, dates("2026-11-01", "2026-11-30")));                         // around it (also before the project start: either is a 422)
        service.save(pm.getEmail(), 10L, 2, dates("2026-11-14", "2026-11-27"));                                           // the next day: fine
        assertEquals(2, store.list(10L).size());
        // moving sprint 2 back over sprint 1 is refused too
        rejection(() -> service.save(pm.getEmail(), 10L, 2, dates("2026-11-12", "2026-11-27")));
        assertEquals(LocalDate.of(2026, 11, 14), store.list(10L).get(1).startDate(), "a refused save changes nothing");
    }

    /* ------------------------------------------------------------------------------------------------ closed / remove */

    @Test
    void aClosedProjectsPlanIsReadOnly_butAnOnHoldOneIsNot() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13"));
        project.setStatus(Project.Status.ON_HOLD);
        service.save(pm.getEmail(), 10L, 2, dates("2026-11-16", "2026-11-27"));
        for (Project.Status closed : new Project.Status[]{Project.Status.COMPLETED, Project.Status.INACTIVE}) {
            project.setStatus(closed);
            PocRejection r = rejection(() -> service.save(pm.getEmail(), 10L, 3, dates("2026-12-01", "2026-12-11")));
            assertEquals(PocRejection.PROJECT_CLOSED, r.getCode());
            assertEquals("This project is closed; its sprint plan can no longer be changed", r.getReason());
            assertEquals(PocRejection.PROJECT_CLOSED, rejection(() -> service.remove(pm.getEmail(), 10L, 1)).getCode());
            SprintPlanDto read = service.get(pm.getEmail(), 10L);                   // still readable
            assertTrue(read.closed());
            assertEquals(2, read.sprints().size());
        }
        // closed is judged before the dates are
        assertEquals(PocRejection.PROJECT_CLOSED, rejection(() -> service.save(pm.getEmail(), 10L, 0, dates("x", "y"))).getCode());
    }

    @Test
    void removingASprintTakesItOutAndAnUnknownNumberIsA404() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13"));
        service.save(pm.getEmail(), 10L, 2, dates("2026-11-16", "2026-11-27"));
        SprintPlanDto left = service.remove(pm.getEmail(), 10L, 1);
        assertEquals(List.of(2), left.sprints().stream().map(s -> s.number()).toList());
        ResponseStatusException gone = assertThrows(ResponseStatusException.class, () -> service.remove(pm.getEmail(), 10L, 1));
        assertEquals(404, gone.getStatusCode().value());
        assertEquals("Sprint not found", gone.getReason());
        assertStatus(404, () -> service.remove(pm.getEmail(), 10L, null));
    }

    /* -------------------------------------------------------------------------------------------------------- audit */

    @Test
    void everyChangeWritesAnAuditRowWithBeforeAndAfter_andARefusedOneWritesNone() {
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13"));
        service.save(pm.getEmail(), 10L, 1, dates("2026-11-03", "2026-11-14"));
        service.remove(pm.getEmail(), 10L, 1);
        rejection(() -> service.save(pm.getEmail(), 10L, 0, dates("2026-11-02", "2026-11-13")));
        assertStatus(403, () -> service.save(otherPm.getEmail(), 10L, 1, dates("2026-11-02", "2026-11-13")));

        ArgumentCaptor<AuditLog> saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(audit, times(3)).save(saved.capture());
        List<AuditLog> rows = saved.getAllValues();
        assertEquals(SprintPlanService.AUDIT_SET, rows.get(0).getAction());
        assertNull(rows.get(0).getBeforeValue(), "a new sprint has no before");
        assertTrue(rows.get(0).getAfterValue().contains("\"sprintNumber\":1") && rows.get(0).getAfterValue().contains("2026-11-13"));
        assertEquals(SprintPlanService.AUDIT_SET, rows.get(1).getAction());
        assertTrue(rows.get(1).getBeforeValue().contains("2026-11-13") && rows.get(1).getAfterValue().contains("2026-11-14"));
        assertEquals(SprintPlanService.AUDIT_REMOVED, rows.get(2).getAction());
        assertTrue(rows.get(2).getBeforeValue().contains("2026-11-14"));
        assertNull(rows.get(2).getAfterValue());
        for (AuditLog row : rows) {
            assertEquals("PROJECT", row.getEntityType());
            assertEquals(10L, row.getEntityId());
            assertEquals(pm.getId(), row.getActor().getId());
        }
        org.mockito.Mockito.verifyNoMoreInteractions(audit);
    }
}
