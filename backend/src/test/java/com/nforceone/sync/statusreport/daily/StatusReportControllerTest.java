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

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP shapes: 403 / 409 / 422 bodies and the withdraw route. The service is a mock; its rules are tested elsewhere. */
class StatusReportControllerTest {

    StatusReportService service = mock(StatusReportService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new StatusReportController(service)).setControllerAdvice(new GlobalExceptionHandler()).build();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("a@example.test", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theExcelDownloadIsAnAttachmentWithTheWorkbookTypeAndTheRightName() throws Exception {
        when(service.excel(eq("a@example.test"), eq(7L))).thenReturn(new DailyReportDtos.ExcelFile("Daily-Report-Alpha-24-11-2026.xlsx", new byte[]{1, 2, 3}));
        mvc.perform(get("/api/status-reports/7/excel")).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", DailyReportExcel.XLSX_TYPE))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("Daily-Report-Alpha-24-11-2026.xlsx")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    @Test
    void theExcelDownloadAnswersA404Or403LikeOpeningTheReport() throws Exception {
        when(service.excel(any(), eq(8L))).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found"));
        when(service.excel(any(), eq(9L))).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE));
        mvc.perform(get("/api/status-reports/8/excel")).andExpect(status().isNotFound());
        mvc.perform(get("/api/status-reports/9/excel")).andExpect(status().isForbidden());
    }

    @Test
    void a403FromThePolicyIsA403WithTheMessageOnly() throws Exception {
        when(service.board(eq("a@example.test"), any())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.NOT_POC));
        mvc.perform(get("/api/status-reports/board")).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value(StatusReportPolicy.NOT_POC));
    }

    @Test
    void ruleFailuresAre409WithTheCodeAndEveryRule() throws Exception {
        var rules = List.of(new DailyReportRules.RuleIssue("missed_days", "Submit the missing daily reports first", List.of(java.time.LocalDate.of(2026, 11, 23)), null));
        when(service.create(any(), any())).thenThrow(StatusReportRejection.rules(rules));
        mvc.perform(post("/api/status-reports").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10,\"date\":\"2026-11-24\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("RULES")).andExpect(jsonPath("$.rules[0].code").value("missed_days"));
    }

    @Test
    void validationFailuresAre422WithEveryIssue() throws Exception {
        var issues = List.of(new DailyReportIssue("summaryBlock.summary", "Summary", "Summary", "Summary is too long (max 4000 characters)", true));
        when(service.update(any(), anyLong(), any())).thenThrow(StatusReportRejection.validation(issues));
        mvc.perform(put("/api/status-reports/5").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("VALIDATION")).andExpect(jsonPath("$.issues[0].path").value("summaryBlock.summary"));
    }

    @Test
    void aDuplicateContentConflictCarriesThePointerToTheExistingReport() throws Exception {
        org.mockito.Mockito.doThrow(StatusReportRejection.conflict("DUPLICATE_CONTENT", "same content", 7L)).when(service).submit(any(), anyLong());
        mvc.perform(post("/api/status-reports/9/submit")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("DUPLICATE_CONTENT")).andExpect(jsonPath("$.existingReportId").value(7));
    }

    @Test
    void createAnswers201AndTheRoutesPassTheCallerAndIds() throws Exception {
        when(service.create(any(), any())).thenReturn(new DailyReportDtos.SaveResult(12, 0, List.of()));
        mvc.perform(post("/api/status-reports").contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":10}")).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(12));
        mvc.perform(delete("/api/status-reports/12")).andExpect(status().isOk());
        verify(service).delete("a@example.test", 12L);
        mvc.perform(post("/api/status-reports/12/copy")).andExpect(status().isCreated());
        verify(service).copy("a@example.test", 12L);
    }

    @Test
    void withdrawPassesTheCallerAndIdAndAnswersOk() throws Exception {
        mvc.perform(post("/api/status-reports/12/withdraw")).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
        verify(service).withdraw("a@example.test", 12L);
    }

    @Test
    void aWithdrawOfADecidedReportIs409WithItsReasonAndANonPocIs403() throws Exception {
        org.mockito.Mockito.doThrow(StatusReportRejection.conflict("BAD_STATE", "This report is approved and cannot be withdrawn.")).when(service).withdraw(any(), anyLong());
        mvc.perform(post("/api/status-reports/9/withdraw")).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("BAD_STATE"));
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN, "no")).when(service).withdraw(any(), org.mockito.ArgumentMatchers.eq(10L));
        mvc.perform(post("/api/status-reports/10/withdraw")).andExpect(status().isForbidden());
    }
}
