package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.config.GlobalExceptionHandler;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import io.jsonwebtoken.Claims;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Status Report POC endpoints (Story 1) through the REAL security configuration and the real policy, service and writer,
 * with only the repositories mocked. The database's compare-and-increment UPDATE is replaced by a small in-memory fake that
 * behaves like it (matches the expected version, sets the POC, bumps the version, returns 1 or 0), so the 409 / no-op logic
 * is exercised for real. What a mock cannot prove — the real SQL and a real transaction rolling back — is covered by the
 * database-backed IT, which needs a local test database (see StatusReportPocDbIT).
 *
 * "Today" is fixed at 00:30 IST on 2026-11-25 (= 19:00 UTC on 2026-11-24) and the JVM zone is forced to UTC: a JVM-zone
 * implementation would see 24 Nov and fail the boundary tests.
 */
@WebMvcTest(controllers = {StatusReportPocController.class, StatusReportPocProjectsController.class})
@Import({SecurityConfig.class, GlobalExceptionHandler.class, StatusReportPocService.class,
        StatusReportPocPolicy.class, PocWriter.class, StatusReportPocControllerTest.ClockConfig.class})
@AutoConfigureMockMvc(addFilters = false)
@org.springframework.test.context.event.RecordApplicationEvents
class StatusReportPocControllerTest {

    static final LocalDate TODAY_IST = LocalDate.of(2026, 11, 25);
    static final long PROJECT_ID = 7L;

