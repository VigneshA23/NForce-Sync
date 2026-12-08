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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP shapes of the review and excuse endpoints. The services are mocks; their rules are tested elsewhere. */
class StatusReportReviewControllerTest {

    StatusReportReviewService review = mock(StatusReportReviewService.class);
    StatusReportExcuseService excuses = mock(StatusReportExcuseService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new StatusReportReviewController(review), new StatusReportExcuseController(excuses))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("pm1@example.test", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theQueuePassesItsFiltersAndAnswersTheRows() throws Exception {
        // no ?type: the controller passes null and the service treats that as daily
        when(review.queue(eq("pm1@example.test"), org.mockito.ArgumentMatchers.isNull(), eq("SUBMITTED"), eq(10L), eq("emp"), isNull(), isNull())).thenReturn(List.of(
                new DailyReportDtos.ReviewRow(5, 10, "P1", 1, "Emp A", "SUBMITTED", LocalDate.of(2026, 11, 23), "Daily - P1 - 2026-11-23", null, true)));
        mvc.perform(get("/api/status-reports/review").param("state", "SUBMITTED").param("projectId", "10").param("q", "emp"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].canDecide").value(true)).andExpect(jsonPath("$[0].projectName").value("P1"))
                .andExpect(jsonPath("$[0].reportType").value("DAILY"));
    }

    @Test
    void theQueueTakesADateRangeAndAnswersTheSubmitTimeEscalationAndDecider() throws Exception {
        java.time.Instant at = java.time.Instant.parse("2026-11-23T10:30:00Z");
        when(review.queue(eq("pm1@example.test"), isNull(), isNull(), isNull(), isNull(), eq(LocalDate.of(2026, 11, 20)), eq(LocalDate.of(2026, 11, 25)))).thenReturn(List.of(
                new DailyReportDtos.ReviewRow(5, 10, "P1", 1, "Emp A", "APPROVED", LocalDate.of(2026, 11, 23), "Daily - P1 - 23-11-2026", null, false,
                        "DAILY", LocalDate.of(2026, 11, 23), at, true, "Lead L", at)));
        mvc.perform(get("/api/status-reports/review").param("from", "2026-11-20").param("to", "2026-11-25"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].escalated").value(true)).andExpect(jsonPath("$[0].decidedByName").value("Lead L"))
                .andExpect(jsonPath("$[0].submittedAt").exists());
    }

    @Test
    void theHistoryOfAReportIsServedAndARefusalKeepsItsStatus() throws Exception {
        when(review.history("pm1@example.test", 5L)).thenReturn(List.of(
                new DailyReportDtos.HistoryItem("SEND_BACK", "Lead L", "tl", "Add the failed ids", java.time.Instant.parse("2026-11-23T10:30:00Z"))));
        mvc.perform(get("/api/status-reports/5/history")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("SEND_BACK")).andExpect(jsonPath("$[0].detail").value("Add the failed ids"));
        when(review.history("pm1@example.test", 6L)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "You cannot see this report."));
        mvc.perform(get("/api/status-reports/6/history")).andExpect(status().isForbidden());
    }

    @Test
    void theEarlierVersionsOfAReportAreListedAndOpenedOneByOne_andARefusalKeepsItsStatus() throws Exception {
        java.time.Instant at = java.time.Instant.parse("2026-11-23T10:30:00Z");
        when(review.versions("pm1@example.test", 5L)).thenReturn(List.of(
                new DailyReportDtos.VersionItem(1, "Superseded", at, at, "Lead L", "Add the failed ids")));
        mvc.perform(get("/api/status-reports/5/versions")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].no").value(1)).andExpect(jsonPath("$[0].label").value("Superseded"))
                .andExpect(jsonPath("$[0].comment").value("Add the failed ids")).andExpect(jsonPath("$[0].decidedByName").value("Lead L"));

        when(review.version("pm1@example.test", 5L, 1)).thenReturn(new DailyReportDtos.VersionDetail(1, "Superseded", 10, "P1", "Daily - P1 - 23-11-2026",
                at, at, "Lead L", "Add the failed ids", DailyFixtures.valid(10L, "2026-11-23")));
        mvc.perform(get("/api/status-reports/5/versions/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.comment").value("Add the failed ids")).andExpect(jsonPath("$.body.summary").exists())
                .andExpect(jsonPath("$.projectName").value("P1"));

        when(review.version("pm1@example.test", 5L, 9)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Version not found"));
        mvc.perform(get("/api/status-reports/5/versions/9")).andExpect(status().isNotFound());
        when(review.versions("pm1@example.test", 6L)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "You cannot see this report."));
        mvc.perform(get("/api/status-reports/6/versions")).andExpect(status().isForbidden());
    }

    @Test
    void theQueueTakesTheReportTypeAndAnswersWeeklyRowsWithTheirMonday() throws Exception {
        when(review.queue(eq("pm1@example.test"), eq("weekly"), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(List.of(new DailyReportDtos.ReviewRow(9, 10, "P1", 1, "Emp A", "SUBMITTED", LocalDate.of(2026, 11, 27), "Weekly - P1 - 2026-11-23 to 2026-11-27",
                        null, true, "WEEKLY", LocalDate.of(2026, 11, 23), null, false, null, null)));
        mvc.perform(get("/api/status-reports/review").param("type", "weekly"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].reportType").value("WEEKLY"))
                .andExpect(jsonPath("$[0].periodStart").value("2026-11-23")).andExpect(jsonPath("$[0].periodDate").value("2026-11-27"));
    }

    @Test
    void approveAndSendBackPassTheVersionAndTheComment() throws Exception {
        mvc.perform(post("/api/status-reports/5/approve").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":3}")).andExpect(status().isOk());
        verify(review).approve("pm1@example.test", 5L, 3L);
        mvc.perform(post("/api/status-reports/5/send-back").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":3,\"comment\":\"Fix plan\"}")).andExpect(status().isOk());
        verify(review).sendBack("pm1@example.test", 5L, 3L, "Fix plan");
        mvc.perform(post("/api/status-reports/6/approve")).andExpect(status().isOk()); // no body: the service answers 422 VERSION_REQUIRED
        verify(review).approve("pm1@example.test", 6L, null);
    }

    @Test
    void forbiddenConflictAndValidationKeepTheirShapes() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_DECIDE)).when(review).approve(any(), anyLong(), any());
        mvc.perform(post("/api/status-reports/5/approve")).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value(StatusReportPolicy.CANNOT_DECIDE));
        doThrow(StatusReportRejection.conflict("STALE_VERSION", "changed")).when(review).sendBack(any(), anyLong(), any(), any());
        mvc.perform(post("/api/status-reports/5/send-back").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1,\"comment\":\"c\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("STALE_VERSION"));
        doThrow(StatusReportRejection.unprocessable("COMMENT_REQUIRED", "comment")).when(review).sendBack(any(), anyLong(), any(), isNull());
        mvc.perform(post("/api/status-reports/5/send-back").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("COMMENT_REQUIRED"));
    }

    @Test
    void theExcuseEndpointsListCreateAndDelete() throws Exception {
        when(excuses.excuse(eq("pm1@example.test"), any())).thenReturn(new DailyReportDtos.Excuse(LocalDate.of(2026, 11, 23), "On Hold", 7, "Admin One", null));
        mvc.perform(post("/api/admin/status-report-excuses").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\",\"reason\":\"On Hold\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.reason").value("On Hold"));
        mvc.perform(delete("/api/admin/status-report-excuses").param("projectId", "10").param("date", "2026-11-23")).andExpect(status().isOk());
        verify(excuses).unexcuse("pm1@example.test", 10L, "2026-11-23");
        when(excuses.list("pm1@example.test", 10L, null, null)).thenReturn(List.of());
        mvc.perform(get("/api/admin/status-report-excuses").param("projectId", "10")).andExpect(status().isOk());
        doThrow(StatusReportRejection.unprocessable("REASON_REQUIRED", "A reason is required")).when(excuses).excuse(any(), any());
        mvc.perform(post("/api/admin/status-report-excuses").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-23\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("REASON_REQUIRED"));
    }
}
