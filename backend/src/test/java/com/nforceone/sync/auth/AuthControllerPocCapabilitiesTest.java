package com.nforceone.sync.auth;

import com.nforceone.sync.auth.dto.UserDto;
import com.nforceone.sync.eod.BenchModePolicy;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.PmScopeService;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.reporting.ReportingScopeService;
import com.nforceone.sync.statusreport.PocCapabilityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Status Report fields reach the client through the ONE place every session read goes through — AuthController.buildUserDto,
 * used by /me, login and change-password — and are asked for fresh each time.
 */
class AuthControllerPocCapabilitiesTest {

    AppUserRepository users = mock(AppUserRepository.class);
    PocCapabilityService pocCapabilities = mock(PocCapabilityService.class);
    BenchModePolicy benchPolicy = mock(BenchModePolicy.class);
    ReportingScopeService reportingScope = mock(ReportingScopeService.class);
    PmScopeService pmScope = mock(PmScopeService.class);
    ProjectRepository projects = mock(ProjectRepository.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    AuthController controller;
    AppUser user;

    @BeforeEach
    void setUp() {
        controller = new AuthController(null, null, users, null, null, null, null, projects, allocations,
                pmScope, reportingScope, benchPolicy, null, null, pocCapabilities, new com.nforceone.sync.integration.StatusAppSettings("", ""));
        user = new AppUser();
        user.setId(7L);
        user.setFullName("Asha Rao");
        user.setEmail("asha@x.com");
        user.setRole(AppUser.Role.EMPLOYEE);
        user.setStatus(AppUser.Status.ACTIVE);
        when(users.findByEmailAndDeletedAtIsNull("asha@x.com")).thenReturn(Optional.of(user));
        when(benchPolicy.isBenchMode(any(), any(LocalDate.class))).thenReturn(false);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("asha@x.com", null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void meCarriesPocProjectIdsAndTheMenuFlagFromThePocCapabilityService() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(3L, 9L), true));

        UserDto dto = controller.me().getBody();

        assertEquals(List.of(3L, 9L), dto.capabilities().pocProjectIds());
        assertTrue(dto.capabilities().statusReportMenuVisible());
    }

