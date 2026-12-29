package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.GlobalExceptionHandler;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Entry;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Filters;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Page;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Summary;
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
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Status Report Audit endpoints through the REAL security chain: Admin and Super Admin are allowed; a Project Manager, a Team Lead
 * (an Employee-role user who leads a project) and an Employee are 403 and the service is never reached; no token is refused; and nothing
 * can write.
 */
@WebMvcTest(controllers = StatusReportAuditController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@AutoConfigureMockMvc(addFilters = false)
class StatusReportAuditControllerTest {

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;

    @MockitoBean StatusReportAuditService service;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    static final List<String> ALLOWED = List.of("ADMIN", "SUPERADMIN");
    static final List<String> REFUSED = List.of("PM", "EMPLOYEE");
    static final List<String> URLS = List.of("/api/admin/status-report-audit", "/api/admin/status-report-audit/summary");

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
        for (String role : List.of("ADMIN", "SUPERADMIN", "PM", "EMPLOYEE")) {
            Claims claims = mock(Claims.class);
            when(claims.getSubject()).thenReturn(role.toLowerCase() + "@nforceone.com");
            when(claims.get("role", String.class)).thenReturn(role);
            when(jwtService.validateToken("tok-" + role)).thenReturn(claims);
        }
        Entry e = new Entry("E7", Instant.parse("2026-12-07T14:13:00Z"), "RESUBMIT", "SUBMIT", 4L, "Alpha Platform", 21L, "DAILY",
                LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 7), 9L, "Olu Poc", "Employee", "Daily report");
        when(service.list(any(), anyInt(), anyInt(), anyBoolean())).thenReturn(new Page(List.of(e), 1, 1, 0, 8,
                List.of(new StatusReportAuditDtos.Option(4L, "Alpha Platform"))));
        when(service.summary(any())).thenReturn(new Summary(10, 1, 1, 1, 2, 1, 1, 1, 1, 1));
    }

    @Test
    void adminAndSuperAdminGetTheEntriesWithActorProjectReportDateAndTime() throws Exception {
        for (String role : ALLOWED) {
            mvc.perform(get("/api/admin/status-report-audit").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content[0].action").value("RESUBMIT"))
                    .andExpect(jsonPath("$.content[0].actorName").value("Olu Poc"))
                    .andExpect(jsonPath("$.content[0].projectName").value("Alpha Platform"))
                    .andExpect(jsonPath("$.content[0].periodDate").value("2026-12-07"))
                    .andExpect(jsonPath("$.content[0].at").value("2026-12-07T14:13:00Z"))
                    .andExpect(jsonPath("$.totalElements").value(1))
                    .andExpect(jsonPath("$.projects[0].name").value("Alpha Platform"));
            mvc.perform(get("/api/admin/status-report-audit/summary").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(10)).andExpect(jsonPath("$.pocAssigned").value(1)).andExpect(jsonPath("$.created").value(1)).andExpect(jsonPath("$.cloned").value(1))
                    .andExpect(jsonPath("$.submitted").value(2)).andExpect(jsonPath("$.withdrawn").value(1)).andExpect(jsonPath("$.escalated").value(1));
        }
    }

    @Test
    void aProjectManagerATeamLeadAndAnEmployeeAreRefusedAndNothingIsRead() throws Exception {
        for (String role : REFUSED) {
            for (String url : URLS) mvc.perform(get(url).header("Authorization", "Bearer tok-" + role)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    void noTokenAtAllIsNotServed() throws Exception {
        for (String url : URLS) {
            int code = mvc.perform(get(url)).andReturn().getResponse().getStatus();
            assertTrue(code == 401 || code == 403, url + " answered " + code);
        }
        verifyNoInteractions(service);
    }

    @Test
    void theFiltersReachTheServiceAndTheDefaultsAreNewestFirstEightPerPage() throws Exception {
        mvc.perform(get("/api/admin/status-report-audit").param("project", "4").param("action", "APPROVE").param("actorName", "olu")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-07T23:59:59Z").param("page", "2").param("sort", "asc")
                        .header("Authorization", "Bearer tok-ADMIN")).andExpect(status().isOk());
        ArgumentCaptor<Filters> f = ArgumentCaptor.forClass(Filters.class);
        verify(service).list(f.capture(), eq(2), eq(8), eq(false));
        assertEquals(4L, f.getValue().project());
        assertEquals("APPROVE", f.getValue().action());
        assertEquals("olu", f.getValue().actorName());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), f.getValue().from());
        assertEquals(Instant.parse("2026-12-07T23:59:59Z"), f.getValue().to());

        mvc.perform(get("/api/admin/status-report-audit").header("Authorization", "Bearer tok-SUPERADMIN")).andExpect(status().isOk());
        verify(service).list(any(), eq(0), eq(8), eq(true));
    }

    @Test
    void nothingCanBeWrittenEvenByAnAdmin() throws Exception {
        for (String url : URLS) {
            int[] codes = {
                    mvc.perform(post(url).header("Authorization", "Bearer tok-ADMIN")).andReturn().getResponse().getStatus(),
                    mvc.perform(put(url).header("Authorization", "Bearer tok-ADMIN")).andReturn().getResponse().getStatus(),
                    mvc.perform(delete(url).header("Authorization", "Bearer tok-ADMIN")).andReturn().getResponse().getStatus()};
            for (int c : codes) assertTrue(c >= 400, url + " accepted a write: " + c);   // refused (the global handler may report the missing mapping as 5xx)
        }
    }
}