    @TestConfiguration
    static class ClockConfig {
        @Bean
        BusinessClock businessClock() {
            return new BusinessClock(ZoneId.of("Asia/Kolkata"),
                    Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    @Autowired BusinessClock businessClock;
    @Autowired org.springframework.test.context.event.ApplicationEvents events;
    MockMvc mvc;

    @MockitoBean AppUserRepository userRepository;
    @MockitoBean ProjectRepository projectRepository;
    @MockitoBean AllocationRepository allocationRepository;
    @MockitoBean AuditLogRepository auditLogRepository;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    TimeZone savedZone;
    AppUser pm;          // the Project Manager of project 7
    AppUser ravi;        // an ACTIVE user allocated to project 7 today
    AppUser asha;        // the current POC (when a test wants one)
    Project project;

    @BeforeEach
    void setUp() {
        savedZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();

        pm = user(1, "Priya Nair", AppUser.Role.PM, AppUser.Status.ACTIVE);
        ravi = user(2, "Ravi Kumar", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        asha = user(3, "Asha Rao", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        project = project(PROJECT_ID, pm, Project.Status.ACTIVE, null, 0);

        register(pm);
        register(ravi);
        register(asha);
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
        when(allocationRepository.isAllocatedOn(PROJECT_ID, ravi.getId(), TODAY_IST)).thenReturn(true);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, asha.getId(), TODAY_IST)).thenReturn(true);
        fakeDatabaseUpdate();
    }

    @AfterEach
    void restoreZone() {
        TimeZone.setDefault(savedZone);
    }

    // ---------------------------------------------------------------- helpers

    static AppUser user(long id, String name, AppUser.Role role, AppUser.Status status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setEmail("user" + id + "@nforceone.com");
        u.setRole(role);
        u.setStatus(status);
        return u;
    }

    static Project project(long id, AppUser pm, Project.Status status, Long pocId, int version) {
        Project p = new Project();
        p.setId(id);
        p.setCode("P" + id);
        p.setName("Project " + id);
        p.setStatus(status);
        p.setPm(pm);
        setPoc(p, pocId, version);
        return p;
    }

    static void setPoc(Project p, Long pocId, int version) {
        ReflectionTestUtils.setField(p, "statusReportPocId", pocId);
        ReflectionTestUtils.setField(p, "statusReportPocVersion", version);
    }

    static int versionOf(Project p) {
        return (Integer) ReflectionTestUtils.getField(p, "statusReportPocVersion");
    }

    static Long pocOf(Project p) {
        return (Long) ReflectionTestUtils.getField(p, "statusReportPocId");
    }

    /** Makes the user known to the repositories and returns the bearer header a request as this user carries. */
    String register(AppUser u) {
        when(userRepository.findByEmailAndDeletedAtIsNull(u.getEmail())).thenReturn(Optional.of(u));
        when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        // SYNC-932: the JWT filter asks whether the token holder is still an active account. These tests probe the endpoint's own rules
        // (including a deactivated PM, refused 403 by the service), so the sign-in itself is let through.
        when(userRepository.existsByEmailAndStatusAndDeletedAtIsNull(eq(u.getEmail()), eq(AppUser.Status.ACTIVE))).thenReturn(true);
        Claims claims = org.mockito.Mockito.mock(Claims.class);
        when(claims.getSubject()).thenReturn(u.getEmail());
        when(claims.get("role", String.class)).thenReturn(u.getRole().name());
        when(jwtService.validateToken("tok-" + u.getId())).thenReturn(claims);
        return "Bearer tok-" + u.getId();
    }

    /** The in-memory stand-in for the database's compare-and-increment UPDATE on `project`. */
    void fakeDatabaseUpdate() {
        when(projectRepository.compareAndSetStatusReportPoc(eq(PROJECT_ID), anyLong(), anyInt())).thenAnswer(inv -> {
            int expected = inv.getArgument(2);
            if (versionOf(project) != expected) return 0;
            setPoc(project, inv.getArgument(1), expected + 1);
            return 1;
        });
        when(projectRepository.compareAndClearStatusReportPoc(eq(PROJECT_ID), anyInt())).thenAnswer(inv -> {
            int expected = inv.getArgument(1);
            if (versionOf(project) != expected) return 0;
            setPoc(project, null, expected + 1);
            return 1;
        });
    }

    MockHttpServletRequestBuilder as(AppUser who, MockHttpServletRequestBuilder req) {
        return req.header("Authorization", "Bearer tok-" + who.getId());
    }

    MockHttpServletRequestBuilder putPoc(AppUser who, String json) {
        return as(who, put("/api/projects/" + PROJECT_ID + "/status-report-poc")
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    String body(Long userId, Integer version) {
        return "{\"userId\":" + userId + ",\"expectedVersion\":" + version + "}";
    }

    AuditLog onlyAuditRow() {
        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        return captor.getValue();
    }

    void assertNothingWritten() {
        verify(projectRepository, never()).compareAndSetStatusReportPoc(anyLong(), anyLong(), anyInt());
        verify(projectRepository, never()).compareAndClearStatusReportPoc(anyLong(), anyInt());
        verifyNoInteractions(auditLogRepository);
    }

    // ------------------------------------------------- authorization: the 403 matrix

    /** Everyone who must be refused, each described by what makes them not "the PM of this project". */
    Map<String, AppUser> refusedActors() {
        Map<String, AppUser> m = new LinkedHashMap<>();
        m.put("PM of another project", user(10, "Other PM", AppUser.Role.PM, AppUser.Status.ACTIVE));
        AppUser lead = user(11, "Team Lead", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        project.setLead(lead); // the lead of THIS project: reads and mutates nothing
        m.put("Team Lead of this project", lead);
        m.put("Employee", user(12, "Plain Employee", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE));
        m.put("Admin", user(13, "An Admin", AppUser.Role.ADMIN, AppUser.Status.ACTIVE));
        m.put("Super Admin", user(14, "A Super Admin", AppUser.Role.SUPERADMIN, AppUser.Status.ACTIVE));
        return m;
    }

    @Test
    void everyoneExceptTheProjectsOwnPmIsRefusedOnAllThreeEndpoints() throws Exception {
        for (AppUser who : refusedActors().values()) {
            register(who);
            mvc.perform(as(who, get("/api/projects/" + PROJECT_ID + "/status-report-poc")))
                    .andExpect(status().isForbidden());
            mvc.perform(as(who, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates")))
                    .andExpect(status().isForbidden());
            mvc.perform(putPoc(who, body(ravi.getId(), 0))).andExpect(status().isForbidden());
            assertNothingWritten();
            verifyNoInteractions(allocationRepository);
        }
    }

    @Test
    void anAdminOrSuperAdminWhoIsTheProjectsPmIdIsStillRefused() throws Exception {
        for (AppUser.Role role : List.of(AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN)) {
            AppUser holder = user(20 + role.ordinal(), "Holder " + role, role, AppUser.Status.ACTIVE);
            register(holder);
            project.setPm(holder); // pm_id equals the caller's id — the role still excludes them
            mvc.perform(as(holder, get("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isForbidden());
            mvc.perform(putPoc(holder, body(ravi.getId(), 0))).andExpect(status().isForbidden());
        }
        assertNothingWritten();
    }

    @Test
    void strictlyTheRolePmCountsSoAnEmployeeRoleHolderOfPmIdIsRefusedToo() throws Exception {
        AppUser employeePm = user(30, "Employee PM", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(employeePm);
        project.setPm(employeePm);
        mvc.perform(as(employeePm, get("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isForbidden());
        mvc.perform(putPoc(employeePm, body(ravi.getId(), 0))).andExpect(status().isForbidden());
        assertNothingWritten();
    }

    @Test
    void aDeactivatedPmOfTheProjectIsRefused() throws Exception {
        AppUser gone = user(31, "Deactivated PM", AppUser.Role.PM, AppUser.Status.INACTIVE);
        register(gone);
        project.setPm(gone);
        mvc.perform(as(gone, get("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isForbidden());
        mvc.perform(putPoc(gone, body(ravi.getId(), 0))).andExpect(status().isForbidden());
        assertNothingWritten();
    }

    @Test
    void aProjectWithNoProjectManagerIsRefusedWith403NotAServerError() throws Exception {
        project.setPm(null); // cannot happen in the real schema (pm_id is NOT NULL), but must never become a 500
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isForbidden());
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates"))).andExpect(status().isForbidden());
        mvc.perform(putPoc(pm, body(ravi.getId(), 0))).andExpect(status().isForbidden());
        assertNothingWritten();
        verifyNoInteractions(allocationRepository);
    }

    @Test
    void anUnknownProjectIsTheSame403SoIdsCannotBeProbed() throws Exception {
        when(projectRepository.findById(999L)).thenReturn(Optional.empty());
        mvc.perform(as(pm, get("/api/projects/999/status-report-poc"))).andExpect(status().isForbidden());
        mvc.perform(as(pm, get("/api/projects/999/status-report-poc/candidates"))).andExpect(status().isForbidden());
    }

    @Test
    void noSignedInUserMeansUnknownUserAndNothingIsRead() throws Exception {
        mvc.perform(get("/api/projects/" + PROJECT_ID + "/status-report-poc")).andExpect(status().isUnauthorized());
        verifyNoInteractions(allocationRepository, auditLogRepository);
    }

    // ------------------------------------------------------------ reading the POC

    @Test
    void thePmReadsTheCurrentPocAndVersion() throws Exception {
        setPoc(project, asha.getId(), 4);
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc")))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"pocUserId\":3,\"pocName\":\"Asha Rao\",\"version\":4,\"projectStatus\":\"ACTIVE\",\"projectCode\":\"P7\",\"projectName\":\"Project 7\"}", true));
    }

    @Test
    void aProjectWithNoPocReadsAsNulls() throws Exception {
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pocUserId").value((Object) null))
                .andExpect(jsonPath("$.pocName").value((Object) null))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void aClosedProjectIsStillReadableByItsPmWithItsStatus() throws Exception {
        for (Project.Status closed : List.of(Project.Status.COMPLETED, Project.Status.INACTIVE)) {
            project.setStatus(closed);
            mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.projectStatus").value(closed.name()));
        }
    }

    // -------------------------------------------------------------- the candidates

    @Test
    void candidatesAreIdAndNameOnlyAndComeFromTheSharedAllocatedTodayQuery() throws Exception {
        when(allocationRepository.findPocCandidates(eq(PROJECT_ID), eq(TODAY_IST), any(), any(Pageable.class)))
                .thenReturn(List.of(new PocCandidateDto(2L, "Ravi Kumar"), new PocCandidateDto(3L, "Asha Rao")));
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates").param("q", "a")))
                .andExpect(status().isOk())
                // strict: exactly these two fields per candidate — no email, role, status or anything else
                .andExpect(content().json("[{\"id\":2,\"fullName\":\"Ravi Kumar\"},{\"id\":3,\"fullName\":\"Asha Rao\"}]", true));
    }

    @Test
    void todayForTheCandidateQueryIsTheBusinessDayNotTheJvmDay() throws Exception {
        // JVM zone is UTC here, where it is still 24 Nov; the business zone (IST) is already 25 Nov.
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates")))
                .andExpect(status().isOk());
        verify(allocationRepository).findPocCandidates(eq(PROJECT_ID), eq(TODAY_IST), any(), any(Pageable.class));
        // sanity: at this instant a JVM-zone (UTC) "today" would be the PREVIOUS day, so the test really discriminates
        assertEquals(LocalDate.of(2026, 11, 24), LocalDate.ofInstant(businessClock.instant(), ZoneId.systemDefault()));
    }

    @Test
    void searchTextIsEscapedTrimmedLowerCasedAndBlankMeansNoFilter() throws Exception {
        String[][] cases = {
                {"Ann", "%ann%"},
                {"  Ravi  ", "%ravi%"},
                {"%", "%!%%"},
                {"_", "%!_%"},
                {"a!b", "%a!!b%"},
                {"50%_!", "%50!%!_!!%"},
                {"   ", "%%"},
        };
        for (String[] c : cases) {
            mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates").param("q", c[0])))
                    .andExpect(status().isOk());
            verify(allocationRepository).findPocCandidates(eq(PROJECT_ID), eq(TODAY_IST), eq(c[1]), any(Pageable.class));
        }
        org.mockito.Mockito.clearInvocations(allocationRepository);
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates"))).andExpect(status().isOk());
        verify(allocationRepository).findPocCandidates(eq(PROJECT_ID), eq(TODAY_IST), eq("%%"), any(Pageable.class));
    }

    @Test
    void theResultIsCappedAtTwentyAndTheSearchTextAtOneHundredCharacters() throws Exception {
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates").param("q", "x".repeat(100))))
                .andExpect(status().isOk());
        verify(allocationRepository).findPocCandidates(eq(PROJECT_ID), eq(TODAY_IST), any(), page.capture());
        assertEquals(20, page.getValue().getPageSize());
        assertEquals(0, page.getValue().getPageNumber());

        mvc.perform(as(pm, get("/api/projects/" + PROJECT_ID + "/status-report-poc/candidates").param("q", "x".repeat(101))))
                .andExpect(status().isBadRequest());
        verifyNoMoreInteractions(allocationRepository);
    }

    // ------------------------------------------------------------------ saving

    @Test
    void savingWritesOneAuditRowWithActorProjectOldNewAndTime() throws Exception {
        mvc.perform(putPoc(pm, body(ravi.getId(), 0)))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"pocUserId\":2,\"pocName\":\"Ravi Kumar\",\"version\":1,\"projectStatus\":\"ACTIVE\",\"projectCode\":\"P7\",\"projectName\":\"Project 7\"}", true));

        AuditLog row = onlyAuditRow();
        assertEquals("PROJECT", row.getEntityType());
        assertEquals(PROJECT_ID, row.getEntityId());                      // the project
        assertEquals("STATUS_REPORT_POC_CHANGED", row.getAction());
        assertEquals(pm.getId(), row.getActor().getId());                  // the actor
        assertEquals("{\"statusReportPocId\":null,\"statusReportPocName\":null,\"version\":0}", row.getBeforeValue());   // old POC
        assertEquals("{\"statusReportPocId\":2,\"statusReportPocName\":\"Ravi Kumar\",\"version\":1,\"reason\":\"MANUAL\"}",
                row.getAfterValue());                                      // new POC and why
        assertEquals(OffsetDateTime.ofInstant(businessClock.instant(), businessClock.zone()), row.getOccurredAt()); // the time
        assertNotNull(row.getOccurredAt());
    }

    @Test
    void replacingARealPocRecordsBothSidesAndBumpsTheVersionOnce() throws Exception {
        setPoc(project, asha.getId(), 5);
        mvc.perform(putPoc(pm, body(ravi.getId(), 5)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pocUserId").value(2))
                .andExpect(jsonPath("$.version").value(6));
        AuditLog row = onlyAuditRow();
        assertEquals("{\"statusReportPocId\":3,\"statusReportPocName\":\"Asha Rao\",\"version\":5}", row.getBeforeValue());
        assertEquals("{\"statusReportPocId\":2,\"statusReportPocName\":\"Ravi Kumar\",\"version\":6,\"reason\":\"MANUAL\"}",
                row.getAfterValue());
        assertEquals(2L, pocOf(project));
        assertEquals(6, versionOf(project));
    }

    @Test
    void anOnHoldProjectCanStillHaveItsPocChanged() throws Exception {
        project.setStatus(Project.Status.ON_HOLD);
        mvc.perform(putPoc(pm, body(ravi.getId(), 0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectStatus").value("ON_HOLD"));
    }

    // ------------------------------------------------- 422: who may not be chosen

    @Test
    void anInactiveSoftDeletedNonAllocatedOrUnknownTargetIs422WithAReasonAndNothingIsWritten() throws Exception {
        AppUser inactive = user(40, "Inactive", AppUser.Role.EMPLOYEE, AppUser.Status.INACTIVE);
        register(inactive);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, inactive.getId(), TODAY_IST)).thenReturn(true);

        AppUser deleted = user(41, "Deleted", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        deleted.setDeletedAt(OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        register(deleted);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, deleted.getId(), TODAY_IST)).thenReturn(true);

        AppUser notAllocated = user(42, "Not Allocated", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(notAllocated);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, notAllocated.getId(), TODAY_IST)).thenReturn(false);

        when(userRepository.findById(404L)).thenReturn(Optional.empty());

        Object[][] cases = {
                {inactive.getId(), "INACTIVE_USER"},
                {deleted.getId(), "INACTIVE_USER"},
                {notAllocated.getId(), "NOT_ALLOCATED"},
                {404L, "UNKNOWN_USER"},
        };
        for (Object[] c : cases) {
            mvc.perform(putPoc(pm, body((Long) c[0], 0)))
                    .andExpect(status().is(422))
                    .andExpect(jsonPath("$.reason").value((String) c[1]));
        }
        assertNothingWritten();
        assertNull(pocOf(project));
    }

    @Test
    void aUserAllocatedOnlyToAnotherProjectOrOnlyYesterdayIsNotEligible() throws Exception {
        // isAllocatedOn answers per (project, user, TODAY): an allocation that ended on the previous IST day is simply false
        AppUser endedYesterday = user(43, "Ended Yesterday", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(endedYesterday);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, endedYesterday.getId(), TODAY_IST)).thenReturn(false);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, endedYesterday.getId(), TODAY_IST.minusDays(1))).thenReturn(true);
        mvc.perform(putPoc(pm, body(endedYesterday.getId(), 0)))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.reason").value("NOT_ALLOCATED"));
        verify(allocationRepository, never()).isAllocatedOn(PROJECT_ID, endedYesterday.getId(), TODAY_IST.minusDays(1));
    }

    @Test
    void aClosedProjectIs422ProjectClosedForCompletedAndInactive() throws Exception {
        for (Project.Status closed : List.of(Project.Status.COMPLETED, Project.Status.INACTIVE)) {
            project.setStatus(closed);
            mvc.perform(putPoc(pm, body(ravi.getId(), 0)))
                    .andExpect(status().is(422))
                    .andExpect(jsonPath("$.reason").value("PROJECT_CLOSED"));
        }
        assertNothingWritten();
    }

    // --------------------------------------------------------- 409 and the no-op

    @Test
    void aStaleVersionIs409WithTheCurrentPocAndWritesNothing() throws Exception {
        setPoc(project, asha.getId(), 3);   // someone changed it since the PM loaded the page at version 0
        mvc.perform(putPoc(pm, body(ravi.getId(), 0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.current.pocUserId").value(3))
                .andExpect(jsonPath("$.current.pocName").value("Asha Rao"))
                .andExpect(jsonPath("$.current.version").value(3));
        verifyNoInteractions(auditLogRepository);
        assertEquals(3L, pocOf(project));
        assertEquals(3, versionOf(project));
    }

    @Test
    void reSavingTheSamePocIsANoOpEvenWithAStaleVersion() throws Exception {
        setPoc(project, ravi.getId(), 4);
        for (int sentVersion : new int[]{4, 0, 99}) {
            mvc.perform(putPoc(pm, body(ravi.getId(), sentVersion)))
                    .andExpect(status().isOk())
                    .andExpect(content().json("{\"pocUserId\":2,\"pocName\":\"Ravi Kumar\",\"version\":4,\"projectStatus\":\"ACTIVE\",\"projectCode\":\"P7\",\"projectName\":\"Project 7\"}", true));
        }
        assertNothingWritten();
        assertEquals(4, versionOf(project));
    }

    // ------------------------------------------------------- the order of the checks

    @Test
    void authorizationComesBeforeEverythingElse() throws Exception {
        AppUser employee = user(50, "Employee", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(employee);
        project.setStatus(Project.Status.COMPLETED);
        // no body, closed project, would-be ineligible target — and still plain 403
        mvc.perform(as(employee, put("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isForbidden());
        mvc.perform(putPoc(employee, body(404L, 99))).andExpect(status().isForbidden());
    }

    @Test
    void aMissingBodyOrFieldIs400BeforeTheClosedProjectCheck() throws Exception {
        project.setStatus(Project.Status.COMPLETED);
        mvc.perform(as(pm, put("/api/projects/" + PROJECT_ID + "/status-report-poc"))).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{}")).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"userId\":2}")).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"expectedVersion\":0}")).andExpect(status().isBadRequest());
        // Story 2 changed this on purpose: Story 1 asserted {"userId":null,"expectedVersion":0} was a 400 here. An explicit
        // null now means "clear" (see the clear tests below); only a MISSING userId key is a 400.
        mvc.perform(putPoc(pm, body(ravi.getId(), -1))).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":-1}")).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"userId\":null}")).andExpect(status().isBadRequest());
        assertNothingWritten();
    }

    // ============================================================================ Story 2: replace and clear

    @Test
    void aMissingUserIdKeyIs400AndNeverMeansNoChangeOrClear() throws Exception {
        setPoc(project, ravi.getId(), 3);
        mvc.perform(putPoc(pm, "{}")).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"expectedVersion\":3}")).andExpect(status().isBadRequest());
        mvc.perform(putPoc(pm, "{\"userid\":null,\"expectedVersion\":3}")).andExpect(status().isBadRequest());   // typo key
        mvc.perform(putPoc(pm, "{\"user_id\":null,\"expectedVersion\":3}")).andExpect(status().isBadRequest());
        assertNothingWritten();
        assertEquals(ravi.getId(), pocOf(project));
        assertEquals(3, versionOf(project));
        assertEquals(0, events.stream(PocChanged.class).count());
    }

    @Test
    void anExplicitNullUserIdClearsThePocBumpsTheVersionAndAuditsIt() throws Exception {
        setPoc(project, ravi.getId(), 3);
        mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":3}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"pocUserId\":null,\"pocName\":null,\"version\":4,\"projectStatus\":\"ACTIVE\",\"projectCode\":\"P7\",\"projectName\":\"Project 7\"}", true));

        verify(projectRepository).compareAndClearStatusReportPoc(PROJECT_ID, 3);
        verify(projectRepository, never()).compareAndSetStatusReportPoc(anyLong(), anyLong(), anyInt());
        assertEquals(null, pocOf(project));
        assertEquals(4, versionOf(project));

        AuditLog row = onlyAuditRow();
        assertEquals("STATUS_REPORT_POC_CHANGED", row.getAction());
        assertEquals(pm.getId(), row.getActor().getId());
        assertEquals("{\"statusReportPocId\":2,\"statusReportPocName\":\"Ravi Kumar\",\"version\":3}", row.getBeforeValue());
        assertEquals("{\"statusReportPocId\":null,\"statusReportPocName\":null,\"version\":4,\"reason\":\"MANUAL\"}", row.getAfterValue());

        List<PocChanged> published = events.stream(PocChanged.class).toList();
        assertEquals(List.of(new PocChanged(PROJECT_ID, "P7", "Project 7", ravi.getId(), null, pm.getId(), "Priya Nair", PocChangeReason.MANUAL, pm.getId(), "Ravi Kumar")), published);
    }

    @Test
    void clearingNeedsNoEligibilityCheckSoAPocWhoLeftTheProjectOrWasDeactivatedCanStillBeCleared() throws Exception {
        AppUser gone = user(60, "Gone Person", AppUser.Role.EMPLOYEE, AppUser.Status.INACTIVE);
        register(gone);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, gone.getId(), TODAY_IST)).thenReturn(false);
        setPoc(project, gone.getId(), 2);
        mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pocUserId").value((Object) null))
                .andExpect(jsonPath("$.version").value(3));
        verify(allocationRepository, never()).isAllocatedOn(anyLong(), anyLong(), any());
    }

    @Test
    void clearingAClosedProjectIs422ProjectClosedAndWritesNothing() throws Exception {
        setPoc(project, ravi.getId(), 3);
        for (Project.Status closed : List.of(Project.Status.COMPLETED, Project.Status.INACTIVE)) {
            project.setStatus(closed);
            mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":3}"))
                    .andExpect(status().is(422))
                    .andExpect(jsonPath("$.reason").value("PROJECT_CLOSED"));
        }
        assertNothingWritten();
        assertEquals(ravi.getId(), pocOf(project));
        assertEquals(0, events.stream(PocChanged.class).count());
    }

    @Test
    void clearingWithAStaleVersionIs409WithTheCurrentPocAndWritesNothing() throws Exception {
        setPoc(project, asha.getId(), 5);   // changed since the PM's page was loaded at version 3
        mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":3}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.current.pocUserId").value(3))
                .andExpect(jsonPath("$.current.pocName").value("Asha Rao"))
                .andExpect(jsonPath("$.current.version").value(5));
        verifyNoInteractions(auditLogRepository);
        assertEquals(asha.getId(), pocOf(project));
        assertEquals(5, versionOf(project));
        assertEquals(0, events.stream(PocChanged.class).count());
    }

    @Test
    void clearingAnAlreadyEmptyProjectIsANoOpWithNoAuditNoVersionBumpAndNoNotification() throws Exception {
        for (int sentVersion : new int[]{0, 7}) {   // current or stale: the same answer
            mvc.perform(putPoc(pm, "{\"userId\":null,\"expectedVersion\":" + sentVersion + "}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.pocUserId").value((Object) null))
                    .andExpect(jsonPath("$.version").value(0));
        }
        assertNothingWritten();
        assertEquals(0, versionOf(project));
        assertEquals(0, events.stream(PocChanged.class).count());
    }

    @Test
    void authorizationStillComesBeforeTheClearRequestIsEvenRead() throws Exception {
        AppUser employee = user(50, "Employee", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(employee);
        setPoc(project, ravi.getId(), 3);
        mvc.perform(putPoc(employee, "{\"userId\":null,\"expectedVersion\":3}")).andExpect(status().isForbidden());
        mvc.perform(putPoc(employee, "{}")).andExpect(status().isForbidden());           // 403, not the 400 a PM would get
        assertNothingWritten();
        assertEquals(ravi.getId(), pocOf(project));
    }

    @Test
    void assigningAndReplacingEachPublishExactlyOneEventAndNoOpsAndConflictsNone() throws Exception {
        mvc.perform(putPoc(pm, body(ravi.getId(), 0))).andExpect(status().isOk());            // assign
        mvc.perform(putPoc(pm, body(asha.getId(), 1))).andExpect(status().isOk());            // replace
        mvc.perform(putPoc(pm, body(asha.getId(), 2))).andExpect(status().isOk());            // same POC: no-op
        mvc.perform(putPoc(pm, body(ravi.getId(), 0))).andExpect(status().isConflict());      // stale
        assertEquals(List.of(
                new PocChanged(PROJECT_ID, "P7", "Project 7", null, ravi.getId(), pm.getId(), "Priya Nair", PocChangeReason.MANUAL, pm.getId(), null),
                new PocChanged(PROJECT_ID, "P7", "Project 7", ravi.getId(), asha.getId(), pm.getId(), "Priya Nair", PocChangeReason.MANUAL, pm.getId(), "Ravi Kumar")),
                events.stream(PocChanged.class).toList());
    }

    @Test
    void aClosedProjectIs422BeforeTheTargetIsEvenLookedAt() throws Exception {
        project.setStatus(Project.Status.COMPLETED);
        mvc.perform(putPoc(pm, body(404L, 0)))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.reason").value("PROJECT_CLOSED"));
    }

    @Test
    void anIneligibleTargetIs422EvenWhenTheVersionIsAlsoStale() throws Exception {
        setPoc(project, asha.getId(), 3);
        AppUser notAllocated = user(51, "Not Allocated", AppUser.Role.EMPLOYEE, AppUser.Status.ACTIVE);
        register(notAllocated);
        when(allocationRepository.isAllocatedOn(PROJECT_ID, notAllocated.getId(), TODAY_IST)).thenReturn(false);
        mvc.perform(putPoc(pm, body(notAllocated.getId(), 0)))   // stale version 0 vs 3, but eligibility is judged first
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.reason").value("NOT_ALLOCATED"));
        verifyNoInteractions(auditLogRepository);
    }

    // ======================================================== the sidebar list: GET /api/projects/status-report-poc/mine

    static final String MINE = "/api/projects/status-report-poc/mine";

    @Test
    void thePmGetsOnlyTheirOwnProjectsInAnyStatusWithOnlyTheSixListedFields() throws Exception {
        Project alpha = project(11, pm, Project.Status.ACTIVE, null, 0);
        alpha.setCode("ALPHA");
        alpha.setName("Alpha");
        Project beta = project(12, pm, Project.Status.ON_HOLD, asha.getId(), 3);
        beta.setCode("BETA");
        beta.setName("Beta");
        Project gamma = project(13, pm, Project.Status.COMPLETED, null, 0);
        gamma.setCode("GAMMA");
        gamma.setName("Gamma");
        when(projectRepository.findByPmIdOrderByNameAsc(pm.getId())).thenReturn(List.of(alpha, beta, gamma));
        when(userRepository.findAllById(anyIterable())).thenReturn(List.of(asha));

        mvc.perform(as(pm, get(MINE)))
                .andExpect(status().isOk())
                // strict: exactly these six fields per row, in the order the existing by-name query returned them
                .andExpect(content().json("["
                        + "{\"projectId\":11,\"code\":\"ALPHA\",\"name\":\"Alpha\",\"status\":\"ACTIVE\",\"pocUserId\":null,\"pocName\":null},"
                        + "{\"projectId\":12,\"code\":\"BETA\",\"name\":\"Beta\",\"status\":\"ON_HOLD\",\"pocUserId\":3,\"pocName\":\"Asha Rao\"},"
                        + "{\"projectId\":13,\"code\":\"GAMMA\",\"name\":\"Gamma\",\"status\":\"COMPLETED\",\"pocUserId\":null,\"pocName\":null}]", true));
        verify(projectRepository).findByPmIdOrderByNameAsc(pm.getId());
    }

    @Test
    void anotherPmSeesOnlyTheirOwnProjectsNeverThisPmsAndIsNotRefused() throws Exception {
        AppUser otherPm = user(10, "Other PM", AppUser.Role.PM, AppUser.Status.ACTIVE);
        register(otherPm);
        Project theirs = project(21, otherPm, Project.Status.ACTIVE, null, 0);
        theirs.setCode("THEIRS");
        theirs.setName("Theirs");
        when(projectRepository.findByPmIdOrderByNameAsc(otherPm.getId())).thenReturn(List.of(theirs));

        mvc.perform(as(otherPm, get(MINE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].projectId").value(21));
        verify(projectRepository).findByPmIdOrderByNameAsc(otherPm.getId());
        verify(projectRepository, never()).findByPmIdOrderByNameAsc(pm.getId());   // the first PM's projects are never read
    }

    @Test
    void aPmWithNoProjectsGetsAnEmptyList() throws Exception {
        mvc.perform(as(pm, get(MINE))).andExpect(status().isOk()).andExpect(content().json("[]", true));
    }

    @Test
    void aPocWhoseUserRowCannotBeFoundStillListsTheProjectWithANullName() throws Exception {
        Project p = project(31, pm, Project.Status.ACTIVE, 999L, 1);
        when(projectRepository.findByPmIdOrderByNameAsc(pm.getId())).thenReturn(List.of(p));
        when(userRepository.findAllById(anyIterable())).thenReturn(List.of());
        mvc.perform(as(pm, get(MINE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].pocUserId").value(999))
                .andExpect(jsonPath("$[0].pocName").value((Object) null));
    }

    @Test
    void everyoneWhoIsNotAnActivePmIsRefusedTheListAndNothingIsRead() throws Exception {
        Map<String, AppUser> refused = new LinkedHashMap<>(refusedActors());      // PM-of-another is NOT refused: handled above
        refused.remove("PM of another project");
        refused.put("deactivated PM", user(40, "Deactivated PM", AppUser.Role.PM, AppUser.Status.INACTIVE));
        for (Map.Entry<String, AppUser> e : refused.entrySet()) {
            register(e.getValue());
            mvc.perform(as(e.getValue(), get(MINE))).andExpect(status().isForbidden());
        }
        verify(projectRepository, never()).findByPmIdOrderByNameAsc(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void anAdminSuperAdminOrEmployeeWhoIsSomeProjectsPmIdIsStillRefusedTheList() throws Exception {
        for (AppUser.Role role : List.of(AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN, AppUser.Role.EMPLOYEE)) {
            AppUser holder = user(50 + role.ordinal(), "pm_id holder " + role, role, AppUser.Status.ACTIVE);
            register(holder);
            mvc.perform(as(holder, get(MINE))).andExpect(status().isForbidden());
        }
        verify(projectRepository, never()).findByPmIdOrderByNameAsc(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void theListNeedsASignedInUser() throws Exception {
        mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
        verifyNoInteractions(allocationRepository, auditLogRepository);
    }
}
