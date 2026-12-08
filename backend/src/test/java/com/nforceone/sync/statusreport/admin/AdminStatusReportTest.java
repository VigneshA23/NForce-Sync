package com.nforceone.sync.statusreport.admin;

import com.lowagie.text.pdf.PdfReader;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.ExportRequest;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Row;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/** The page's rules that do not need a database: the guard, state mapping, the export cap, file names and the two file formats. */
class AdminStatusReportTest {

    static Row row(long id, long projectId, String project, String state, LocalDate day) {
        return new Row(id, projectId, project, "Tara TL", "Pat PM", 7, "Olu POC", day, day, state,
                "PENDING".equals(state) ? null : "Pat PM", "PENDING".equals(state) ? null : "PM",
                "PENDING".equals(state) ? null : Instant.parse("2026-11-24T04:30:00Z"), "REJECTED".equals(state) ? "Add ticket numbers" : null);
    }

    AdminStatusReportRepository repo = mock(AdminStatusReportRepository.class);
    StatusReportStore store = mock(StatusReportStore.class);
    AdminStatusReportService service(int cap) {
        return new AdminStatusReportService(repo, new AdminStatusReportExporter(), store, new com.nforceone.sync.config.BusinessClock(java.time.ZoneId.of("Asia/Kolkata"), java.time.Clock.fixed(Instant.parse("2026-11-26T05:00:00Z"), java.time.ZoneOffset.UTC)), cap);
    }

    @Test
    void onlyAdminAndSuperAdminMayCallTheApi() {
        PreAuthorize guard = AdminStatusReportController.class.getAnnotation(PreAuthorize.class);
        assertThat(guard).isNotNull();
        assertThat(guard.value()).isEqualTo("hasAnyRole('ADMIN','SUPERADMIN')");
    }

    @Test
    void everyPageStateHasAPredicateAndAnUnknownOneHasNone() {
        assertThat(AdminStatusReportRepository.statePredicate("PENDING")).isEqualTo("r.state = 'SUBMITTED'");   // all three pending buckets together
        for (String s : List.of("PENDING_TL", "PENDING_PM", "ESCALATED", "APPROVED", "REJECTED")) {
            assertThat(AdminStatusReportRepository.statePredicate(s)).isEqualTo(AdminStatusReportRepository.BUCKET + " = '" + s + "'");
        }
        assertThat(AdminStatusReportRepository.statePredicate("PENDING' OR '1'='1")).isNull();   // never request text in the SQL
        assertThat(AdminStatusReportRepository.statePredicate("SENT_BACK")).isNull();              // the stored word is not a page state
        assertThat(AdminStatusReportRepository.roleLabel("SUPERADMIN")).isEqualTo("Super Admin");
    }

    @Test
    void theBucketSplitsASubmittedReportByWhoMustDecideItNow() {
        String b = AdminStatusReportRepository.BUCKET;
        // escalated first (it wins over the approver), then the PM as approver or no recorded approver, else the Team Lead
        assertThat(b.indexOf("r.escalated_at IS NOT NULL")).isLessThan(b.indexOf("'PENDING_PM'"));
        assertThat(b).contains("r.approver_id IS NULL OR r.approver_id = p.pm_id").contains("ELSE 'PENDING_TL'").contains("WHEN 'SENT_BACK' THEN 'REJECTED'");
    }

    @Test
    void theListCountsGivePendingAsTheSumOfItsThreeBucketsAndAllWithoutCountingItTwice() {
        when(repo.list(any(), any(), anyInt())).thenReturn(List.of());
        when(repo.counts(any(), any())).thenReturn(new java.util.LinkedHashMap<>(java.util.Map.of("PENDING_TL", 2, "PENDING_PM", 3, "ESCALATED", 1, "APPROVED", 4, "REJECTED", 5)));
        when(repo.options(any())).thenReturn(new AdminStatusReportDtos.Options(List.of(), List.of(), List.of(), List.of()));
        java.util.Map<String, Integer> counts = service(500).list("daily", null).counts();
        assertThat(counts).containsEntry("PENDING", 6).containsEntry("PENDING_TL", 2).containsEntry("PENDING_PM", 3).containsEntry("ESCALATED", 1)
                .containsEntry("APPROVED", 4).containsEntry("REJECTED", 5).containsEntry("ALL", 15);
    }

