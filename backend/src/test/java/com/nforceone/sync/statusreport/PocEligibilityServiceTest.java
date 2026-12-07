package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocEligibilityService.Eligibility;
import com.nforceone.sync.statusreport.PocEligibilityService.Reason;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who may file Status Reports for a project right now, as Project Status asks it: the FILING rule, whatever the flag says,
 * with the flag only reported back. Repositories are mocked; the validity rule is the real one on a fixed business day.
 */
class PocEligibilityServiceTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    ProjectRepository projects = mock(ProjectRepository.class);
    AppUserRepository users = mock(AppUserRepository.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    StatusReportPocProperties properties = new StatusReportPocProperties();
    PocEligibilityService service = new PocEligibilityService(projects, users, new PocValidity(allocations, clock), properties);

    Project project = project(7L, "ARENA", Project.Status.ACTIVE, 2L);
    AppUser poc = user(2L, "NF-00000002", "poc@example.test", AppUser.Role.EMPLOYEE);

    PocEligibilityServiceTest() {
        when(projects.findByCodeIgnoreCase("ARENA")).thenReturn(List.of(project));
        when(projects.findByCodeIgnoreCase("arena")).thenReturn(List.of(project));
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000002")).thenReturn(Optional.of(poc));
        when(users.findByEmailAndDeletedAtIsNull("poc@example.test")).thenReturn(Optional.of(poc));
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(true);
    }

    static Project project(long id, String code, Project.Status status, Long pocId) {
        Project p = new Project();
        p.setId(id);
        p.setCode(code);
        p.setStatus(status);
        ReflectionTestUtils.setField(p, "statusReportPocId", pocId);   // read-only mapping: no setter
        return p;
    }

    static AppUser user(long id, String code, String email, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setEmployeeCode(code);
        u.setEmail(email);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        return u;
    }

    private void assertAnswer(Reason reason, Eligibility e) {
        assertEquals(reason, e.reason());
        assertEquals(reason == Reason.OK, e.allowed());
    }

    // ---------------------------------------------------------------------------------------------- the rule

    @Test
    void theStoredPocWhoIsActiveAllocatedTodayOnAnActiveProjectIsOk() {
        assertAnswer(Reason.OK, service.check("NF-00000002", "poc@example.test", "ARENA"));
        assertAnswer(Reason.OK, service.check(null, "poc@example.test", "ARENA"));
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void aSuperAdminWhoIsThePocIsOkToo_noRoleIsExempt_andNoneIsExcluded() {
        poc.setRole(AppUser.Role.SUPERADMIN);
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));
        poc.setRole(AppUser.Role.ADMIN);
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void someoneWhoIsNotThePocIsNotPoc_evenAnAdminOrPmOrSuperAdmin() {
        AppUser other = user(3L, "NF-00000003", "other@example.test", AppUser.Role.SUPERADMIN);
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000003")).thenReturn(Optional.of(other));
        when(allocations.isAllocatedOn(7L, 3L, TODAY)).thenReturn(true);
        assertAnswer(Reason.NOT_POC, service.check("NF-00000003", null, "ARENA"));
        other.setRole(AppUser.Role.PM);
        assertAnswer(Reason.NOT_POC, service.check("NF-00000003", null, "ARENA"));
    }

    @Test
    void aProjectWithNoPocIsNoPoc() {
        ReflectionTestUtils.setField(project, "statusReportPocId", null);
        assertAnswer(Reason.NO_POC, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void anOnHoldAndAClosedProjectAreNotActive_evenForTheStoredPoc() {
        for (Project.Status s : new Project.Status[]{Project.Status.ON_HOLD, Project.Status.COMPLETED, Project.Status.INACTIVE}) {
            project.setStatus(s);
            assertAnswer(Reason.PROJECT_NOT_ACTIVE, service.check("NF-00000002", null, "ARENA"));
        }
    }

    @Test
    void aProjectThatIsNotActiveIsReportedBeforeWhoIsAsking_butAfterUnknowns() {
        project.setStatus(Project.Status.ON_HOLD);
        AppUser other = user(3L, "NF-00000003", "other@example.test", AppUser.Role.EMPLOYEE);
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000003")).thenReturn(Optional.of(other));
        assertAnswer(Reason.PROJECT_NOT_ACTIVE, service.check("NF-00000003", null, "ARENA"));
        assertAnswer(Reason.UNKNOWN_USER, service.check("NF-99999999", null, "ARENA"));
    }

    @Test
    void anInactiveAccountIsRefused() {
        poc.setStatus(AppUser.Status.INACTIVE);
        assertAnswer(Reason.USER_INACTIVE, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void aSoftDeletedAccountIsRefused_evenWhenItIsTheOnlyRowForThatCode() {
        poc.setDeletedAt(OffsetDateTime.now());
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000002")).thenReturn(Optional.empty());
        when(users.findAllByEmployeeCode("NF-00000002")).thenReturn(List.of(poc));
        assertAnswer(Reason.USER_INACTIVE, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void someoneNotAllocatedTodayIsRefused_andAnEndedAllocationCountsAsNotAllocated() {
        when(allocations.isAllocatedOn(7L, 2L, TODAY)).thenReturn(false);
        assertAnswer(Reason.NOT_ALLOCATED, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void todayIsTheBusinessDayNotTheServerDay() {
        // 00:30 IST on the 25th is still the 24th in UTC; the rule must be asked about the 25th
        when(allocations.isAllocatedOn(7L, 2L, LocalDate.of(2026, 11, 24))).thenReturn(false);
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));
    }

    // ---------------------------------------------------------------------------------------------- identity

    @Test
    void aRenamedEmailStillWorksBecauseTheEmployeeCodeComesFirst() {
        // the status-app still holds the old address; Sync has a new one for the same person
        when(users.findByEmailAndDeletedAtIsNull("old.address@example.test")).thenReturn(Optional.empty());
        when(users.findAllByEmail("old.address@example.test")).thenReturn(List.of());
        assertAnswer(Reason.OK, service.check("NF-00000002", "old.address@example.test", "ARENA"));
    }

    @Test
    void anUnknownEmployeeCodeFallsBackToTheEmail() {
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-77777777")).thenReturn(Optional.empty());
        when(users.findAllByEmployeeCode("NF-77777777")).thenReturn(List.of());
        assertAnswer(Reason.OK, service.check("NF-77777777", "poc@example.test", "ARENA"));
    }

    @Test
    void theEmailIsTrimmedAndLowerCased() {
        assertAnswer(Reason.OK, service.check(null, "  POC@Example.TEST ", "ARENA"));
    }

    @Test
    void aCodeAndAnEmailThatNameDifferentPeopleAreAMismatch_andAnswerNothingElse() {
        AppUser other = user(3L, "NF-00000003", "other@example.test", AppUser.Role.EMPLOYEE);
        when(users.findByEmailAndDeletedAtIsNull("other@example.test")).thenReturn(Optional.of(other));
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000003")).thenReturn(Optional.of(other));
        assertAnswer(Reason.IDENTITY_MISMATCH, service.check("NF-00000002", "other@example.test", "ARENA"));
        assertAnswer(Reason.IDENTITY_MISMATCH, service.check("NF-00000003", "poc@example.test", "ARENA"));
    }

    @Test
    void aCodeAndAnEmailThatNameTheSamePersonAreFine() {
        assertAnswer(Reason.OK, service.check("NF-00000002", "poc@example.test", "ARENA"));
    }

    @Test
    void anUnknownPersonIsUnknownUser() {
        assertAnswer(Reason.UNKNOWN_USER, service.check("NF-99999999", null, "ARENA"));
        assertAnswer(Reason.UNKNOWN_USER, service.check(null, "nobody@example.test", "ARENA"));
        assertAnswer(Reason.UNKNOWN_USER, service.check("NF-99999999", "nobody@example.test", "ARENA"));
    }

    @Test
    void aLiveAccountWinsOverASoftDeletedOneThatOnceHadTheSameCode() {
        AppUser gone = user(1L, "NF-00000002", "gone@example.test", AppUser.Role.EMPLOYEE);
        gone.setDeletedAt(OffsetDateTime.now());
        when(users.findAllByEmployeeCode("NF-00000002")).thenReturn(List.of(gone, poc));
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));
    }

    @Test
    void twoSoftDeletedAccountsWithTheSameCodeAreAmbiguousSoUnknown() {
        when(users.findByEmployeeCodeAndDeletedAtIsNull("NF-00000005")).thenReturn(Optional.empty());
        when(users.findAllByEmployeeCode("NF-00000005")).thenReturn(List.of(user(5L, "NF-00000005", "a@example.test", AppUser.Role.EMPLOYEE),
                user(6L, "NF-00000005", "b@example.test", AppUser.Role.EMPLOYEE)));
        assertAnswer(Reason.UNKNOWN_USER, service.check("NF-00000005", null, "ARENA"));
    }

    // ---------------------------------------------------------------------------------------------- the project

    @Test
    void theProjectCodeIsMatchedIgnoringCase() {
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "arena"));
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "  ARENA  "));
    }

    @Test
    void aBlankOrUnknownProjectIsUnknownProject_evenWhenThePersonIsAlsoUnknown() {
        assertAnswer(Reason.UNKNOWN_PROJECT, service.check("NF-00000002", null, ""));
        assertAnswer(Reason.UNKNOWN_PROJECT, service.check("NF-00000002", null, "   "));
        assertAnswer(Reason.UNKNOWN_PROJECT, service.check("NF-00000002", null, "NOPE"));
        assertAnswer(Reason.UNKNOWN_PROJECT, service.check("NF-99999999", null, "NOPE"));
    }

    @Test
    void twoProjectsThatDifferOnlyByCaseResolveToTheExactCaseOneOrNone() {
        Project lower = project(8L, "Arena", Project.Status.ACTIVE, null);
        when(projects.findByCodeIgnoreCase("ARENA")).thenReturn(List.of(project, lower));
        assertAnswer(Reason.OK, service.check("NF-00000002", null, "ARENA"));           // exact case wins
        when(projects.findByCodeIgnoreCase("aRENA")).thenReturn(List.of(project, lower));
        assertAnswer(Reason.UNKNOWN_PROJECT, service.check("NF-00000002", null, "aRENA")); // ambiguous
    }

    // ---------------------------------------------------------------------------------------------- the flag

    @Test
    void enforcedReportsTheSyncFlag_andNeverChangesTheAnswer() {
        assertFalse(service.check("NF-00000002", null, "ARENA").enforced());
        properties.setEnforced(true);
        Eligibility on = service.check("NF-00000002", null, "ARENA");
        assertTrue(on.enforced());
        assertAnswer(Reason.OK, on);
        assertTrue(service.check("NF-99999999", null, "ARENA").enforced(), "also on a refusal");
        assertTrue(service.check("NF-00000002", null, "NOPE").enforced(), "also for an unknown project");
        properties.setEnforced(false);
        project.setStatus(Project.Status.ON_HOLD);
        assertAnswer(Reason.PROJECT_NOT_ACTIVE, service.check("NF-00000002", null, "ARENA")); // the rule applies with the flag off too
    }

    @Test
    void theResponseHasExactlyThreeFields() {
        List<String> names = Arrays.stream(Eligibility.class.getRecordComponents()).map(RecordComponent::getName).toList();
        assertEquals(List.of("allowed", "reason", "enforced"), names);
        assertEquals(List.of("OK", "NOT_POC", "NO_POC", "PROJECT_NOT_ACTIVE", "USER_INACTIVE", "NOT_ALLOCATED", "UNKNOWN_USER",
                "UNKNOWN_PROJECT", "IDENTITY_MISMATCH"), Arrays.stream(Reason.values()).map(Enum::name).toList());
    }
}
