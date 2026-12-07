package com.nforceone.sync.statusreport.daily;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Excel export of a Daily Report: its layout, its live formulas, and (against the file the page's preview is also checked with)
 * that its totals and "% of planned executed" are exactly the numbers the preview shows. Reads the generated file back with POI.
 */
class DailyReportExcelTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static XSSFWorkbook open(byte[] bytes) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(bytes));
    }

    private static List<String> allText(XSSFSheet sheet) {
        List<String> out = new ArrayList<>();
        for (Row r : sheet) for (Cell c : r) if (c.getCellType() == CellType.STRING) out.add(c.getStringCellValue());
        return out;
    }

    private static Row rowWithFirstCell(XSSFSheet sheet, String text) {
        for (Row r : sheet) {
            Cell c = r.getCell(0);
            if (c != null && c.getCellType() == CellType.STRING && c.getStringCellValue().equals(text)) return r;
        }
        throw new AssertionError("no row starts with \"" + text + "\"");
    }

    private static Cell valueNextTo(XSSFSheet sheet, String label) {
        for (Row r : sheet) for (Cell c : r) {
            if (c.getCellType() == CellType.STRING && c.getStringCellValue().equals(label)) return r.getCell(c.getColumnIndex() + 1);
        }
        throw new AssertionError("no cell \"" + label + "\"");
    }

    /* -------------------------------------------------------------------------------------------- shared with the page */

    @Test
    void theTotalsAndThePercentageMatchTheFileTheWebPreviewIsCheckedWith() throws Exception {
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream("/statusreport/daily-totals-cases.json")) {
            assertNotNull(in, "the shared totals cases are missing from the test resources");
            cases = JSON.readTree(in).get("cases");
        }
        assertTrue(cases.size() >= 10, "the shared cases file looks truncated");
        for (JsonNode c : cases) {
            String name = c.get("name").asText();
            List<DailyReportBody.TestRow> rows = new ArrayList<>();
            for (JsonNode t : c.get("tests")) rows.add(new DailyReportBody.TestRow("m", text(t, "planned"), text(t, "executed"), text(t, "passed"), text(t, "failed"), text(t, "blocked"), "r"));
            DailyReportBody body = DailyFixtures.valid(10L, "2026-11-23");
            body = new DailyReportBody(body.projectId(), body.sprint(), body.sprintStart(), body.sprintEnd(), body.date(), body.preparedBy(), body.reviewedBy(),
                    body.status(), body.summary(), body.scope(), body.devSummary(), body.qaSummary(), rows, body.defects(), body.blockers(), body.plan(), null);

            try (XSSFWorkbook wb = open(DailyReportExcel.render(body, "Project One"))) {
                Row total = rowWithFirstCell(wb.getSheetAt(0), "Total");
                JsonNode want = c.get("totals");
                String[] keys = {"planned", "executed", "passed", "failed", "blocked"};
                for (int i = 0; i < keys.length; i++) {
                    Cell cell = total.getCell(i + 1);
                    assertEquals(CellType.FORMULA, cell.getCellType(), name + ": " + keys[i] + " is a live formula");
                    assertEquals(want.get(keys[i]).asLong(), (long) cell.getNumericCellValue(), name + ": total " + keys[i]);
                }
                assertEquals(c.get("summary").asText(), total.getCell(6).getStringCellValue(), name + ": summary text");
                // and the Java helper the rest of the backend can use says the same
                assertEquals(c.get("summary").asText(), DailyReportExcel.executedSummary(want.get("planned").asLong(), want.get("executed").asLong()), name);
            }
        }
    }

    private static String text(JsonNode t, String key) {
        JsonNode v = t.get(key);
        return v == null || v.isNull() ? null : v.asText();
    }

    /* ------------------------------------------------------------------------------------------------------ layout */

    @Test
    void theWorkbookHasTheMasterDailyReportLayout() throws Exception {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-24");
        b = new DailyReportBody(b.projectId(), "3", "2026-11-02", "2026-11-27", "2026-11-24", "Emp A", "Lead One", "Amber", "Summary text", "Scope text",
                "Dev text", "QA text", b.tests(), b.defects(),
                List.of(new DailyReportBody.BlockerRow("API is down", "Ravi", "2026-11-23", "Open", "Waiting on infra")), List.of("Continue sprint 3 work", "  ", "Retest login"), null);
        try (XSSFWorkbook wb = open(DailyReportExcel.render(b, "Alpha Platform"))) {
            assertEquals(1, wb.getNumberOfSheets());
            XSSFSheet s = wb.getSheetAt(0);
            assertEquals(DailyReportExcel.SHEET_NAME, s.getSheetName());
            assertEquals(DailyReportExcel.BANNER, s.getRow(0).getCell(0).getStringCellValue());

            assertEquals("Alpha Platform", valueNextTo(s, "Project").getStringCellValue());
            assertEquals(3.0, valueNextTo(s, "Sprint number").getNumericCellValue());
            // dates are real Excel dates shown as dd-mm-yyyy (not dd-mmm-yyyy, not month first)
            for (String label : new String[]{"Sprint start", "Sprint end", "Date"}) {
                assertEquals("dd-mm-yyyy", valueNextTo(s, label).getCellStyle().getDataFormatString(), label);
            }
            assertEquals("dd-mm-yyyy", rowWithFirstCell(s, "API is down").getCell(3).getCellStyle().getDataFormatString());
            assertEquals(java.time.LocalDate.of(2026, 11, 2), valueNextTo(s, "Sprint start").getLocalDateTimeCellValue().toLocalDate());
            assertEquals(java.time.LocalDate.of(2026, 11, 27), valueNextTo(s, "Sprint end").getLocalDateTimeCellValue().toLocalDate());
            assertEquals(java.time.LocalDate.of(2026, 11, 24), valueNextTo(s, "Date").getLocalDateTimeCellValue().toLocalDate());
            assertEquals("Emp A", valueNextTo(s, "Prepared by").getStringCellValue());
            assertEquals("Lead One", valueNextTo(s, "Reviewed by").getStringCellValue());
            assertEquals("Amber", valueNextTo(s, "Today's status").getStringCellValue());
            assertTrue(allText(s).containsAll(List.of("Green", "Amber", "Red", "On track", "Watch", "Critical / blocked")), "the status legend");

            assertEquals("Summary text", valueNextTo(s, "Summary").getStringCellValue());
            assertEquals("Scope text", valueNextTo(s, "Scope").getStringCellValue());
            assertEquals("Dev text", valueNextTo(s, "Dev Summary").getStringCellValue());
            assertEquals("QA text", valueNextTo(s, "QA Summary").getStringCellValue());

            assertTrue(allText(s).containsAll(List.of("Test execution", "Module", "Planned", "Executed", "Passed", "Failed", "Blocked", "Remarks", "Total")));
            Row login = rowWithFirstCell(s, "Login");
            assertEquals(10.0, login.getCell(1).getNumericCellValue());
            assertEquals("On track", login.getCell(6).getStringCellValue());

            assertTrue(allText(s).containsAll(List.of("Defects raised today", "Raised today", "Closed today", "Open now", "Critical / High open", "Comments", "Count")));
            Row count = rowWithFirstCell(s, "Count");
            assertEquals(2.0, count.getCell(1).getNumericCellValue());
            assertEquals(3.0, count.getCell(3).getNumericCellValue());
            assertEquals("Two new, one closed", count.getCell(5).getStringCellValue());

            Row blocker = rowWithFirstCell(s, "API is down");
            assertEquals("Ravi", blocker.getCell(2).getStringCellValue());
            assertEquals(java.time.LocalDate.of(2026, 11, 23), blocker.getCell(3).getLocalDateTimeCellValue().toLocalDate());
            assertEquals("Open", blocker.getCell(4).getStringCellValue());
            assertEquals("Waiting on infra", blocker.getCell(5).getStringCellValue());

            assertTrue(allText(s).contains("Plan for tomorrow"));
            assertTrue(allText(s).contains("• Continue sprint 3 work"));
            assertTrue(allText(s).contains("• Retest login"));
            assertFalse(allText(s).stream().anyMatch(t -> t.trim().equals("•")), "a blank plan item is not written");
        }
    }

    @Test
    void theTotalsAreLiveFormulasSoEditingTheSheetKeepsThemRight() throws Exception {
        try (XSSFWorkbook wb = open(DailyReportExcel.render(DailyFixtures.valid(10L, "2026-11-24"), "P"))) {
            XSSFSheet s = wb.getSheetAt(0);
            Row total = rowWithFirstCell(s, "Total");
            assertEquals("SUM(B" + (total.getRowNum()) + ":B" + (total.getRowNum()) + ")", total.getCell(1).getCellFormula());   // one data row above
            assertTrue(total.getCell(6).getCellFormula().contains("% of planned executed"));
            assertTrue(total.getCell(6).getCellFormula().contains("No tests planned"));
            assertTrue(wb.getForceFormulaRecalculation(), "Excel recalculates on open");
        }
    }

    @Test
    void thereIsNoDraftPendingOrApprovedStampAnywhereInTheFile() throws Exception {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-24");
        try (XSSFWorkbook wb = open(DailyReportExcel.render(b, "Alpha Platform"))) {
            XSSFSheet s = wb.getSheetAt(0);
            List<String> text = allText(s);
            text.add(s.getFooter().getLeft());
            text.add(s.getFooter().getCenter());
            text.add(s.getFooter().getRight());
            text.add(s.getHeader().getLeft());
            text.add(s.getHeader().getCenter());
            text.add(s.getHeader().getRight());
            text.add(wb.getProperties().getCoreProperties().getTitle());
            text.add(wb.getProperties().getCoreProperties().getSubject());
            for (String t : text) {
                if (t == null) continue;
                String low = t.toLowerCase(Locale.ROOT);
                for (String word : new String[]{"draft", "pending", "approved", "rejected", "sent back", "escalated"}) {
                    assertFalse(low.contains(word), "\"" + t + "\" carries a state stamp (" + word + ")");
                }
            }
            assertEquals("NForce One", wb.getProperties().getCoreProperties().getCreator());
        }
    }

    @Test
    void statusAndFailedBlockedAreColouredByRulesSoTheyFollowEdits() throws Exception {
        try (XSSFWorkbook wb = open(DailyReportExcel.render(DailyFixtures.valid(10L, "2026-11-24"), "P"))) {
            XSSFSheet s = wb.getSheetAt(0);
            // one rule set on the status cell, and one ">0" rule on each Failed and Blocked cell
            assertEquals(3, s.getSheetConditionalFormatting().getNumConditionalFormattings());
            assertEquals(3, s.getSheetConditionalFormatting().getConditionalFormattingAt(0).getNumberOfRules());
        }
    }

    @Test
    void aValueThatLooksLikeAFormulaIsStoredAsTextAndNeverEvaluated() throws Exception {
        DailyReportBody b = DailyFixtures.valid(10L, "2026-11-24");
        b = new DailyReportBody(b.projectId(), b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(), "=1+1", "@SUM(A1)", b.status(), "=HYPERLINK(\"http://x\",\"y\")",
                "+cmd", "-2+3", "@x", b.tests(), b.defects(), b.blockers(), b.plan(), null);
        try (XSSFWorkbook wb = open(DailyReportExcel.render(b, "=P"))) {
            XSSFSheet s = wb.getSheetAt(0);
            for (String label : new String[]{"Prepared by", "Reviewed by", "Summary", "Scope", "Dev Summary", "QA Summary", "Project"}) {
                Cell c = valueNextTo(s, label);
                assertEquals(CellType.STRING, c.getCellType(), label + " is a text cell");
            }
            assertEquals("=1+1", valueNextTo(s, "Prepared by").getStringCellValue());
        }
    }

    @Test
    void anEmptyDraftStillMakesAValidFileWithBlankValuesAndZeroTotals() throws Exception {
        try (XSSFWorkbook wb = open(DailyReportExcel.render(DailyFixtures.draftOnly(10L, "2026-11-24"), "Alpha Platform"))) {
            XSSFSheet s = wb.getSheetAt(0);
            Row total = rowWithFirstCell(s, "Total");
            assertEquals(0L, (long) total.getCell(1).getNumericCellValue());
            assertEquals("No tests planned", total.getCell(6).getStringCellValue());
            assertFalse(allText(s).contains("Blockers"), "no blockers table when there are none");
            assertFalse(allText(s).contains("Plan for tomorrow"), "no plan list when there are no items");
        }
    }
}