    static Row weeklyRow(long id, long projectId, String project, String state, LocalDate monday) {
        return new Row(id, projectId, project, "Tara TL", "Pat PM", 7, "Olu POC", monday, monday.plusDays(4), state, null, null, null, null);
    }

    @Test
    void theTypeParameterPicksTheStoredTypeAndAnythingElseIsA400() {
        assertThat(AdminStatusReportService.reportType(null)).isEqualTo("DAILY");
        assertThat(AdminStatusReportService.reportType("")).isEqualTo("DAILY");
        assertThat(AdminStatusReportService.reportType("Daily")).isEqualTo("DAILY");
        assertThat(AdminStatusReportService.reportType("WEEKLY")).isEqualTo("WEEKLY");
        assertThatThrownBy(() -> service(500).list("monthly", null)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> AdminStatusReportRepository.base("DAILY' OR '1'='1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyRepositoryQueryIsScopedToOneTypeAndNeverReachesADraft() {
        assertThat(AdminStatusReportRepository.base("DAILY")).contains("report_type = 'DAILY'").doesNotContain("WEEKLY").doesNotContain("'DRAFT'");
        assertThat(AdminStatusReportRepository.base("WEEKLY")).contains("report_type = 'WEEKLY'").doesNotContain("DAILY").doesNotContain("'DRAFT'");
    }

    @Test
    void theWeeklyTabListsOnlyWeeklyRowsAndSaysSo() {
        when(repo.list(org.mockito.ArgumentMatchers.eq("WEEKLY"), any(), any(Integer.class))).thenReturn(List.of(weeklyRow(1, 1, "A", "PENDING", LocalDate.of(2026, 11, 23))));
        when(repo.counts(org.mockito.ArgumentMatchers.eq("WEEKLY"), any())).thenReturn(new java.util.LinkedHashMap<>(java.util.Map.of("PENDING", 1)));
        var res = service(500).list("weekly", null);
        assertThat(res.type()).isEqualTo("weekly");
        assertThat(res.rows()).hasSize(1);
        assertThat(res.counts().get("ALL")).isEqualTo(1);
        verify(repo, never()).list(org.mockito.ArgumentMatchers.eq("DAILY"), any(), any(Integer.class));
    }

    @Test
    void weeklyFileNamesUseTheWeekEndingAndTheWeeklyWord() {
        LocalDate monday = LocalDate.of(2026, 11, 23);
        assertThat(AdminStatusReportService.filename("WEEKLY", "report", List.of(weeklyRow(1, 1, "Apollo Billing", "APPROVED", monday)), "pdf"))
                .isEqualTo("status-report_weekly_apollo-billing_2026-11-27.pdf");
        assertThat(AdminStatusReportService.filename("WEEKLY", "selection",
                List.of(weeklyRow(1, 1, "A", "APPROVED", monday), weeklyRow(2, 2, "B", "PENDING", monday.plusDays(7))), "xlsx"))
                .isEqualTo("status-reports_weekly_2026-11-27_2026-12-04.xlsx");
    }

    @Test
    void aWeeklyExcelHasWeekStartAndEndColumnsAndNoDailyContentColumns() throws Exception {
        byte[] bytes = new AdminStatusReportExporter().excel("WEEKLY", List.of(
                new AdminStatusReportExporter.Item(weeklyRow(1, 1, "Apollo", "APPROVED", LocalDate.of(2026, 11, 23)), null)));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Week starting");
            assertThat(sheet.getRow(0).getLastCellNum()).isEqualTo((short) 10);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("23-11-2026");
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("27-11-2026");
            assertThat(sheet.getRow(1).getCell(4).getStringCellValue()).isEqualTo("Approved");
        }
    }

    @Test
    void aWeeklyPdfIsOnePagePerReport() throws Exception {
        byte[] bytes = new AdminStatusReportExporter().pdf("WEEKLY", List.of(
                new AdminStatusReportExporter.Item(weeklyRow(1, 1, "A", "APPROVED", LocalDate.of(2026, 11, 23)), null),
                new AdminStatusReportExporter.Item(weeklyRow(2, 1, "A", "PENDING", LocalDate.of(2026, 11, 30)), null)));
        assertThat(new PdfReader(bytes).getNumberOfPages()).isEqualTo(2);
    }

    @Test
    void anExportAboveTheCapIsAClear413AndNothingIsBuilt() {
        when(repo.list(org.mockito.ArgumentMatchers.eq("DAILY"), any(), org.mockito.ArgumentMatchers.eq(3))).thenReturn(List.of(
                row(1, 1, "A", "APPROVED", LocalDate.of(2026, 11, 23)), row(2, 1, "A", "APPROVED", LocalDate.of(2026, 11, 24)),
                row(3, 1, "A", "APPROVED", LocalDate.of(2026, 11, 25))));
        assertThatThrownBy(() -> service(2).export(new ExportRequest("daily", "xlsx", "filter", null, new Filters(null, null, null, null, null, null, null, null))))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                    assertThat(e.getReason()).contains("limit is 2");
                });
        assertThatThrownBy(() -> service(2).export(new ExportRequest("daily", "pdf", "selection", List.of(1L, 2L, 3L), null)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        verify(store, never()).find(1L);
    }

    @Test
    void aDraftIdInTheRequestIsJustNotFound() {
        when(repo.byIds(any(), any())).thenReturn(List.of()); // the repository's SQL only ever returns SUBMITTED / APPROVED / SENT_BACK
        assertThatThrownBy(() -> service(500).export(new ExportRequest("daily", "pdf", "report", List.of(99L), null)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void fileNamesFollowTheRule() {
        LocalDate d = LocalDate.of(2026, 11, 24);
        assertThat(AdminStatusReportService.filename("DAILY", "report", List.of(row(1, 1, "Apollo Billing", "APPROVED", d)), "pdf"))
                .isEqualTo("status-report_daily_apollo-billing_2026-11-24.pdf");
        assertThat(AdminStatusReportService.filename("DAILY", "group", List.of(row(1, 1, "Apollo Billing", "APPROVED", d), row(2, 1, "Apollo Billing", "PENDING", d)), "xlsx"))
                .isEqualTo("status-report_daily_apollo-billing_2026-11-24.xlsx");
        assertThat(AdminStatusReportService.filename("DAILY", "selection", List.of(row(1, 1, "A", "APPROVED", d), row(2, 2, "B", "PENDING", d.plusDays(3))), "xlsx"))
                .isEqualTo("status-reports_daily_2026-11-24_2026-11-27.xlsx");
    }

    @Test
    void excelHasOneSheetPerProjectAndOneRowPerReport() throws Exception {
        LocalDate d = LocalDate.of(2026, 11, 24);
        byte[] bytes = new AdminStatusReportExporter().excel("DAILY", List.of(
                new AdminStatusReportExporter.Item(row(1, 1, "Apollo", "APPROVED", d), null),
                new AdminStatusReportExporter.Item(row(2, 1, "Apollo", "REJECTED", d.minusDays(1)), null),
                new AdminStatusReportExporter.Item(row(3, 2, "Helix: Mobile", "PENDING", d), null)));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(3); // header + 2
            assertThat(wb.getSheetAt(1).getSheetName()).doesNotContain(":");
            assertThat(wb.getSheetAt(0).getRow(2).getCell(3).getStringCellValue()).isEqualTo("Rejected");
            assertThat(wb.getSheetAt(0).getRow(1).getCell(5).getStringCellValue()).endsWith("IST");
        }
    }

    @Test
    void sheetNamesStayUnique() {
        HashSet<String> used = new HashSet<>();
        assertThat(AdminStatusReportExporter.sheetName("Same", used)).isEqualTo("Same");
        assertThat(AdminStatusReportExporter.sheetName("same", used)).isEqualTo("same 2");
    }

    @Test
    void pdfHoldsOneReportPerPage() throws Exception {
        LocalDate d = LocalDate.of(2026, 11, 24);
        byte[] bytes = new AdminStatusReportExporter().pdf("DAILY", List.of(
                new AdminStatusReportExporter.Item(row(1, 1, "A", "APPROVED", d), null),
                new AdminStatusReportExporter.Item(row(2, 1, "A", "PENDING", d.minusDays(1)), null),
                new AdminStatusReportExporter.Item(row(3, 2, "B", "REJECTED", d), null)));
        assertThat(new PdfReader(bytes).getNumberOfPages()).isEqualTo(3);
        assertThat(Optional.of(bytes).get()).isNotEmpty();
    }
}
