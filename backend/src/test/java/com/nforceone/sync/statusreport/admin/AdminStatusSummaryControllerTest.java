package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.GlobalExceptionHandler;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ListResponse;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingProject;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingToday;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Options;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Summary;
import io.jsonwebtoken.Claims;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Daily "Status summary" endpoints through the REAL security chain: Admin and Super Admin are allowed; a Project Manager, a Team Lead
 * (an Employee-role user who leads a project) and an Employee are 403 and the services are never reached; no token is refused.
 */
@WebMvcTest(controllers = AdminStatusReportController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@AutoConfigureMockMvc(addFilters = false)
class AdminStatusSummaryControllerTest {

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;

    @MockitoBean AdminStatusReportService service;
    @MockitoBean AdminStatusSummaryService summary;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    static final List<String> ALLOWED = List.of("ADMIN", "SUPERADMIN");
    /** A Team Lead is not a role: they hold EMPLOYEE (or PM) and lead a project, so the system role EMPLOYEE stands for them. */
    static final List<String> REFUSED = List.of("PM", "EMPLOYEE");
    static final List<String> URLS = List.of("/api/admin/status-reports/summary?type=daily", "/api/admin/status-reports/missing-today?type=daily",
            "/api/admin/status-reports?type=daily&submittedToday=true");

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
        for (String role : List.of("ADMIN", "SUPERADMIN", "PM", "EMPLOYEE")) {
            Claims claims = mock(Claims.class);
            when(claims.getSubject()).thenReturn(role.toLowerCase() + "@nforceone.com");
            when(claims.get("role", String.class)).thenReturn(role);
            when(jwtService.validateToken("tok-" + role)).thenReturn(claims);
        }
        Instant asOf = Instant.parse("2026-11-26T05:00:00Z");
        when(summary.summary(any(), any())).thenReturn(new Summary(asOf, "Asia/Kolkata", true, 4, 2, 1, 1, 0, 3, 1, 5));
        when(summary.missingToday(any(), any())).thenReturn(new MissingToday(asOf, "Asia/Kolkata", true,
                List.of(new MissingProject(10, "Alpha Platform", 7, "Olu Poc", "Tara Lead", "Pat Manager"))));
        when(service.list(any(), any())).thenReturn(new ListResponse("daily", List.of(), Map.of(), new Options(List.of(), List.of(), List.of(), List.of()), false, 500));
    }

    @Test
    void adminAndSuperAdminMayCallAllThreeAndGetTheTilesAndTheMissingProjects() throws Exception {
        for (String role : ALLOWED) {
            mvc.perform(get("/api/admin/status-reports/summary").param("type", "daily").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.submittedToday").value(4)).andExpect(jsonPath("$.pending").value(2))
                    .andExpect(jsonPath("$.approved").value(3)).andExpect(jsonPath("$.rejected").value(1))
                    .andExpect(jsonPath("$.missingToday").value(5)).andExpect(jsonPath("$.zone").value("Asia/Kolkata"))
                    .andExpect(jsonPath("$.pendingWithTl").value(1)).andExpect(jsonPath("$.pendingWithPm").value(1)).andExpect(jsonPath("$.escalated").value(0))
                    .andExpect(jsonPath("$.asOf").exists());
            mvc.perform(get("/api/admin/status-reports/missing-today").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.workingDay").value(true))
                    .andExpect(jsonPath("$.projects[0].projectName").value("Alpha Platform"))
                    .andExpect(jsonPath("$.projects[0].pocName").value("Olu Poc"))
                    .andExpect(jsonPath("$.projects[0].tlName").value("Tara Lead"))
                    .andExpect(jsonPath("$.projects[0].pmName").value("Pat Manager"));
            mvc.perform(get("/api/admin/status-reports").param("type", "daily").param("submittedToday", "true").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void aProjectManagerATeamLeadAndAnEmployeeAreRefusedAndNothingIsCounted() throws Exception {
        for (String role : REFUSED) {
            for (String url : URLS) {
                mvc.perform(get(url).header("Authorization", "Bearer tok-" + role)).andExpect(status().isForbidden());
            }
        }
        verifyNoInteractions(summary);
        verifyNoInteractions(service);
    }

    @Test
    void noTokenAtAllIsNotServed() throws Exception {
        for (String url : URLS) {
            int code = mvc.perform(get(url)).andReturn().getResponse().getStatus();
            assertTrue(code == 401 || code == 403, url + " answered " + code);
        }
        verifyNoInteractions(summary);
    }

    @Test
    void theSummaryPassesTheSameFiltersAsTheListAndTheListGetsSubmittedToday() throws Exception {
        mvc.perform(get("/api/admin/status-reports/summary").param("type", "daily").param("project", "10").param("poc", "7")
                        .param("tl", "4").param("pm", "3").param("from", "2026-11-01").param("to", "2026-11-25").param("q", "alpha")
                        .header("Authorization", "Bearer tok-ADMIN")).andExpect(status().isOk());
        ArgumentCaptor<Filters> f = ArgumentCaptor.forClass(Filters.class);
        verify(summary).summary(eq("daily"), f.capture());
        assertEquals(10L, f.getValue().project());
        assertEquals(7L, f.getValue().poc());
        assertEquals(4L, f.getValue().tl());
        assertEquals(3L, f.getValue().pm());
        assertEquals("2026-11-01", f.getValue().from());
        assertEquals("2026-11-25", f.getValue().to());
        assertEquals("alpha", f.getValue().q());

        mvc.perform(get("/api/admin/status-reports").param("type", "daily").param("submittedToday", "true")
                .header("Authorization", "Bearer tok-SUPERADMIN")).andExpect(status().isOk());
        ArgumentCaptor<Filters> listed = ArgumentCaptor.forClass(Filters.class);
        verify(service).list(eq("daily"), listed.capture());
        assertTrue(listed.getValue().isSubmittedToday());
        assertEquals(null, listed.getValue().todayStart(), "the day bounds are never taken from the request");
    }

    @Test
    void theMissingTodayEndpointDoesNotTakeASearchOrADateRange() throws Exception {
        mvc.perform(get("/api/admin/status-reports/missing-today").param("project", "10").param("poc", "7").param("tl", "4").param("pm", "3")
                .param("q", "ignored").param("from", "2026-11-01").header("Authorization", "Bearer tok-ADMIN")).andExpect(status().isOk());
        ArgumentCaptor<Filters> f = ArgumentCaptor.forClass(Filters.class);
        verify(summary).missingToday(eq("daily"), f.capture());
        assertEquals(10L, f.getValue().project());
        assertEquals(null, f.getValue().q());
        assertEquals(null, f.getValue().from());
    }
}
