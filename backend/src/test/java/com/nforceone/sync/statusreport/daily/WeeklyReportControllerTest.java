package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.config.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Weekly Report's HTTP shapes, with the DAILY controller registered beside it exactly as in the application: the weekly routes must
 * win over the daily {@code /{id}} routes (a path variable "weekly" is never a report id), and the 403 / 409 / 422 bodies keep their shapes.
 * The services are mocks; their rules are tested elsewhere.
 */
class WeeklyReportControllerTest {

    WeeklyReportService weekly = mock(WeeklyReportService.class);
    StatusReportService daily = mock(StatusReportService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new StatusReportController(daily), new WeeklyReportController(weekly))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("a@example.test", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theWeeklyRoutesReachTheWeeklyServiceAndNeverTheDailyOne() throws Exception {
        when(weekly.list(eq("a@example.test"), isNull(), isNull())).thenReturn(List.of());
        mvc.perform(get("/api/status-reports/weekly")).andExpect(status().isOk());              // not the daily /{id} with id = "weekly"
        verify(weekly).list("a@example.test", null, null);
        verify(daily, never()).get(any(), org.mockito.ArgumentMatchers.anyLong());

        when(weekly.board(eq("a@example.test"), isNull())).thenReturn(new WeeklyReportDtos.Board(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 23), List.of(), Map.of()));
        mvc.perform(get("/api/status-reports/weekly/board")).andExpect(status().isOk()).andExpect(jsonPath("$.thisWeekStart").value("2026-11-23"));
        verify(daily, never()).board(any(), any());
    }

    @Test
    void aWeeklyIdAndTheDailyIdAreDifferentRoutes() throws Exception {
        mvc.perform(get("/api/status-reports/weekly/31"));
        verify(weekly).get("a@example.test", 31L);
        mvc.perform(get("/api/status-reports/31"));
        verify(daily).get("a@example.test", 31L);
    }

    @Test
    void createUpdateDeleteCopyAndSubmitGoToTheWeeklyService() throws Exception {
        when(weekly.create(any(), any())).thenReturn(new DailyReportDtos.SaveResult(31, 0, List.of()));
        mvc.perform(post("/api/status-reports/weekly").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\",\"summary\":\"s\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(31));
        mvc.perform(put("/api/status-reports/weekly/31").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\",\"summary\":\"s\",\"expectedVersion\":0}")).andExpect(status().isOk());
        when(weekly.copy(any(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(new DailyReportDtos.SaveResult(32, 0, List.of()));
        mvc.perform(post("/api/status-reports/weekly/31/copy")).andExpect(status().isCreated());
        mvc.perform(post("/api/status-reports/weekly/31/submit")).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
        mvc.perform(delete("/api/status-reports/weekly/31")).andExpect(status().isOk());
        verify(weekly).submit("a@example.test", 31L);
        verify(weekly).delete("a@example.test", 31L);
        verify(daily, never()).submit(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(daily, never()).create(any(), any());
    }

    @Test
    void withdrawGoesToTheWeeklyServiceOnly() throws Exception {
        mvc.perform(post("/api/status-reports/weekly/31/withdraw")).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
        verify(weekly).withdraw("a@example.test", 31L);
        verify(daily, never()).withdraw(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void a403IsA403WithTheMessageOnly() throws Exception {
        when(weekly.board(any(), any())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.NOT_POC));
        mvc.perform(get("/api/status-reports/weekly/board")).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value(StatusReportPolicy.NOT_POC));
    }

    @Test
    void weekRuleFailuresAre409WithTheCodeAndEveryRule() throws Exception {
        var rules = List.of(new DailyReportRules.RuleIssue("not_owed", "No report is owed for that week.", null, null));
        when(weekly.create(any(), any())).thenThrow(StatusReportRejection.rules(rules));
        mvc.perform(post("/api/status-reports/weekly").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-10-05\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("RULES")).andExpect(jsonPath("$.rules[0].code").value("not_owed"));
    }

    @Test
    void validationFailuresAre422WithEveryIssue() throws Exception {
        var issues = List.of(new DailyReportIssue("details.date", "Details", "Week starting", "The week must start on a Monday (Tuesday 11/24/2026 is not one).", true));
        when(weekly.create(any(), any())).thenThrow(StatusReportRejection.validation(issues));
        mvc.perform(post("/api/status-reports/weekly").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-24\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("VALIDATION")).andExpect(jsonPath("$.issues[0].path").value("details.date"));
    }

    @Test
    void aDuplicateWeekAnswersTheExistingReportId() throws Exception {
        var rules = List.of(new DailyReportRules.RuleIssue("duplicate", "A weekly report for the week of Monday 11/23/2026 already exists.", null, 42L));
        when(weekly.create(any(), any())).thenThrow(StatusReportRejection.rules(rules));
        mvc.perform(post("/api/status-reports/weekly").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.existingReportId").value(42));
    }

    @Test
    void generateReturnsTheMergedBodyAndTheDaysAndANotReadyWeekIsA409ThatNamesTheDays() throws Exception {
        var body = new DailyReportBody(10L, null, null, null, "2026-11-23", null, null, null, "• 23-11-2026: Monday", null, null, null, null, null, null, null, null);
        when(weekly.generate(eq("a@example.test"), any(), isNull())).thenReturn(new WeeklyReportDtos.Generated(body, List.of(LocalDate.of(2026, 11, 23))));
        mvc.perform(post("/api/status-reports/weekly/generate").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.body.summary").value("• 23-11-2026: Monday")).andExpect(jsonPath("$.days[0]").value("2026-11-23"));
        verify(weekly).generate(eq("a@example.test"), any(), isNull());
        verify(daily, never()).create(any(), any());

        when(weekly.generate(eq("a@example.test"), any(), isNull())).thenThrow(StatusReportRejection.rules(
                List.of(DailyReportRules.RuleIssue.of("week_not_ready", "Tuesday 24-11-2026: the daily report is waiting for approval."))));
        mvc.perform(post("/api/status-reports/weekly/generate").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("RULES"));
    }
}
