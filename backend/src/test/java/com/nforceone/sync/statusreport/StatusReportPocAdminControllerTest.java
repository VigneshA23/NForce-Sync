package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.GlobalExceptionHandler;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import io.jsonwebtoken.Claims;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The Admin POC-coverage endpoints through the real security chain: Admin and Super Admin only, nobody else, nothing written. */
@WebMvcTest(controllers = StatusReportPocAdminController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@AutoConfigureMockMvc(addFilters = false)
class StatusReportPocAdminControllerTest {

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;

    @MockitoBean StatusReportPocAdminService service;
    @MockitoBean StatusReportPocNudgeService nudges;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
        for (String role : List.of("ADMIN", "SUPERADMIN", "PM", "EMPLOYEE")) {
            Claims claims = mock(Claims.class);
            when(claims.getSubject()).thenReturn(role.toLowerCase() + "@nforceone.com");
            when(claims.get("role", String.class)).thenReturn(role);
            when(jwtService.validateToken("tok-" + role)).thenReturn(claims);
        }
        when(service.missing()).thenReturn(List.of(
                new MissingPocProjectDto(1L, "ARENA", "Nforce Arena", "ACTIVE", 20L, "Priya Nair", "NO_POC", null),
                new MissingPocProjectDto(2L, "ONEHR", "OneHR", "ON_HOLD", 21L, "Nora New", "POC_NO_LONGER_VALID", "Asha Rao")));
    }

    @Test
    void adminAndSuperAdminGetTheListWithOnlyTheListedFields() throws Exception {
        for (String role : List.of("ADMIN", "SUPERADMIN")) {
            mvc.perform(get("/api/admin/status-report-poc/missing").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(content().json("[{\"projectId\":1,\"code\":\"ARENA\",\"name\":\"Nforce Arena\",\"status\":\"ACTIVE\","
                            + "\"pmId\":20,\"pmName\":\"Priya Nair\",\"reason\":\"NO_POC\",\"pocName\":null},"
                            + "{\"projectId\":2,\"code\":\"ONEHR\",\"name\":\"OneHR\",\"status\":\"ON_HOLD\","
                            + "\"pmId\":21,\"pmName\":\"Nora New\",\"reason\":\"POC_NO_LONGER_VALID\",\"pocName\":\"Asha Rao\"}]", true))
                    .andExpect(jsonPath("$[0].length()").value(8));
        }
    }

    @Test
    void aProjectManagerAndAnEmployeeAreRefusedAndTheServiceIsNeverAsked() throws Exception {
        for (String role : List.of("PM", "EMPLOYEE")) {
            mvc.perform(get("/api/admin/status-report-poc/missing").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isForbidden());
        }
        verify(service, never()).missing();
    }

    @Test
    void anonymousIsUnauthorized() throws Exception {
        mvc.perform(get("/api/admin/status-report-poc/missing")).andExpect(status().isUnauthorized());
        verify(service, never()).missing();
    }

    // ---- Remind PMs

    @Test
    void adminAndSuperAdminCanRemindPmsAndGetTheCounts() throws Exception {
        when(nudges.remindPms()).thenReturn(new StatusReportPocNudgeService.NudgeResult(3, 2, 1));
        for (String role : List.of("ADMIN", "SUPERADMIN")) {
            mvc.perform(post("/api/admin/status-report-poc/remind-pms").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isOk())
                    .andExpect(content().json("{\"sent\":3,\"skippedAlreadyNudged\":2,\"skippedPmInactive\":1}", true));
        }
    }

    @Test
    void aProjectManagerAndAnEmployeeCannotRemindAndNothingIsSent() throws Exception {
        for (String role : List.of("PM", "EMPLOYEE")) {
            mvc.perform(post("/api/admin/status-report-poc/remind-pms").header("Authorization", "Bearer tok-" + role))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/admin/status-report-poc/remind-pms")).andExpect(status().isUnauthorized());
        verify(nudges, never()).remindPms();
    }

    @Test
    void whenTheReminderTableIsMissingTheAnswerIsA503WithTheClearMessage() throws Exception {
        when(nudges.remindPms()).thenThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Reminders are not available yet: this database does not have the reminder table (V120). Nothing was sent."));
        mvc.perform(post("/api/admin/status-report-poc/remind-pms").header("Authorization", "Bearer tok-ADMIN"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("Reminders are not available yet: this database does not have the reminder table (V120). Nothing was sent."));
    }

    @Test
    void theListEndpointIsAGetAndNothingElse() throws Exception {
        var method = StatusReportPocAdminController.class.getMethod("missing");
        org.junit.jupiter.api.Assertions.assertNotNull(method.getAnnotation(org.springframework.web.bind.annotation.GetMapping.class));
        org.junit.jupiter.api.Assertions.assertNull(method.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class));
        org.junit.jupiter.api.Assertions.assertNull(method.getAnnotation(org.springframework.web.bind.annotation.PutMapping.class));
        org.junit.jupiter.api.Assertions.assertNull(method.getAnnotation(org.springframework.web.bind.annotation.DeleteMapping.class));
    }
}
