package com.nforceone.sync.statusreport.daily;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Daily Report's field rules, ported from the checkpoint (commit 75521a8: reportSchema.ts "daily" + reportDoc.ts
 * validateReport / checkField / checkTable / checkSprintDates) so the native form behaves exactly like the one it replaces.
 * Pure: no Spring, no clock, no database. The server length limits on every text field live here.
 *
 * <p>Two views of the same list ({@link DailyReportIssue#format()}):
 * <ul>
 *   <li>{@link #formatIssues} - values that cannot be stored; they refuse even "Save draft";</li>
 *   <li>{@link #validate} - everything, including "required" and the sprint-date logic; any issue refuses "Submit".</li>
 * </ul>
 * The project is not judged here (the service resolves it), except that a missing one is "required".
 */
public final class DailyReportValidator {

    public static final String S_DETAILS = "Details";
    public static final String S_SUMMARY = "Summary";
    public static final String S_TESTS = "Test execution";
    public static final String S_DEFECTS = "Defects raised today";
    public static final String S_BLOCKERS = "Blockers";
    public static final String S_PLAN = "Plan for tomorrow";

    public static final int MAX_SHORT = 200;
    public static final int MAX_LONG = 4000;
    public static final int MAX_ITEM = 500;
    public static final int MAX_INT = 10_000_000;
    public static final int MAX_TEST_ROWS = 40;
    public static final int MAX_BLOCKER_ROWS = 20;
    public static final int MAX_PLAN_ITEMS = 12;
    public static final int MAX_SPRINT_DAYS = 60;

    public static final Set<String> STATUSES = Set.of("Green", "Amber", "Red");
    public static final Set<String> BLOCKER_STATUSES = Set.of("Open", "In progress", "Resolved");

    private static final Pattern ISO_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern SPRINT = Pattern.compile("^\\s*(?:sprint\\s*)?(\\d{1,3})\\s*$", Pattern.CASE_INSENSITIVE);

    private DailyReportValidator() {}

    /* -------------------------------------------------------------- helpers shared with the rest of the module */

    public static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** "2026-11-26" -> the date; anything else (including 2026-02-30) -> null. */
    public static LocalDate parseDate(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (!ISO_DATE.matcher(t).matches()) return null;
        try {
            return LocalDate.parse(t);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "3" or "Sprint 3" -> 3; anything else (0, 1000, words) -> null. */
    public static Integer parseSprint(String s) {
        if (s == null) return null;
        Matcher m = SPRINT.matcher(s);
        if (!m.matches()) return null;
        int n = Integer.parseInt(m.group(1));
        return n > 0 ? n : null;
    }

    /** A whole number as typed ("5", "5.0", " 7 "); null when it is not one. Range is judged by the caller. */
    public static Long parseWhole(String s) {
        if (isBlank(s)) return null;
        try {
            BigDecimal d = new BigDecimal(s.trim());
            if (d.stripTrailingZeros().scale() > 0) return null;
            if (d.abs().compareTo(BigDecimal.valueOf(1_000_000_000_000L)) > 0) return null;
            return d.longValueExact();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /* ------------------------------------------------------------------------------------------------ the rules */

    public static List<DailyReportIssue> formatIssues(DailyReportBody b) {
        return validate(b).stream().filter(DailyReportIssue::format).toList();
    }

    public static List<DailyReportIssue> validate(DailyReportBody b) {
        List<DailyReportIssue> out = new ArrayList<>();

        // ---- Details
        if (b.projectId() == null) add(out, "details.project", S_DETAILS, "Project", "Project is required", false);
        requiredText(out, "details.sprint", S_DETAILS, "Sprint number", b.sprint(), 40, "Sprint number");
        if (!isBlank(b.sprint()) && parseSprint(b.sprint()) == null) {
            add(out, "details.sprint", S_DETAILS, "Sprint number", "Sprint number must be a whole number such as 3", true);
        }
        requiredDate(out, "details.sprintStart", S_DETAILS, "Sprint start", b.sprintStart());
        requiredDate(out, "details.sprintEnd", S_DETAILS, "Sprint end", b.sprintEnd());
        requiredDate(out, "details.date", S_DETAILS, "Date", b.date());
        requiredText(out, "details.preparedBy", S_DETAILS, "Prepared by", b.preparedBy(), MAX_SHORT, "Prepared by");
        requiredText(out, "details.reviewedBy", S_DETAILS, "Reviewed by", b.reviewedBy(), MAX_SHORT, "Reviewed by");
        if (isBlank(b.status())) {
            add(out, "details.status", S_DETAILS, "Today's status", "Today's status is required", false);
        } else if (!STATUSES.contains(b.status().trim())) {
            add(out, "details.status", S_DETAILS, "Today's status", "Today's status must be one of: Green, Amber, Red", true);
        }

        // ---- Summary block
        requiredText(out, "summaryBlock.summary", S_SUMMARY, "Summary", b.summary(), MAX_LONG, "Summary");
        requiredText(out, "summaryBlock.scope", S_SUMMARY, "Scope", b.scope(), MAX_LONG, "Scope");
        requiredText(out, "summaryBlock.devSummary", S_SUMMARY, "Dev Summary", b.devSummary(), MAX_LONG, "Dev Summary");
        requiredText(out, "summaryBlock.qaSummary", S_SUMMARY, "QA Summary", b.qaSummary(), MAX_LONG, "QA Summary");

        // ---- Test execution (free rows, at least one)
        List<DailyReportBody.TestRow> tests = b.testsOrEmpty();
        if (tests.isEmpty()) add(out, "tests", S_TESTS, S_TESTS, "Test execution: add at least 1 row", false);
        if (tests.size() > MAX_TEST_ROWS) add(out, "tests", S_TESTS, S_TESTS, "Test execution: at most " + MAX_TEST_ROWS + " rows", true);
        for (int i = 0; i < tests.size(); i++) checkTestRow(out, i, tests.get(i) == null ? new DailyReportBody.TestRow(null, null, null, null, null, null, null) : tests.get(i));

        // ---- Defects raised today (one fixed row labelled "Count"; required)
        DailyReportBody.Defects d = b.defectsOrEmpty();
        String dl = "Count";
        wholeCell(out, "defects[0].raised", S_DEFECTS, "Raised today", d.raised(), dl, true);
        wholeCell(out, "defects[0].closed", S_DEFECTS, "Closed today", d.closed(), dl, true);
        wholeCell(out, "defects[0].open", S_DEFECTS, "Open now", d.open(), dl, true);
        wholeCell(out, "defects[0].critHigh", S_DEFECTS, "Critical / High open", d.critHigh(), dl, true);
        textCell(out, "defects[0].comments", S_DEFECTS, "Comments", d.comments(), dl, MAX_SHORT, true);
        Long open = isBlank(d.open()) ? null : parseWhole(d.open());
        Long ch = isBlank(d.critHigh()) ? null : parseWhole(d.critHigh());
        if (open != null && ch != null && ch > open) {
            add(out, "defects[0].critHigh", S_DEFECTS, S_DEFECTS, "Critical / High open (" + ch + ") cannot exceed Open now (" + open + ")", true);
        }

        // ---- Blockers (optional section; a row that exists must be complete)
        List<DailyReportBody.BlockerRow> blockers = b.blockersOrEmpty();
        if (blockers.size() > MAX_BLOCKER_ROWS) add(out, "blockers", S_BLOCKERS, S_BLOCKERS, "Blockers: at most " + MAX_BLOCKER_ROWS + " rows", true);
        for (int i = 0; i < blockers.size(); i++) {
            DailyReportBody.BlockerRow r = blockers.get(i) == null ? new DailyReportBody.BlockerRow(null, null, null, null, null) : blockers.get(i);
            String rl = "Row " + (i + 1);
            String p = "blockers[" + i + "].";
            textCell(out, p + "blocker", S_BLOCKERS, "Blocker", r.blocker(), rl, MAX_SHORT, true);
            textCell(out, p + "owner", S_BLOCKERS, "Owner", r.owner(), rl, MAX_SHORT, true);
            if (isBlank(r.raisedOn())) requiredCell(out, p + "raisedOn", S_BLOCKERS, "Raised on", rl);
            else if (parseDate(r.raisedOn()) == null) add(out, p + "raisedOn", S_BLOCKERS, label(S_BLOCKERS, rl, "Raised on"), "Raised on must be a valid date (" + rl + ")", true);
            if (isBlank(r.status())) requiredCell(out, p + "status", S_BLOCKERS, "Status", rl);
            else if (!BLOCKER_STATUSES.contains(r.status().trim())) add(out, p + "status", S_BLOCKERS, label(S_BLOCKERS, rl, "Status"), "Status has an invalid choice (" + rl + ")", true);
            textCell(out, p + "notes", S_BLOCKERS, "Notes", r.notes(), rl, MAX_SHORT, true);
        }

        // ---- Plan for tomorrow (a required list)
        List<String> plan = b.planOrEmpty().stream().filter(x -> !isBlank(x)).map(String::trim).toList();
        if (plan.isEmpty()) add(out, "plan", S_PLAN, S_PLAN, "Plan for tomorrow: add at least one item", false);
        if (plan.size() > MAX_PLAN_ITEMS) add(out, "plan", S_PLAN, S_PLAN, "Plan for tomorrow: at most " + MAX_PLAN_ITEMS + " items", true);
        for (int i = 0; i < plan.size(); i++) {
            if (plan.get(i).length() > MAX_ITEM) add(out, "plan[" + i + "]", S_PLAN, S_PLAN, "Plan for tomorrow item " + (i + 1) + " is too long (max " + MAX_ITEM + " characters)", true);
            if (plan.get(i).indexOf('\u0000') >= 0) add(out, "plan[" + i + "]", S_PLAN, S_PLAN, "Plan for tomorrow item " + (i + 1) + " contains an invalid character", true);
        }

        sprintDates(out, b);
        return out;
    }

    /* ------------------------------------------------------------------------------------------ rule pieces */

    private static void checkTestRow(List<DailyReportIssue> out, int i, DailyReportBody.TestRow r) {
        String rl = "Row " + (i + 1);
        String p = "tests[" + i + "].";
        textCell(out, p + "module", S_TESTS, "Module", r.module(), rl, MAX_SHORT, true);
        wholeCell(out, p + "planned", S_TESTS, "Planned", r.planned(), rl, true);
        wholeCell(out, p + "executed", S_TESTS, "Executed", r.executed(), rl, true);
        wholeCell(out, p + "passed", S_TESTS, "Passed", r.passed(), rl, true);
        wholeCell(out, p + "failed", S_TESTS, "Failed", r.failed(), rl, true);
        wholeCell(out, p + "blocked", S_TESTS, "Blocked", r.blocked(), rl, true);
        textCell(out, p + "remarks", S_TESTS, "Remarks", r.remarks(), rl, MAX_SHORT, true);

        Long planned = valid(r.planned()), executed = valid(r.executed());
        Long passed = valid(r.passed()), failed = valid(r.failed()), blocked = valid(r.blocked());
        if (planned != null && executed != null && executed > planned) {
            add(out, p + "executed", S_TESTS, S_TESTS, "Executed (" + executed + ") cannot exceed Planned (" + planned + ") in " + rl, true);
        }
        if (executed != null && passed != null && failed != null && blocked != null && passed + failed + blocked > executed) {
            add(out, p + "passed", S_TESTS, S_TESTS, "Passed + Failed + Blocked (" + (passed + failed + blocked) + ") cannot exceed Executed (" + executed + ") in " + rl, true);
        } else if (executed != null && passed != null && failed != null && blocked != null && passed + failed + blocked < executed) {
            // SYNC-928: every executed test has an outcome. Not a stored-value (format) rule: a draft may be saved mid-typing, a submit may not.
            add(out, p + "passed", S_TESTS, S_TESTS, "Passed + Failed + Blocked (" + (passed + failed + blocked) + ") must equal Executed (" + executed + ") in " + rl, false);
        }
    }

    /** The cell's number when it is a valid whole number in range; null when blank or invalid (those are reported separately). */
    private static Long valid(String s) {
        Long n = parseWhole(s);
        return n != null && n >= 0 && n <= MAX_INT ? n : null;
    }

    private static void sprintDates(List<DailyReportIssue> out, DailyReportBody b) {
        LocalDate start = parseDate(b.sprintStart()), end = parseDate(b.sprintEnd()), date = parseDate(b.date());
        if (start != null && end != null) {
            if (end.isBefore(start)) {
                add(out, "details.sprintEnd", S_DETAILS, "Sprint end", "Sprint end cannot be before the sprint start", false);
            } else if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_SPRINT_DAYS) {
                add(out, "details.sprintEnd", S_DETAILS, "Sprint end", "A sprint cannot be longer than " + MAX_SPRINT_DAYS + " days", false);
            }
        }
        if (start != null && date != null && date.isBefore(start)) {
            add(out, "details.date", S_DETAILS, "Date", "This report is dated before the sprint starts. Check the sprint number and dates", false);
        } else if (end != null && date != null && date.isAfter(end) && (start == null || !end.isBefore(start))) {
            // SYNC-766: the report's day must fall inside the sprint (both ends included). Skipped when the range itself is already refused.
            add(out, "details.date", S_DETAILS, "Date", "This report is dated after the sprint ends. Check the sprint number and dates", false);
        }
    }

    private static void requiredText(List<DailyReportIssue> out, String path, String section, String label, String v, int max, String name) {
        if (isBlank(v)) {
            add(out, path, section, label, name + " is required", false);
            return;
        }
        String s = v.trim();
        if (s.length() > max) add(out, path, section, label, name + " is too long (max " + max + " characters)", true);
        if (s.indexOf('\u0000') >= 0) add(out, path, section, label, name + " contains an invalid character", true);
    }

    private static void requiredDate(List<DailyReportIssue> out, String path, String section, String label, String v) {
        if (isBlank(v)) add(out, path, section, label, label + " is required", false);
        else if (parseDate(v) == null) add(out, path, section, label, label + " must be a valid date", true);
    }

    private static String label(String section, String rowLabel, String col) {
        return section + " / " + rowLabel + " / " + col;
    }

    private static void requiredCell(List<DailyReportIssue> out, String path, String section, String col, String rowLabel) {
        add(out, path, section, label(section, rowLabel, col), col + " is required (" + section + ", " + rowLabel + ")", false);
    }

    private static void wholeCell(List<DailyReportIssue> out, String path, String section, String col, String v, String rowLabel, boolean required) {
        if (isBlank(v)) {
            if (required) requiredCell(out, path, section, col, rowLabel);
            return;
        }
        Long n = parseWhole(v);
        if (n == null || n < 0 || n > MAX_INT) {
            add(out, path, section, label(section, rowLabel, col), col + " must be a whole number of 0 or more (" + rowLabel + ")", true);
        }
    }

    private static void textCell(List<DailyReportIssue> out, String path, String section, String col, String v, String rowLabel, int max, boolean required) {
        if (isBlank(v)) {
            if (required) requiredCell(out, path, section, col, rowLabel);
            return;
        }
        if (v.trim().length() > max) add(out, path, section, label(section, rowLabel, col), col + " is too long (" + rowLabel + ")", true);
        if (v.indexOf('\u0000') >= 0) add(out, path, section, label(section, rowLabel, col), col + " contains an invalid character (" + rowLabel + ")", true);
    }

    private static void add(List<DailyReportIssue> out, String path, String section, String label, String message, boolean format) {
        out.add(new DailyReportIssue(path, section, label, message, format));
    }
}
