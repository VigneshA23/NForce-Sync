package com.nforceone.sync.integration;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import com.nforceone.sync.statusreport.PocValidity;
import com.nforceone.sync.statusreport.StatusReportPocProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The launch endpoint's two paths, per role, in both flag modes, with the REAL capability rule behind it (repositories are
 * mocked): FILING (module=status) and REVIEW (module=review). Filing follows the Status Report menu rule exactly; review is
 * for PM, Admin and Super Admin only and ignores the flag.
 */
class StatusAppLaunchPathsTest {

    static final String SECRET = "unit-test-sso-secret-0123456789abcdef";
    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    AppUserRepository users = mock(AppUserRepository.class);
    ProjectRepository projects = mock(ProjectRepository.class);
    AllocationRepository allocations = mock(AllocationRepository.class);
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    StatusReportPocProperties flag = new StatusReportPocProperties();
    PocCapabilityService capabilities = new PocCapabilityService(projects, new PocValidity(allocations, clock), flag);
    // probe disabled: no socket is opened
    StatusAppSsoController controller = new StatusAppSsoController(users, projects, allocations, capabilities,
            "http://status.example.test", SECRET, false);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private AppUser signedIn(long id, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setEmail("u" + id + "@example.test");
        u.setFullName("User " + id);
        u.setEmployeeCode("NF-0000000" + id);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        when(users.findByEmailAndDeletedAtIsNull(u.getEmail())).thenReturn(Optional.of(u));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(u.getEmail(), null, List.of()));
        return u;
    }

    /** Makes {@code u} the stored POC of a project with this status, allocated today (or not). */
    private void pocOf(AppUser u, long projectId, Project.Status status, boolean allocatedToday) {
        Project p = new Project();
        p.setId(projectId);
        p.setCode("P" + projectId);
        p.setStatus(status);
        ReflectionTestUtils.setField(p, "statusReportPocId", u.getId());
        when(projects.findProjectIdsWherePocIs(u.getId())).thenReturn(List.of(projectId));
        when(projects.findAllById(List.of(projectId))).thenReturn(List.of(p));
        when(allocations.isAllocatedOn(projectId, u.getId(), TODAY)).thenReturn(allocatedToday);
    }

    private Map<String, Object> filing() {
        return controller.launch("status");
    }

    private Map<String, Object> review() {
        return controller.launch("review");
    }

    private void assertForbidden(Runnable call) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, call::run);
        assertEquals(403, e.getStatusCode().value());
    }

    private void assertLaunched(Map<String, Object> reply) {
        assertEquals(true, reply.get("configured"));
        assertTrue(String.valueOf(reply.get("url")).startsWith("http://status.example.test/api/sso?token="));
    }

    // ------------------------------------------------------------------------ FILING, flag OFF: today's per-role rule

    @Test
    void filing_flagOff_employeeAdminAndPmMayOpenIt_butSuperAdminMayNot() {
        for (AppUser.Role role : new AppUser.Role[]{AppUser.Role.EMPLOYEE, AppUser.Role.ADMIN, AppUser.Role.PM}) {
            signedIn(1, role);
            assertLaunched(filing());
        }
        signedIn(2, AppUser.Role.SUPERADMIN);
        assertForbidden(this::filing);
    }

    // ------------------------------------------------------------------------ FILING, flag ON: a valid filing POC of ANY role

    @Test
    void filing_flagOn_aValidFilingPocOfAnyRoleMayOpenIt_includingSuperAdmin() {
        flag.setEnforced(true);
        long id = 10;
        for (AppUser.Role role : AppUser.Role.values()) {
            AppUser u = signedIn(id, role);
            pocOf(u, 100 + id, Project.Status.ACTIVE, true);
            assertLaunched(filing());
            id++;
        }
    }

    @Test
    void filing_flagOn_aPmWhoIsNotThePocIsRefused_butMayStillReview() {
        flag.setEnforced(true);
        signedIn(20, AppUser.Role.PM);
        assertForbidden(this::filing);
        assertLaunched(review());
    }

    @Test
    void filing_flagOn_everyoneWithoutAValidFilingPocIsRefused() {
        flag.setEnforced(true);
        for (AppUser.Role role : AppUser.Role.values()) {
            signedIn(30, role);
            assertForbidden(this::filing);
        }
    }

    @Test
    void filing_flagOn_aPocOfAnOnHoldProjectOrWhoIsNoLongerAllocatedIsRefused() {
        flag.setEnforced(true);
        AppUser onHold = signedIn(40, AppUser.Role.EMPLOYEE);
        pocOf(onHold, 140, Project.Status.ON_HOLD, true);
        assertForbidden(this::filing);

        AppUser ended = signedIn(41, AppUser.Role.EMPLOYEE);
        pocOf(ended, 141, Project.Status.ACTIVE, false);
        assertForbidden(this::filing);

        AppUser closed = signedIn(42, AppUser.Role.EMPLOYEE);
        pocOf(closed, 142, Project.Status.COMPLETED, true);
        assertForbidden(this::filing);
    }

    @Test
    void filing_flagOn_theSuperAdminWhoIsNotThePocIsRefused_noRoleIsExempt() {
        flag.setEnforced(true);
        signedIn(50, AppUser.Role.SUPERADMIN);
        assertForbidden(this::filing);
        signedIn(51, AppUser.Role.ADMIN);
        assertForbidden(this::filing);
    }

    // ------------------------------------------------------------------------ REVIEW: reviewer roles only, flag-independent

    @Test
    void review_pmAdminAndSuperAdminMayOpenIt_inBothFlagModes() {
        for (boolean enforced : new boolean[]{false, true}) {
            flag.setEnforced(enforced);
            for (AppUser.Role role : new AppUser.Role[]{AppUser.Role.PM, AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN}) {
                signedIn(60, role);
                assertLaunched(review());
            }
        }
    }

    @Test
    void review_anEmployeeIsRefused_inBothFlagModes_evenAsAPoc() {
        for (boolean enforced : new boolean[]{false, true}) {
            flag.setEnforced(enforced);
            AppUser e = signedIn(70, AppUser.Role.EMPLOYEE);
            pocOf(e, 170, Project.Status.ACTIVE, true);
            assertForbidden(this::review);
        }
    }

    // ------------------------------------------------------------------------ the token and the odd cases

    private Claims claimsOf(Map<String, Object> reply) throws Exception {
        String query = URI.create((String) reply.get("url")).getRawQuery();
        String token = java.net.URLDecoder.decode(query.substring("token=".length()), StandardCharsets.UTF_8);
        return Jwts.parser().verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .requireIssuer("nforce-sync").requireAudience("nforce-one").build().parseSignedClaims(token).getPayload();
    }

    @Test
    void theTokenCarriesTheModuleStatusForBoth_andAnIntentSayingWhichPathWasAsked() throws Exception {
        signedIn(80, AppUser.Role.ADMIN);
        Claims f = claimsOf(filing());
        assertEquals("status", f.get("module"));
        assertEquals("filing", f.get("intent"));
        Claims r = claimsOf(review());
        assertEquals("status", r.get("module"), "the part Project Status already opens");
        assertEquals("review", r.get("intent"));
        assertEquals("u80@example.test", r.getSubject());
        assertEquals("ADMIN", r.get("role"));
        assertEquals("NF-000000080", r.get("employeeCode"));
    }

    // ------------------------------------------------------------------------ WORKSPACE: the checkpoint's per-role rule, flag-independent

    @Test
    void workspace_employeeAndSuperAdminMayOpenIt_adminAndPmMayNot_inBothFlagModes() {
        for (boolean enforced : new boolean[]{false, true}) {
            flag.setEnforced(enforced);
            for (AppUser.Role role : new AppUser.Role[]{AppUser.Role.EMPLOYEE, AppUser.Role.SUPERADMIN}) {
                signedIn(100, role);
                assertLaunched(controller.launch("workspace"));
            }
            for (AppUser.Role role : new AppUser.Role[]{AppUser.Role.ADMIN, AppUser.Role.PM}) {
                signedIn(101, role);
                assertForbidden(() -> controller.launch("workspace"));
            }
        }
    }

    @Test
    void workspace_neverDependsOnTheStatusReportPoc_anEmployeeWhoCannotFileStillOpensIt() {
        flag.setEnforced(true);
        signedIn(102, AppUser.Role.EMPLOYEE);                  // not a POC: filing is refused...
        assertForbidden(this::filing);
        assertLaunched(controller.launch("workspace"));        // ...the workspace is not
        signedIn(103, AppUser.Role.SUPERADMIN);                // a Super Admin who is not a POC likewise
        assertForbidden(this::filing);
        assertLaunched(controller.launch("workspace"));
    }

    @Test
    void workspace_isNotReviewAndReviewIsNotWorkspace_eachFollowsOnlyItsOwnRule() {
        signedIn(104, AppUser.Role.EMPLOYEE);
        assertForbidden(this::review);
        signedIn(105, AppUser.Role.PM);
        assertLaunched(review());
        assertForbidden(() -> controller.launch("workspace"));
    }

    @Test
    void theWorkspaceTokenCarriesModuleWorkspaceAndIntentWorkspace() throws Exception {
        signedIn(106, AppUser.Role.EMPLOYEE);
        Claims c = claimsOf(controller.launch("workspace"));
        assertEquals("workspace", c.get("module"));
        assertEquals("workspace", c.get("intent"));
        assertEquals("EMPLOYEE", c.get("role"));
    }

    @Test
    void anUnknownModuleIsABadRequest() {
        signedIn(90, AppUser.Role.EMPLOYEE);
        for (String m : new String[]{"", "STATUS", "Workspace", "reports", "admin"}) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> controller.launch(m));
            assertEquals(400, e.getStatusCode().value());
        }
    }

    @Test
    void aMissingModuleDefaultsToFiling() {
        signedIn(91, AppUser.Role.EMPLOYEE);
        assertLaunched(controller.launch(StatusAppSsoController.MODULE_FILING));
    }

    @Test
    void notConfiguredStaysInertForBothPathsAndForAnyRole() {
        StatusAppSsoController off = new StatusAppSsoController(users, projects, allocations, capabilities, "", SECRET, false);
        signedIn(95, AppUser.Role.SUPERADMIN);
        assertEquals(Map.of("configured", false), off.launch("status"));
        assertEquals(Map.of("configured", false), off.launch("review"));
        assertEquals(Map.of("configured", false), off.launch("workspace"));
    }
}
