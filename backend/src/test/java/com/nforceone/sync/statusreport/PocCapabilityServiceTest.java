package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * pocProjectIds (the FILING rule: POC of an ACTIVE project, still active and allocated today) and statusReportMenuVisible (today's
 * per-role rule with the flag off; "pocProjectIds is not empty" with it on), with every collaborator mocked.
 * "Today" is 00:30 IST on 2026-11-25, which is still the 24th in UTC.
 */
class PocCapabilityServiceTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    ProjectRepository projects = mock(ProjectRepository.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    StatusReportPocProperties properties = new StatusReportPocProperties();
    PocCapabilityService service = new PocCapabilityService(projects, new PocValidity(allocations, clock), properties);

    static AppUser user(long id, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        return u;
    }

    static Project project(long id, Project.Status status) {
        Project p = new Project();
        p.setId(id);
        p.setStatus(status);
        return p;
    }

    /** Makes {@code u} the stored POC of the given projects, allocated today to each. */
    void pocOf(AppUser u, Project... ps) {
        when(projects.findProjectIdsWherePocIs(u.getId())).thenReturn(java.util.Arrays.stream(ps).map(Project::getId).sorted().toList());
        when(projects.findAllById(any())).thenReturn(List.of(ps));
        for (Project p : ps) when(allocations.isAllocatedOn(p.getId(), u.getId(), TODAY)).thenReturn(true);
    }

    // ------------------------------------------------------------------------------ pocProjectIds (filing)

    @Test
    void aPocOfSeveralProjectsGetsAllOfThemInAscendingOrder() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(9, Project.Status.ACTIVE), project(3, Project.Status.ACTIVE), project(5, Project.Status.ACTIVE));
        assertEquals(List.of(3L, 5L, 9L), service.forUser(u).pocProjectIds());
    }

    @Test
    void aNonPocGetsNothingAndCostsOneQuery() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        when(projects.findProjectIdsWherePocIs(2L)).thenReturn(List.of());
        PocCapabilityService.PocCapability c = service.forUser(u);
        assertEquals(List.of(), c.pocProjectIds());
        verify(projects).findProjectIdsWherePocIs(2L);
        verifyNoMoreInteractions(projects);                       // no project load, no allocation checks
    }

    @Test
    void anOnHoldProjectKeepsItsPocButIsNotInPocProjectIds() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(3, Project.Status.ACTIVE), project(5, Project.Status.ON_HOLD));
        assertEquals(List.of(3L), service.forUser(u).pocProjectIds());
    }

    @Test
    void closedProjectsAreNotIncluded() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(3, Project.Status.COMPLETED), project(5, Project.Status.INACTIVE), project(7, Project.Status.ACTIVE));
        assertEquals(List.of(7L), service.forUser(u).pocProjectIds());
    }

    @Test
    void aStoredPocWhoseAllocationEndedYesterdayIsExcludedOnReadEvenBeforeTheSweepClearsIt() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        Project p = project(3, Project.Status.ACTIVE);
        pocOf(u, p);
        when(allocations.isAllocatedOn(3L, 2L, TODAY)).thenReturn(false);           // ended yesterday; the row still stores them
        assertEquals(List.of(), service.forUser(u).pocProjectIds());
    }

    @Test
    void aPocWhoIsNoLongerActiveOrWasDeletedGetsNothing() {
        AppUser inactive = user(2, AppUser.Role.EMPLOYEE);
        inactive.setStatus(AppUser.Status.INACTIVE);
        pocOf(inactive, project(3, Project.Status.ACTIVE));
        assertEquals(List.of(), service.forUser(inactive).pocProjectIds());

        AppUser deleted = user(4, AppUser.Role.EMPLOYEE);
        deleted.setDeletedAt(OffsetDateTime.now());
        pocOf(deleted, project(6, Project.Status.ACTIVE));
        assertEquals(List.of(), service.forUser(deleted).pocProjectIds());
    }

    @Test
    void theOldPocLosesTheProjectAsSoonAsTheNewOneIsStored_onTheNextRead() {
        AppUser oldPoc = user(2, AppUser.Role.EMPLOYEE);
        pocOf(oldPoc, project(3, Project.Status.ACTIVE));
        assertEquals(List.of(3L), service.forUser(oldPoc).pocProjectIds());

        when(projects.findProjectIdsWherePocIs(2L)).thenReturn(List.of());          // the PM replaced them: the column now names someone else
        assertEquals(List.of(), service.forUser(oldPoc).pocProjectIds());
    }

    @Test
    void aPocOfTwoProjectsKeepsTheOneThatStillQualifiesWhenOtherLapses() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(3, Project.Status.ACTIVE), project(5, Project.Status.ACTIVE));
        when(allocations.isAllocatedOn(5L, 2L, TODAY)).thenReturn(false);
        assertEquals(List.of(3L), service.forUser(u).pocProjectIds());
    }

    @Test
    void todayIsTheBusinessDayNotTheJvmDay() {
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(3, Project.Status.ACTIVE));
        when(allocations.isAllocatedOn(3L, 2L, TODAY.minusDays(1))).thenReturn(false);   // only the business day (25th) matches
        assertEquals(List.of(3L), service.forUser(u).pocProjectIds());
    }

    // ------------------------------------------------------------------------------ statusReportMenuVisible

    @Test
    void withTheFlagOffTheMenuIsTodaysPerRoleRule_whateverThePocSituation() {
        assertFalse(properties.isEnforced(), "default is off");
        for (AppUser.Role role : List.of(AppUser.Role.ADMIN, AppUser.Role.PM, AppUser.Role.EMPLOYEE)) {
            AppUser u = user(2, role);
            when(projects.findProjectIdsWherePocIs(2L)).thenReturn(List.of());
            assertTrue(service.forUser(u).statusReportMenuVisible(), role + " sees the menu today");
        }
        AppUser superAdmin = user(9, AppUser.Role.SUPERADMIN);
        when(projects.findProjectIdsWherePocIs(9L)).thenReturn(List.of());
        assertFalse(service.forUser(superAdmin).statusReportMenuVisible(), "SUPERADMIN does not see the menu today");
    }

    @Test
    void withTheFlagOffAPocWhoIsASuperAdminStillDoesNotGetTheMenu_theLegacyRuleIsUnchanged() {
        AppUser superAdmin = user(9, AppUser.Role.SUPERADMIN);
        pocOf(superAdmin, project(3, Project.Status.ACTIVE));
        PocCapabilityService.PocCapability c = service.forUser(superAdmin);
        assertEquals(List.of(3L), c.pocProjectIds());
        assertFalse(c.statusReportMenuVisible());
    }

    @Test
    void withTheFlagOnTheMenuIsWhetherPocProjectIdsIsNotEmpty_forEveryRole() {
        properties.setEnforced(true);
        for (AppUser.Role role : AppUser.Role.values()) {
            AppUser poc = user(10 + role.ordinal(), role);
            pocOf(poc, project(100 + role.ordinal(), Project.Status.ACTIVE));
            assertTrue(service.forUser(poc).statusReportMenuVisible(), role + " who is a POC gets it");

            AppUser notPoc = user(20 + role.ordinal(), role);
            when(projects.findProjectIdsWherePocIs(notPoc.getId())).thenReturn(List.of());
            assertFalse(service.forUser(notPoc).statusReportMenuVisible(), role + " who is not a POC does not");
        }
    }

    @Test
    void withTheFlagOnAnOnHoldPocHasNoMenuBecauseNothingIsFilable() {
        properties.setEnforced(true);
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(5, Project.Status.ON_HOLD));
        PocCapabilityService.PocCapability c = service.forUser(u);
        assertEquals(List.of(), c.pocProjectIds());                  // nothing can be filed on a project that is on hold
        assertEquals(List.of(5L), c.pocViewProjectIds());            // SYNC-922: but the POC keeps the page, view-only
        assertFalse(c.statusReportMenuVisible());                    // the filing flag stays false: view-only access is pocViewProjectIds
    }

    @Test
    void withTheFlagOnAStalePocLosesTheMenuOnTheNextRead() {
        properties.setEnforced(true);
        AppUser u = user(2, AppUser.Role.EMPLOYEE);
        pocOf(u, project(3, Project.Status.ACTIVE));
        assertTrue(service.forUser(u).statusReportMenuVisible());
        when(allocations.isAllocatedOn(3L, 2L, TODAY)).thenReturn(false);
        assertFalse(service.forUser(u).statusReportMenuVisible());
    }

    @Test
    void theLegacyRuleIsExactlyAdminPmEmployee() {
        assertTrue(PocCapabilityService.legacyMenuVisible(AppUser.Role.ADMIN));
        assertTrue(PocCapabilityService.legacyMenuVisible(AppUser.Role.PM));
        assertTrue(PocCapabilityService.legacyMenuVisible(AppUser.Role.EMPLOYEE));
        assertFalse(PocCapabilityService.legacyMenuVisible(AppUser.Role.SUPERADMIN));
        assertFalse(PocCapabilityService.legacyMenuVisible(null));
        ReflectionTestUtils.setField(properties, "enforced", false);
    }
}
