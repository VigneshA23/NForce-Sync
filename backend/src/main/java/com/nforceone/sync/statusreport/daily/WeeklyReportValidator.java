package com.nforceone.sync.statusreport.daily;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * The Weekly Report's field rules. Decided: "copy the daily validation rules and add nothing stricter", so
 * <ul>
 *   <li>every FORMAT rule is the Daily Report's, unchanged ({@link DailyReportValidator#formatIssues}: lengths, whole numbers,
 *       dates, the test-row and defect arithmetic, the allowed statuses). They refuse even "Save draft";</li>
 *   <li>the ONLY required fields are the project, the week (its Monday) and the <b>summary</b>. Scope, Dev / QA summary, test rows,
 *       defects, plan, sprint and the people fields are optional; when typed, the daily rules apply to them;</li>
 *   <li>the one rule that is not in the Daily Report: the week must start on a Monday (a Weekly row is stored Monday to Friday).</li>
 * </ul>
 * The week is carried in {@code body.date()} (path {@code details.date}), so the shared form and issue list work unchanged.
 * Pure: no Spring, no clock, no database.
 */
public final class WeeklyReportValidator {

    private WeeklyReportValidator() {}

    /** Section titles and labels the Daily Report words for a day; a week says it differently. The client twin (weeklyValidator.ts) has the same table. */
    private static final String[][] REWORD = {
            {"Plan for tomorrow", "Plan for next week"}, {"Defects raised today", "Defects raised this week"},
            {"Raised today", "Raised this week"}, {"Closed today", "Closed this week"}, {"Today's status", "Status this week"}};

    private static String reword(String s) {
        String out = s;
        for (String[] r : REWORD) out = out.replace(r[0], r[1]);
        return out;
    }

    /** A Daily issue in a week's words: "Plan for tomorrow" becomes "Plan for next week", and the date is the week starting. */
    static DailyReportIssue reword(DailyReportIssue i) {
        if (i.path().equals("details.date") && i.label().equals("Date")) {
            String m = i.message().startsWith("Date") ? "Week starting" + i.message().substring(4) : i.message();
            return new DailyReportIssue(i.path(), i.section(), "Week starting", m, i.format());
        }
        return new DailyReportIssue(i.path(), reword(i.section()), reword(i.label()), reword(i.message()), i.format());
    }

    /** Values that cannot be stored (and a week that does not start on a Monday); they refuse even "Save draft". */
    public static List<DailyReportIssue> formatIssues(DailyReportBody b) {
        // the sprint number is the server's ("8, 9" for a week across two sprints), so the Daily "whole number" rule does not apply
        List<DailyReportIssue> out = new ArrayList<>(DailyReportValidator.formatIssues(b).stream()
                .filter(i -> !i.path().equals("details.sprint")).map(WeeklyReportValidator::reword).toList());
        LocalDate d = DailyReportValidator.parseDate(b.date());
        if (d != null && d.getDayOfWeek() != DayOfWeek.MONDAY) {
            out.add(new DailyReportIssue("details.date", DailyReportValidator.S_DETAILS, "Week starting",
                    "The week must start on a Monday (" + DailyReportRules.describe(d) + " is not one).", true));
        }
        return out;
    }

    /** Everything that refuses "Submit": the format issues plus the required fields. */
    public static List<DailyReportIssue> validate(DailyReportBody b) {
        List<DailyReportIssue> out = new ArrayList<>(formatIssues(b));
        if (b.projectId() == null) {
            out.add(new DailyReportIssue("details.project", DailyReportValidator.S_DETAILS, "Project", "Project is required", false));
        }
        if (DailyReportValidator.isBlank(b.date())) {
            out.add(new DailyReportIssue("details.date", DailyReportValidator.S_DETAILS, "Week starting", "Week starting is required", false));
        }
        if (DailyReportValidator.isBlank(b.summary())) {
            out.add(new DailyReportIssue("summaryBlock.summary", DailyReportValidator.S_SUMMARY, "Summary", "Summary is required", false));
        }
        // the Daily Report's sprint-date logic, applied only when both dates are typed (sprint is optional here)
        LocalDate start = DailyReportValidator.parseDate(b.sprintStart()), end = DailyReportValidator.parseDate(b.sprintEnd());
        if (start != null && end != null) {
            if (end.isBefore(start)) {
                out.add(new DailyReportIssue("details.sprintEnd", DailyReportValidator.S_DETAILS, "Sprint end", "Sprint end cannot be before the sprint start", false));
            } else if (ChronoUnit.DAYS.between(start, end) + 1 > DailyReportValidator.MAX_SPRINT_DAYS) {
                out.add(new DailyReportIssue("details.sprintEnd", DailyReportValidator.S_DETAILS, "Sprint end",
                        "A sprint cannot be longer than " + DailyReportValidator.MAX_SPRINT_DAYS + " days", false));
            }
        }
        return out;
    }
}
