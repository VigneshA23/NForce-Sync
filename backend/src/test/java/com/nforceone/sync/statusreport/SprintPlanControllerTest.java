package com.nforceone.sync.statusreport;

import com.nforceone.sync.config.GlobalExceptionHandler;
import com.nforceone.sync.statusreport.daily.DailyReportDtos;
import com.nforceone.sync.statusreport.dto.SprintPlanDto;
import com.nforceone.sync.statusreport.dto.SprintRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP shapes of the sprint plan. The service is a mock; its rules are tested in SprintPlanServiceTest. */
class SprintPlanControllerTest {

    SprintPlanService service = mock(SprintPlanService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new SprintPlanController(service)).setControllerAdvice(new GlobalExceptionHandler()).build();

    final SprintPlanDto plan = new SprintPlanDto(10L, "P10", "Alpha Platform", "ACTIVE", false, LocalDate.of(2026, 11, 2),
            List.of(new DailyReportDtos.Sprint(3, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 27))));

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("pm@example.test", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void readingThePlanAnswersTheProjectAndItsSprints() throws Exception {
        when(service.get("pm@example.test", 10L)).thenReturn(plan);
        mvc.perform(get("/api/projects/10/sprint-plan")).andExpect(status().isOk())
                .andExpect(jsonPath("$.projectName").value("Alpha Platform"))
                .andExpect(jsonPath("$.projectStartDate").value("2026-11-02"))
                .andExpect(jsonPath("$.closed").value(false))
                .andExpect(jsonPath("$.sprints[0].number").value(3))
                .andExpect(jsonPath("$.sprints[0].startDate").value("2026-11-02"))
                .andExpect(jsonPath("$.sprints[0].endDate").value("2026-11-27"));
    }

    @Test
    void savingPassesTheNumberFromThePathAndTheDatesFromTheBody() throws Exception {
        when(service.save(eq("pm@example.test"), eq(10L), eq(3), any())).thenReturn(plan);
        mvc.perform(put("/api/projects/10/sprint-plan/3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2026-11-02\",\"endDate\":\"2026-11-27\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sprints[0].number").value(3));
        ArgumentCaptor<SprintRequest> body = ArgumentCaptor.forClass(SprintRequest.class);
        verify(service).save(eq("pm@example.test"), eq(10L), eq(3), body.capture());
        assertEquals("2026-11-02", body.getValue().startDate());
        assertEquals("2026-11-27", body.getValue().endDate());
    }

    @Test
    void aMissingBodyReachesTheServiceAsNullSoAuthorizationIsJudgedFirst() throws Exception {
        when(service.save(any(), any(), any(), org.mockito.ArgumentMatchers.isNull()))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Project Manager of this project can manage its Status Report POC"));
        mvc.perform(put("/api/projects/10/sprint-plan/3")).andExpect(status().isForbidden());
    }

    @Test
    void aRuleRefusalIs422WithTheMessageAndTheReasonCode() throws Exception {
        when(service.save(any(), any(), any(), any())).thenThrow(PocRejection.unprocessable(SprintPlanService.OVERLAP, "Sprint 2 overlaps sprint 1."));
        mvc.perform(put("/api/projects/10/sprint-plan/2").contentType(MediaType.APPLICATION_JSON).content("{\"startDate\":\"2026-11-13\",\"endDate\":\"2026-11-27\"}"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.error").value("Sprint 2 overlaps sprint 1."))
                .andExpect(jsonPath("$.reason").value("SPRINT_OVERLAP"));
    }

    @Test
    void removingAnUnknownSprintIs404_andANonPmIs403() throws Exception {
        when(service.remove(any(), eq(10L), eq(9))).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Sprint not found"));
        when(service.remove(any(), eq(11L), any())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Project Manager of this project can manage its Status Report POC"));
        mvc.perform(delete("/api/projects/10/sprint-plan/9")).andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("Sprint not found"));
        mvc.perform(delete("/api/projects/11/sprint-plan/1")).andExpect(status().isForbidden());
    }

    @Test
    void aNumberThatIsNotANumberIsA400NotAServerError() throws Exception {
        mvc.perform(get("/api/projects/abc/sprint-plan")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/projects/10/sprint-plan/three")).andExpect(status().isBadRequest());
    }
}