    @Test
    void aNonPocHasAnEmptyListAndTheFlagAsComputed() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(), false));
        UserDto dto = controller.me().getBody();
        assertEquals(List.of(), dto.capabilities().pocProjectIds());
        assertFalse(dto.capabilities().statusReportMenuVisible());
    }

    @Test
    void everyReadAsksAgain_nothingIsCached() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(3L), true));
        controller.me();
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(), false));   // replaced meanwhile

        UserDto second = controller.me().getBody();

        assertEquals(List.of(), second.capabilities().pocProjectIds());
        verify(pocCapabilities, org.mockito.Mockito.times(2)).forUser(user);
    }

    @Test
    void loginAndChangePasswordShareTheSameBuilderAsMe() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(5L), true));
        UserDto viaBuilder = ReflectionTestUtils.invokeMethod(controller, "buildUserDto", user);
        assertEquals(List.of(5L), viaBuilder.capabilities().pocProjectIds());
        assertTrue(viaBuilder.capabilities().statusReportMenuVisible());
    }

    @Test
    void theDtoWithoutTheStatusReportFieldsIsEmptyAndFalse_forListsAndAuditSnapshots() {
        UserDto plain = UserDto.from(user);
        assertEquals(List.of(), plain.capabilities().pocProjectIds());
        assertFalse(plain.capabilities().statusReportMenuVisible());
        assertFalse(plain.capabilities().statusAppConfigured());
    }

    // ---- Step 3: statusAppConfigured is its own capability, NOT part of the POC rule

    private AuthController controllerWith(com.nforceone.sync.integration.StatusAppSettings settings) {
        return new AuthController(null, null, users, null, null, null, null, projects, allocations,
                pmScope, reportingScope, benchPolicy, null, null, pocCapabilities, settings);
    }

    @Test
    void statusAppConfiguredIsFalseWhileTheConnectionIsNotSetUp_andTheMenuFlagIsUntouchedByIt() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(3L), true));
        UserDto dto = controller.me().getBody();          // StatusAppSettings("", "")
        assertFalse(dto.capabilities().statusAppConfigured());
        assertTrue(dto.capabilities().statusReportMenuVisible(), "statusReportMenuVisible stays a pure POC rule");
    }

    @Test
    void statusAppConfiguredIsTrueOnlyWithAnAddressAndASecretOf32Characters() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(), false));
        String secret = "unit-test-sso-secret-0123456789a";
        assertTrue(controllerWith(new com.nforceone.sync.integration.StatusAppSettings("http://status.example.test", secret))
                .me().getBody().capabilities().statusAppConfigured());
        assertFalse(controllerWith(new com.nforceone.sync.integration.StatusAppSettings("", secret))
                .me().getBody().capabilities().statusAppConfigured(), "no address");
        assertFalse(controllerWith(new com.nforceone.sync.integration.StatusAppSettings("http://status.example.test", ""))
                .me().getBody().capabilities().statusAppConfigured(), "no secret");
        assertFalse(controllerWith(new com.nforceone.sync.integration.StatusAppSettings("http://status.example.test", secret.substring(1)))
                .me().getBody().capabilities().statusAppConfigured(), "a secret under 32 characters");
    }

    @Test
    void theMenuFlagAndTheConfiguredFlagAreIndependent() {
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(), false));
        UserDto dto = controllerWith(new com.nforceone.sync.integration.StatusAppSettings(
                "http://status.example.test", "unit-test-sso-secret-0123456789a")).me().getBody();
        assertTrue(dto.capabilities().statusAppConfigured());
        assertFalse(dto.capabilities().statusReportMenuVisible());
    }

    // ---- statusReviewVisible: the native Report Review's menu flag follows the review queue's scope (ANY project status), not the ACTIVE-only lists

    private static com.nforceone.sync.project.Project project(com.nforceone.sync.project.Project.Status status) {
        com.nforceone.sync.project.Project p = new com.nforceone.sync.project.Project();
        p.setStatus(status);
        return p;
    }

    private AppUser withRole(AppUser.Role role, AppUser.Status status) {
        AppUser u = new AppUser();
        u.setId(70L);
        u.setRole(role);
        u.setStatus(status);
        return u;
    }

    @Test
    void reviewIsVisibleToActiveAdminsAndSuperAdminsWhateverTheirProjects() {
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.ADMIN, AppUser.Status.ACTIVE), List.of(), List.of()));
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.SUPERADMIN, AppUser.Status.ACTIVE), List.of(), List.of()));
        assertFalse(AuthController.reviewVisible(withRole(AppUser.Role.ADMIN, AppUser.Status.INACTIVE), List.of(), List.of()));
    }

    @Test
    void reviewIsVisibleToAPmWithAProjectOfAnyStatus_butNotToAPmWithNone() {
        var onHold = project(com.nforceone.sync.project.Project.Status.ON_HOLD);
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.PM, AppUser.Status.ACTIVE), List.of(), List.of(onHold)));
        assertFalse(AuthController.reviewVisible(withRole(AppUser.Role.PM, AppUser.Status.ACTIVE), List.of(), List.of()));
        // an Employee who merely holds pm_id on a project is not a PM for the queue (the policy needs the PM role)
        assertFalse(AuthController.reviewVisible(withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE), List.of(), List.of(onHold)));
    }

    @Test
    void reviewIsVisibleToAnyoneWhoLeadsAProject_readOnly_andToNobodyElse() {
        var completed = project(com.nforceone.sync.project.Project.Status.COMPLETED);
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE), List.of(completed), List.of()));
        assertFalse(AuthController.reviewVisible(withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE), List.of(), List.of()));
    }

    /** P5 item 2: the menu flag for each kind of person (the queue's own 403 for the same people is in StatusReportReviewServiceTest). */
    @Test
    void reviewFlagByPerson_formerPocAndNoRoleAreFalse_pmAdminSuperAdminAndLeadAreTrue() {
        var active = project(com.nforceone.sync.project.Project.Status.ACTIVE);
        var employee = withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        // a former POC is an employee with no project of their own to lead or manage: nothing to review
        assertFalse(AuthController.reviewVisible(employee, List.of(), List.of()));
        // an employee with no role in any project
        assertFalse(AuthController.reviewVisible(withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE), List.of(), List.of()));
        // a PM of a project, an Admin, a Super Admin, and a lead of a project (read-only)
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.PM, AppUser.Status.ACTIVE), List.of(), List.of(active)));
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.ADMIN, AppUser.Status.ACTIVE), List.of(), List.of()));
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.SUPERADMIN, AppUser.Status.ACTIVE), List.of(), List.of()));
        assertTrue(AuthController.reviewVisible(withRole(AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE), List.of(active), List.of()));
        // none of them while not active
        for (AppUser.Role role : AppUser.Role.values()) {
            assertFalse(AuthController.reviewVisible(withRole(role, AppUser.Status.INACTIVE), List.of(active), List.of(active)));
        }
    }

    /** Same "live user" test as StatusReportPolicy.isActive: a soft-deleted user never sees the review menu, whatever else is true of them. */
    @Test
    void aSoftDeletedUserNeverSeesReview_evenIfStillMarkedActiveAndAnAdminPmOrLead() {
        var active = project(com.nforceone.sync.project.Project.Status.ACTIVE);
        for (AppUser.Role role : AppUser.Role.values()) {
            AppUser gone = withRole(role, AppUser.Status.ACTIVE);
            assertTrue(AuthController.reviewVisible(gone, List.of(active), List.of(active)));   // live: true for every role that has a project
            gone.setDeletedAt(java.time.OffsetDateTime.now());
            assertFalse(AuthController.reviewVisible(gone, List.of(active), List.of(active)), role + " soft-deleted");
        }
        AppUser deletedAdmin = withRole(AppUser.Role.ADMIN, AppUser.Status.ACTIVE);
        deletedAdmin.setDeletedAt(java.time.OffsetDateTime.now());
        assertFalse(AuthController.reviewVisible(deletedAdmin, List.of(), List.of()));
    }

    @Test
    void meCarriesTheReviewFlag_evenWhenEveryManagedProjectIsOnHold() {
        user.setRole(AppUser.Role.PM);
        when(pocCapabilities.forUser(user)).thenReturn(new PocCapabilityService.PocCapability(List.of(), false));
        when(pmScope.managedProjects(7L)).thenReturn(List.of(project(com.nforceone.sync.project.Project.Status.ON_HOLD)));
        UserDto dto = controller.me().getBody();
        assertEquals(List.of(), dto.capabilities().managesProjectIds());   // the sidebar list is ACTIVE-only ...
        assertTrue(dto.capabilities().statusReviewVisible());               // ... the review flag is not
    }

    @Test
    void theDtoWithoutTheStatusReportFieldsHasNoReviewFlag() {
        assertFalse(UserDto.from(user).capabilities().statusReviewVisible());
    }
}
