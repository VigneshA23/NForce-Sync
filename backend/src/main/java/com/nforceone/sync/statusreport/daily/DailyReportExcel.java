package com.nforceone.sync.statusreport.daily;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.ComparisonOperator;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.PageMargin;
import org.apache.poi.ss.usermodel.PatternFormatting;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFConditionalFormattingRule;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFFontFormatting;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFPatternFormatting;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFSheetConditionalFormatting;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Daily Project Status Report as an Excel workbook, laid out like the NForce One master Daily Report: a banner, the Details block
 * (with the Green / Amber / Red legend), the Summary rows, Test execution with totals, Defects, Blockers and the Plan for tomorrow.
 *
 * <p>Totals are live formulas ({@code SUM}) and so is the "% of planned executed" cell, so editing the sheet keeps them right; their
 * cached values are filled in too, so a viewer that does not recalculate still shows them. The page's preview shows the same numbers
 * (both are checked against statusreport/daily-totals-cases.json). Only whole numbers 0 to {@link DailyReportValidator#MAX_INT} are
 * written to a number cell; anything else leaves the cell empty, exactly as the preview adds nothing for it.
 *
 * <p>There is deliberately no Draft / Pending / Approved stamp anywhere in the file: the workbook is the report, not its state.
 * Every text value is written as a string cell, so a value that starts with "=" is shown as text and never evaluated.
 */
public final class DailyReportExcel {

    public static final String SHEET_NAME = "Daily Report";
    public static final String BANNER = "NForce One   |   Daily Project Status Report";
    public static final String XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static final double[] COL_WIDTHS = {26, 14, 14, 14, 14, 14, 14, 34, 3, 12, 20};
    private static final int LAST_COL = 11;   // K: the logo / status legend column

    private static final String BRAND_BLACK = "0B0B0B", BRAND_MAROON = "7A1F2E";
    private static final String SURFACE_LIGHT = "EDEDED", SURFACE_MID = "E8E8E8", WHITE = "FFFFFF", STATUS_HEADER = "4F81BD";
    private static final String TEXT_BODY = "262626", TEXT_MUTED = "4A4A4A";
    private static final String[][] RAG = {   // name, font, fill, legend
            {"Green", "1B7F3B", "E3F2E5", "On track"}, {"Amber", "9A6700", "FDF2DC", "Watch"}, {"Red", "CC1614", "FBE4E4", "Critical / blocked"}};

    private DailyReportExcel() {}

    /** The workbook for one report, as bytes. {@code projectName} is the project the report belongs to. */
    public static byte[] render(DailyReportBody b, String projectName) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            new Builder(wb, b, projectName).build();
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the Excel file: " + e.getMessage(), e);
        }
    }

    /** A cell value for a count: the whole number it holds, or null when it is blank or not a whole number in range (it adds nothing). */
    static Long count(String s) {
        Long n = DailyReportValidator.parseWhole(s);
        return n != null && n >= 0 && n <= DailyReportValidator.MAX_INT ? n : null;
    }

    /**
     * "75% of planned executed", or "No tests planned". Rounds half up with integer arithmetic only, so the Excel formula, this method
     * and the page's preview can never differ by a floating-point edge.
     */
    public static String executedSummary(long planned, long executed) {
        if (planned <= 0) return "No tests planned";
        return Math.floorDiv(200 * executed + planned, 2 * planned) + "% of planned executed";
    }

    /* ------------------------------------------------------------------------------------------------------ builder */

    private record Spec(String fill, boolean bold, String fontColor, int size, HorizontalAlignment h, VerticalAlignment v, boolean wrap,
                        String numFmt, int indent, boolean border) {}

    private static final class Builder {
        final XSSFWorkbook wb;
        final XSSFSheet sheet;
        final DailyReportBody b;
        final String projectName;
        final Map<Spec, XSSFCellStyle> styles = new HashMap<>();
        final Map<String, XSSFCellStyle> framed = new HashMap<>();
        final List<String> redWhenPositive = new ArrayList<>();
        String statusRef;
        int row = 0;   // 0-based index of the next row to write

        Builder(XSSFWorkbook wb, DailyReportBody b, String projectName) {
            this.wb = wb;
            this.b = b;
            this.projectName = projectName == null ? "" : projectName;
            this.sheet = wb.createSheet(SHEET_NAME);
        }

        static XSSFColor rgb(String hex) {
            return new XSSFColor(new byte[]{(byte) Integer.parseInt(hex.substring(0, 2), 16), (byte) Integer.parseInt(hex.substring(2, 4), 16),
                    (byte) Integer.parseInt(hex.substring(4, 6), 16)}, null);
        }

        /* ---- styles ---- */

        Spec plain() { return new Spec(null, false, TEXT_BODY, 10, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, null, 0, true); }

        XSSFCellStyle style(Spec s) {
            return styles.computeIfAbsent(s, k -> {
                XSSFCellStyle st = wb.createCellStyle();
                XSSFFont f = wb.createFont();
                f.setFontName("Times New Roman");
                f.setFontHeightInPoints((short) k.size());
                f.setBold(k.bold());
                f.setColor(rgb(k.fontColor()));
                st.setFont(f);
                if (k.fill() != null) {
                    st.setFillForegroundColor(rgb(k.fill()));
                    st.setFillPattern(FillPatternType.SOLID_FOREGROUND);
                }
                st.setAlignment(k.h());
                st.setVerticalAlignment(k.v());
                st.setWrapText(k.wrap());
                st.setIndention((short) k.indent());
                if (k.numFmt() != null) st.setDataFormat(wb.createDataFormat().getFormat(k.numFmt()));
                if (k.border()) {
                    XSSFColor line = rgb(BRAND_BLACK);
                    st.setBorderTop(BorderStyle.THIN); st.setBorderBottom(BorderStyle.THIN);
                    st.setBorderLeft(BorderStyle.THIN); st.setBorderRight(BorderStyle.THIN);
                    st.setTopBorderColor(line); st.setBottomBorderColor(line); st.setLeftBorderColor(line); st.setRightBorderColor(line);
                }
                return st;
            });
        }

        Spec fill(String hex) { Spec p = plain(); return new Spec(hex, p.bold(), p.fontColor(), p.size(), p.h(), p.v(), p.wrap(), p.numFmt(), p.indent(), p.border()); }
        Spec with(Spec s, Boolean bold, String color, Integer size, HorizontalAlignment h, VerticalAlignment v, Boolean wrap, String numFmt, Integer indent) {
            return new Spec(s.fill(), bold != null ? bold : s.bold(), color != null ? color : s.fontColor(), size != null ? size : s.size(),
                    h != null ? h : s.h(), v != null ? v : s.v(), wrap != null ? wrap : s.wrap(), numFmt != null ? numFmt : s.numFmt(),
                    indent != null ? indent : s.indent(), s.border());
        }
        Spec label() { return with(fill(SURFACE_LIGHT), true, BRAND_MAROON, null, null, null, null, null, null); }

        /* ---- cells ---- */

        XSSFRow rowAt(int r) { XSSFRow x = sheet.getRow(r); return x != null ? x : sheet.createRow(r); }

        /** Writes {@code value} in the cell at 1-based column {@code start}, merged across {@code span} columns, every cell of the span styled. */
        XSSFCell put(int r, int start, int span, Object value, Spec spec) {
            XSSFRow x = rowAt(r);
            XSSFCellStyle st = style(spec);
            for (int c = start; c < start + span; c++) {
                XSSFCell cell = x.getCell(c - 1) != null ? x.getCell(c - 1) : x.createCell(c - 1);
                cell.setCellStyle(st);
            }
            if (span > 1) sheet.addMergedRegion(new CellRangeAddress(r, r, start - 1, start + span - 2));
            XSSFCell first = x.getCell(start - 1);
            if (value instanceof String s) first.setCellValue(s);
            else if (value instanceof Long n) first.setCellValue(n.doubleValue());
            else if (value instanceof LocalDate d) first.setCellValue(d);
            return first;
        }

        static double widthOf(int start, int span) {
            double w = 0;
            for (int c = start; c < start + span; c++) w += c - 1 < COL_WIDTHS.length ? COL_WIDTHS[c - 1] : 10;
            return w;
        }

        static int linesFor(String text, double width) {
            int perLine = Math.max(8, (int) Math.floor(width * 1.05));
            int n = 0;
            for (String line : (text == null ? "" : text).split("\n", -1)) n += Math.max(1, (int) Math.ceil(line.length() / (double) perLine));
            return n;
        }

        void height(int r, double pts) { rowAt(r).setHeightInPoints((float) pts); }

        /* ---- blocks ---- */

        void build() {
            for (int i = 0; i < COL_WIDTHS.length; i++) sheet.setColumnWidth(i, (int) Math.round(COL_WIDTHS[i] * 256));
            sheet.setDisplayGridlines(false);
            sheet.setZoom(85);
            sheet.setTabColor(rgb(BRAND_BLACK));
            wb.getProperties().getCoreProperties().setCreator("NForce One");

            banner();
            details();
            summary();
            tests();
            defects();
            blockers();
            plan();

            int last = row - 1;
            frame(last);
            conditionalFormatting();
            printSetup(last);
            XSSFFormulaEvaluator.evaluateAllFormulaCells(wb);   // cache the results so a viewer that does not recalculate shows them
            wb.setForceFormulaRecalculation(true);
        }

        void banner() {
            height(row, 35);
            Spec s = with(fill(BRAND_BLACK), true, WHITE, 16, null, null, false, null, 1);
            for (int c = 1; c <= LAST_COL; c++) put(row, c, 1, null, s);
            sheet.addMergedRegion(new CellRangeAddress(row, row, 0, LAST_COL - 1));
            put(row, 1, 1, BANNER, s);
            row++;
            height(row, 3.75);
            for (int c = 1; c <= LAST_COL; c++) put(row, c, 1, null, with(fill(SURFACE_LIGHT), null, null, null, null, null, null, null, null));
            row++;
        }

        void bar(String title) {
            height(row, 18.75);
            put(row, 1, 8, title, with(fill(BRAND_BLACK), true, WHITE, 11, null, null, false, null, 1));
            row++;
        }

        void details() {
            height(row, 18.75);
            put(row, 1, 8, "Details", with(fill(BRAND_BLACK), true, WHITE, 11, null, null, false, null, 1));
            put(row, 10, 2, "Status", with(fill(STATUS_HEADER), true, WHITE, 12, HorizontalAlignment.CENTER, null, false, null, null));
            row++;
            String date = "dd-mmm-yyyy";
            Spec value = fill(WHITE);
            Object[][] left = {{"Project", projectName}, {"Sprint number", number(b.sprint())}, {"Sprint start", day(b.sprintStart())}, {"Sprint end", day(b.sprintEnd())}};
            Object[][] right = {{"Date", day(b.date())}, {"Prepared by", text(b.preparedBy())}, {"Reviewed by", text(b.reviewedBy())}, {"Today's status", text(b.status())}};
            for (int i = 0; i < 4; i++) {
                height(row, 18);
                for (int side = 0; side < 2; side++) {
                    Object[] pair = (side == 0 ? left : right)[i];
                    int start = side == 0 ? 1 : 4;
                    put(row, start, 1, pair[0], label());
                    Object v = pair[1];
                    Spec vs = v instanceof LocalDate ? with(value, null, null, null, HorizontalAlignment.LEFT, null, null, date, null) : value;
                    boolean rag = side == 1 && i == 3;
                    if (rag) vs = with(value, true, null, null, HorizontalAlignment.CENTER, null, null, null, null);
                    put(row, start + 1, 2, v, vs);
                    if (rag) statusRef = new CellReference(row, start).formatAsString();
                }
                if (i < RAG.length) {
                    String[] t = RAG[i];
                    put(row, 10, 1, t[0], with(fill(t[2]), true, t[1], null, HorizontalAlignment.CENTER, null, null, null, null));
                    put(row, 11, 1, t[3], with(plain(), null, TEXT_MUTED, 9, null, null, null, null, null));
                }
                row++;
            }
            row++;
        }

        void summary() {
            String[][] rows = {{"Summary", b.summary()}, {"Scope", b.scope()}, {"Dev Summary", b.devSummary()}, {"QA Summary", b.qaSummary()}};
            for (String[] r : rows) {
                String txt = text(r[1]);
                height(row, Math.max(18, linesFor(txt, widthOf(2, 7)) * 13.5 + 6));
                put(row, 1, 1, r[0], label());
                put(row, 2, 7, txt, with(fill(WHITE), null, null, null, HorizontalAlignment.LEFT, VerticalAlignment.TOP, true, null, null));
                row++;
            }
            row++;
        }

        void tests() {
            bar("Test execution");
            height(row, 30);
            Spec head = with(fill(SURFACE_MID), true, BRAND_MAROON, null, HorizontalAlignment.CENTER, null, null, null, null);
            String[] heads = {"Module", "Planned", "Executed", "Passed", "Failed", "Blocked"};
            for (int i = 0; i < heads.length; i++) put(row, i + 1, 1, heads[i], head);
            put(row, 7, 2, "Remarks", head);
            row++;
            List<DailyReportBody.TestRow> tests = b.testsOrEmpty().isEmpty() ? List.of(new DailyReportBody.TestRow(null, null, null, null, null, null, null)) : b.testsOrEmpty();
            int first = row;
            for (int i = 0; i < tests.size(); i++) {
                DailyReportBody.TestRow t = tests.get(i);
                Spec alt = fill(i % 2 == 1 ? SURFACE_LIGHT : WHITE);
                Spec num = with(alt, null, null, null, HorizontalAlignment.CENTER, null, null, "0", null);
                String module = text(t.module()), remarks = text(t.remarks());
                height(row, Math.max(18, Math.max(linesFor(module, widthOf(1, 1)), linesFor(remarks, widthOf(7, 2))) * 13.5 + 5));
                put(row, 1, 1, module, alt);
                String[] cells = {t.planned(), t.executed(), t.passed(), t.failed(), t.blocked()};
                for (int c = 0; c < 5; c++) put(row, c + 2, 1, count(cells[c]), num);
                redWhenPositive.add(new CellReference(row, 4).formatAsString());   // Failed
                redWhenPositive.add(new CellReference(row, 5).formatAsString());   // Blocked
                put(row, 7, 2, remarks, alt);
                row++;
            }
            int lastData = row - 1;
            height(row, 18);
            Spec total = with(fill(SURFACE_MID), true, BRAND_BLACK, null, null, null, null, null, null);
            Spec totalNum = with(total, null, null, null, HorizontalAlignment.CENTER, null, null, "0", null);
            put(row, 1, 1, "Total", total);
            for (int c = 2; c <= 6; c++) {
                String col = CellReference.convertNumToColString(c - 1);
                put(row, c, 1, null, totalNum).setCellFormula("SUM(" + col + (first + 1) + ":" + col + (lastData + 1) + ")");
            }
            int tr = row + 1;   // 1-based row number of the totals, for the formula text
            put(row, 7, 2, null, total).setCellFormula("IF(B" + tr + "<=0,\"No tests planned\",INT((200*C" + tr + "+B" + tr + ")/(2*B" + tr + "))&\"% of planned executed\")");
            row += 2;
        }

        void defects() {
            bar("Defects raised today");
            height(row, 30);
            Spec head = with(fill(SURFACE_MID), true, BRAND_MAROON, null, HorizontalAlignment.CENTER, null, null, null, null);
            put(row, 1, 1, "", head);
            String[] heads = {"Raised today", "Closed today", "Open now", "Critical / High open"};
            for (int i = 0; i < heads.length; i++) put(row, i + 2, 1, heads[i], head);
            put(row, 6, 3, "Comments", head);
            row++;
            DailyReportBody.Defects d = b.defectsOrEmpty();
            String comments = text(d.comments());
            height(row, Math.max(18, linesFor(comments, widthOf(6, 3)) * 13.5 + 5));
            put(row, 1, 1, "Count", with(fill(WHITE), true, BRAND_BLACK, null, null, null, null, null, null));
            Spec num = with(fill(WHITE), null, null, null, HorizontalAlignment.CENTER, null, null, "0", null);
            String[] vals = {d.raised(), d.closed(), d.open(), d.critHigh()};
            for (int i = 0; i < vals.length; i++) put(row, i + 2, 1, count(vals[i]), num);
            put(row, 6, 3, comments, fill(WHITE));
            row += 2;
        }

        void blockers() {
            List<DailyReportBody.BlockerRow> rows = b.blockersOrEmpty();
            if (rows.isEmpty()) return;
            bar("Blockers");
            height(row, 30);
            Spec head = with(fill(SURFACE_MID), true, BRAND_MAROON, null, HorizontalAlignment.CENTER, null, null, null, null);
            put(row, 1, 2, "Blocker", head); put(row, 3, 1, "Owner", head); put(row, 4, 1, "Raised on", head);
            put(row, 5, 1, "Status", head); put(row, 6, 3, "Notes", head);
            row++;
            for (int i = 0; i < rows.size(); i++) {
                DailyReportBody.BlockerRow r = rows.get(i);
                Spec alt = fill(i % 2 == 1 ? SURFACE_LIGHT : WHITE);
                String blocker = text(r.blocker()), owner = text(r.owner()), notes = text(r.notes());
                height(row, Math.max(18, Math.max(linesFor(blocker, widthOf(1, 2)), Math.max(linesFor(owner, widthOf(3, 1)), linesFor(notes, widthOf(6, 3)))) * 13.5 + 5));
                put(row, 1, 2, blocker, alt);
                put(row, 3, 1, owner, alt);
                LocalDate raised = day(r.raisedOn());
                put(row, 4, 1, raised != null ? raised : text(r.raisedOn()), raised != null ? with(alt, null, null, null, HorizontalAlignment.LEFT, null, null, "dd-mmm-yyyy", null) : alt);
                put(row, 5, 1, text(r.status()), alt);
                put(row, 6, 3, notes, alt);
                row++;
            }
            row++;
        }

        void plan() {
            List<String> items = new ArrayList<>();
            for (String p : b.planOrEmpty()) if (p != null && !p.isBlank()) items.add(p.strip());
            if (items.isEmpty()) return;
            bar("Plan for tomorrow");
            for (int i = 0; i < items.size(); i++) {
                String txt = "• " + items.get(i);
                height(row, Math.max(18, linesFor(txt, widthOf(1, 8)) * 13.5 + 5));
                put(row, 1, 8, txt, with(fill(i % 2 == 1 ? SURFACE_LIGHT : WHITE), null, null, null, null, null, null, null, 1));
                row++;
            }
            row++;
        }

        /* ---- finishing ---- */

        /** A medium frame around the whole report, A1 to the last used row, across to the legend column. */
        void frame(int last) {
            for (int r = 0; r <= last; r++) {
                XSSFRow x = rowAt(r);
                for (int c = 0; c < LAST_COL; c++) {
                    boolean top = r == 0, bottom = r == last, left = c == 0, right = c == LAST_COL - 1;
                    if (!(top || bottom || left || right)) continue;
                    XSSFCell cell = x.getCell(c) != null ? x.getCell(c) : x.createCell(c);
                    XSSFCellStyle old = cell.getCellStyle();
                    String key = old.getIndex() + ":" + top + bottom + left + right;
                    cell.setCellStyle(framed.computeIfAbsent(key, k -> {
                        XSSFCellStyle st = wb.createCellStyle();
                        st.cloneStyleFrom(old);
                        XSSFColor line = rgb(BRAND_BLACK);
                        if (top) { st.setBorderTop(BorderStyle.MEDIUM); st.setTopBorderColor(line); }
                        if (bottom) { st.setBorderBottom(BorderStyle.MEDIUM); st.setBottomBorderColor(line); }
                        if (left) { st.setBorderLeft(BorderStyle.MEDIUM); st.setLeftBorderColor(line); }
                        if (right) { st.setBorderRight(BorderStyle.MEDIUM); st.setRightBorderColor(line); }
                        return st;
                    }));
                }
            }
        }

        void conditionalFormatting() {
            XSSFSheetConditionalFormatting cf = sheet.getSheetConditionalFormatting();
            if (statusRef != null) {
                XSSFConditionalFormattingRule[] rules = new XSSFConditionalFormattingRule[RAG.length];
                for (int i = 0; i < RAG.length; i++) rules[i] = rule(cf, ComparisonOperator.EQUAL, "\"" + RAG[i][0] + "\"", RAG[i][1], RAG[i][2]);
                cf.addConditionalFormatting(new CellRangeAddress[]{CellRangeAddress.valueOf(statusRef)}, rules);
            }
            for (String ref : redWhenPositive) {
                cf.addConditionalFormatting(new CellRangeAddress[]{CellRangeAddress.valueOf(ref)},
                        new XSSFConditionalFormattingRule[]{rule(cf, ComparisonOperator.GT, "0", RAG[2][1], RAG[2][2])});
            }
        }

        static XSSFConditionalFormattingRule rule(XSSFSheetConditionalFormatting cf, byte op, String formula, String fontHex, String fillHex) {
            XSSFConditionalFormattingRule r = cf.createConditionalFormattingRule(op, formula);
            XSSFFontFormatting f = r.createFontFormatting();
            f.setFontColor(rgb(fontHex));
            f.setFontStyle(false, true);
            XSSFPatternFormatting p = r.createPatternFormatting();
            p.setFillBackgroundColor(rgb(fillHex));
            p.setFillPattern(PatternFormatting.SOLID_FOREGROUND);
            return r;
        }

        void printSetup(int last) {
            PrintSetup ps = sheet.getPrintSetup();
            ps.setLandscape(true);
            ps.setPaperSize(PrintSetup.A4_PAPERSIZE);
            sheet.setFitToPage(true);
            ps.setFitWidth((short) 1);
            ps.setFitHeight((short) 0);
            sheet.setMargin(PageMargin.LEFT, 0.4);
            sheet.setMargin(PageMargin.RIGHT, 0.4);
            sheet.setMargin(PageMargin.TOP, 0.5);
            sheet.setMargin(PageMargin.BOTTOM, 0.6);
            wb.setPrintArea(0, 0, LAST_COL - 1, 0, last);
            sheet.setRepeatingRows(CellRangeAddress.valueOf("1:1"));
            sheet.getFooter().setLeft("&\"Times New Roman,Regular\"&9NForce One | Confidential");
            sheet.getFooter().setRight("&\"Times New Roman,Regular\"&9Page &P of &N");
        }

        /* ---- values ---- */

        static String text(String s) { return s == null ? "" : s; }
        static LocalDate day(String s) { return DailyReportValidator.parseDate(s); }
        static Object number(String s) { Integer n = DailyReportValidator.parseSprint(s); return n != null ? (Object) Long.valueOf(n) : text(s); }
    }
}
