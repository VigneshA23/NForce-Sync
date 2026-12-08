package com.nforceone.sync.statusreport.admin;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Row;
import com.nforceone.sync.statusreport.daily.DailyReportBody;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Builds the Excel and PDF files. Excel: one sheet per project, one row per report, the same columns as the table plus the report's
 * content. PDF: one report per page. A single report is just a one-item list, so it comes out as its own file in either format.
 * Everything written is plain text; a cell is always a string cell, never a formula.
 */
@Component
public class AdminStatusReportExporter {

    /** One report to write: its table row and its saved content (null body = no content to show). */
    public record Item(Row row, DailyReportBody body) {}

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd-MM-yyyy hh:mm a", Locale.ENGLISH);

    static String date(LocalDate d) {
        return d == null ? "" : d.format(DATE);
    }

    static String stamp(Instant t) {
        return t == null ? "" : STAMP.format(t.atZone(IST)) + " IST";
    }

    static String stateLabel(String s) {
        return switch (s) {
            case "PENDING" -> "Pending";
            case "PENDING_TL" -> "Pending with TL";
            case "PENDING_PM" -> "Pending with PM";
            case "ESCALATED" -> "Escalated to PM";
            case "APPROVED" -> "Approved";
            case "REJECTED" -> "Rejected";
            default -> s;
        };
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String decidedBy(Row r) {
        if (r.decidedByName() == null) return "";
        return r.decidedByRole() == null ? r.decidedByName() : r.decidedByName() + " (" + r.decidedByRole() + ")";
    }

    /* ----------------------------------------------------------------------------------------------- Excel */

    private static final String[] HEAD = {"Date", "Project", "POC", "State", "Decided by", "Decision time (IST)", "Rejection comment", "TL", "PM",
            "Sprint", "Prepared by", "Reviewed by", "Day status", "Summary", "Scope", "Development summary", "QA summary", "Defects raised",
            "Defects closed", "Defects open", "Critical/high open", "Defect comments", "Test results", "Blockers", "Next-day plan"};

    /** Weekly has no content fields yet, so its sheet is the table columns only, with the week's first and last day. */
    private static final String[] HEAD_WEEKLY = {"Week starting", "Week ending", "Project", "POC", "State", "Decided by", "Decision time (IST)",
            "Rejection comment", "TL", "PM"};

    /** {@code type} is the stored report type: "DAILY" or "WEEKLY". */
    public byte[] excel(String type, List<Item> items) throws IOException {
        boolean weekly = "WEEKLY".equals(type);
        String[] head = weekly ? HEAD_WEEKLY : HEAD;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            CellStyle bold = wb.createCellStyle();
            org.apache.poi.ss.usermodel.Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            CellStyle wrap = wb.createCellStyle();
            wrap.setWrapText(true);
            wrap.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.TOP);

            Set<String> used = new HashSet<>();
            Sheet sheet = null;
            String currentProject = null;
            long currentProjectId = -1;
            int rowNo = 0;
            for (Item it : items) {
                if (sheet == null || it.row().projectId() != currentProjectId) {
                    currentProjectId = it.row().projectId();
                    currentProject = it.row().projectName();
                    sheet = wb.createSheet(sheetName(currentProject, used));
                    org.apache.poi.ss.usermodel.Row h = sheet.createRow(0);
                    for (int c = 0; c < head.length; c++) {
                        Cell cell = h.createCell(c);
                        cell.setCellValue(head[c]);
                        cell.setCellStyle(bold);
                        boolean wide = weekly ? c == 7 : (c >= 13 && c <= 16 || c == 6 || c >= 21);
                        sheet.setColumnWidth(c, (wide ? 48 : 20) * 256);
                    }
                    rowNo = 1;
                }
                if (weekly) writeWeekly(sheet.createRow(rowNo++), it.row(), wrap); else write(sheet.createRow(rowNo++), it, wrap);
            }
            if (items.isEmpty()) {
                Sheet s = wb.createSheet("No data");
                s.createRow(0).createCell(0).setCellValue("No submitted reports match.");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void writeWeekly(org.apache.poi.ss.usermodel.Row row, Row r, CellStyle wrap) {
        String[] v = {date(r.periodStart()), date(r.periodDate()), r.projectName(), r.pocName(), stateLabel(r.state()), decidedBy(r),
                stamp(r.decidedAt()), "REJECTED".equals(r.state()) ? nz(r.rejectionComment()) : "", nz(r.tlName()), nz(r.pmName())};
        for (int c = 0; c < v.length; c++) {
            Cell cell = row.createCell(c);
            cell.setCellValue(v[c]);
            cell.setCellStyle(wrap);
        }
    }

    private static void write(org.apache.poi.ss.usermodel.Row row, Item it, CellStyle wrap) {
        Row r = it.row();
        DailyReportBody b = it.body();
        DailyReportBody.Defects d = b == null ? new DailyReportBody.Defects(null, null, null, null, null) : b.defectsOrEmpty();
        String[] v = {date(r.periodDate()), r.projectName(), r.pocName(), stateLabel(r.state()), decidedBy(r), stamp(r.decidedAt()),
                "REJECTED".equals(r.state()) ? nz(r.rejectionComment()) : "", nz(r.tlName()), nz(r.pmName()),
                b == null ? "" : nz(b.sprint()), b == null ? "" : nz(b.preparedBy()), b == null ? "" : nz(b.reviewedBy()),
                b == null ? "" : nz(b.status()), b == null ? "" : nz(b.summary()), b == null ? "" : nz(b.scope()),
                b == null ? "" : nz(b.devSummary()), b == null ? "" : nz(b.qaSummary()), nz(d.raised()), nz(d.closed()), nz(d.open()),
                nz(d.critHigh()), nz(d.comments()), b == null ? "" : tests(b), b == null ? "" : blockers(b), b == null ? "" : plan(b)};
        for (int c = 0; c < v.length; c++) {
            Cell cell = row.createCell(c);
            cell.setCellValue(v[c]);
            cell.setCellStyle(wrap);
        }
    }

    /** Excel sheet names: at most 31 characters, none of  : \ / ? * [ ], and unique inside the workbook. */
    static String sheetName(String project, Set<String> used) {
        String base = nz(project).replaceAll("[:\\\\/?*\\[\\]]", " ").trim();
        if (base.isEmpty()) base = "Project";
        if (base.length() > 28) base = base.substring(0, 28).trim();
        String name = base;
        int n = 2;
        while (!used.add(name.toLowerCase(Locale.ROOT))) name = base + " " + n++;
        return name;
    }

    private static String tests(DailyReportBody b) {
        StringBuilder sb = new StringBuilder();
        for (DailyReportBody.TestRow t : b.testsOrEmpty()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(nz(t.module())).append(": planned ").append(nz(t.planned())).append(", executed ").append(nz(t.executed()))
                    .append(", passed ").append(nz(t.passed())).append(", failed ").append(nz(t.failed())).append(", blocked ").append(nz(t.blocked()));
            if (t.remarks() != null && !t.remarks().isBlank()) sb.append(" (").append(t.remarks()).append(')');
        }
        return sb.toString();
    }

    private static String blockers(DailyReportBody b) {
        StringBuilder sb = new StringBuilder();
        for (DailyReportBody.BlockerRow k : b.blockersOrEmpty()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(nz(k.blocker()));
            if (k.owner() != null && !k.owner().isBlank()) sb.append(" | owner: ").append(k.owner());
            if (k.raisedOn() != null && !k.raisedOn().isBlank()) sb.append(" | raised: ").append(k.raisedOn());
            if (k.status() != null && !k.status().isBlank()) sb.append(" | ").append(k.status());
            if (k.notes() != null && !k.notes().isBlank()) sb.append(" | ").append(k.notes());
        }
        return sb.toString();
    }

    private static String plan(DailyReportBody b) {
        return String.join("\n", b.planOrEmpty());
    }

    /* ------------------------------------------------------------------------------------------------ PDF */

    private static final Font H1 = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 15);
    private static final Font H2 = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10.5f);
    private static final Font TXT = FontFactory.getFont(FontFactory.HELVETICA, 9.5f);
    private static final Font LBL = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9);

    public byte[] pdf(String type, List<Item> items) throws IOException {
        boolean weekly = "WEEKLY".equals(type);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 36, 36, 40, 36);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();
            if (items.isEmpty()) doc.add(new Paragraph("No submitted reports match.", TXT));
            boolean first = true;
            for (Item it : items) {
                if (!first) doc.newPage();
                first = false;
                page(doc, it, weekly);
            }
        } catch (DocumentException e) {
            throw new IOException("The PDF could not be written.", e);
        } finally {
            if (doc.isOpen()) doc.close();
        }
        return out.toByteArray();
    }

    private static void page(Document doc, Item it, boolean weekly) throws DocumentException {
        Row r = it.row();
        DailyReportBody b = it.body();
        doc.add(new Paragraph((weekly ? "Weekly" : "Daily") + " status report - " + r.projectName(), H1));
        String period = weekly ? date(r.periodStart()) + " to " + date(r.periodDate()) : date(r.periodDate());
        doc.add(new Paragraph(period + "  |  " + stateLabel(r.state()), TXT));
        doc.add(new Paragraph(" ", TXT));

        PdfPTable meta = new PdfPTable(new float[]{1.2f, 3f});
        meta.setWidthPercentage(100);
        kv(meta, "POC", r.pocName());
        kv(meta, "TL", nz(r.tlName()));
        kv(meta, "PM", nz(r.pmName()));
        kv(meta, "Decided by", decidedBy(r));
        kv(meta, "Decision time (IST)", stamp(r.decidedAt()));
        if ("REJECTED".equals(r.state())) kv(meta, "Rejection comment", nz(r.rejectionComment()));
        if (b != null) {
            kv(meta, "Sprint", nz(b.sprint()));
            kv(meta, "Prepared by", nz(b.preparedBy()));
            kv(meta, "Reviewed by", nz(b.reviewedBy()));
            kv(meta, "Day status", nz(b.status()));
        }
        doc.add(meta);
        if (b == null) return;
        section(doc, "Summary", b.summary());
        section(doc, "Scope", b.scope());
        section(doc, "Development", b.devSummary());
        section(doc, "QA", b.qaSummary());
        DailyReportBody.Defects d = b.defectsOrEmpty();
        section(doc, "Defects", "Raised " + nz(d.raised()) + ", closed " + nz(d.closed()) + ", open " + nz(d.open()) + ", critical/high open "
                + nz(d.critHigh()) + (d.comments() == null || d.comments().isBlank() ? "" : "\n" + d.comments()));
        section(doc, "Test results", tests(b));
        section(doc, "Blockers", blockers(b));
        section(doc, "Next-day plan", plan(b));
    }

    private static void kv(PdfPTable t, String k, String v) {
        PdfPCell a = new PdfPCell(new Phrase(k, LBL));
        PdfPCell c = new PdfPCell(new Phrase(nz(v), TXT));
        for (PdfPCell x : new PdfPCell[]{a, c}) { x.setBorderWidth(0.4f); x.setPadding(4); }
        t.addCell(a);
        t.addCell(c);
    }

    private static void section(Document doc, String title, String text) throws DocumentException {
        if (text == null || text.isBlank()) return;
        Paragraph h = new Paragraph(title, H2);
        h.setSpacingBefore(9);
        h.setAlignment(Element.ALIGN_LEFT);
        doc.add(h);
        doc.add(new Paragraph(text, TXT));
    }
}
