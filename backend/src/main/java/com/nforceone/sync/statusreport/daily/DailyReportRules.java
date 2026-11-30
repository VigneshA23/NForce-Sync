package com.nforceone.sync.statusreport.daily;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What must be true for the current filing POC to create (or submit) the report of one day: the checkpoint's policy.check for
 * "daily" (status-app commit 75521a8, policy.ts), minus the permission requests (replaced by Admin excuses) and the membership
 * window (replaced by the POC rule and the reporting start). Pure; {@code today} comes from BusinessClock.
 *
 * <p>Codes: {@code future}, {@code outside_window}, {@code weekend}, {@code holiday}, {@code duplicate}, {@code missed_days}.
 * The service turns a non-empty list into a 409 carrying every reason.
 */
public final class DailyReportRules {

    public record RuleIssue(String code, String message, List<LocalDate> missing, Long existingReportId) {
        static RuleIssue of(String code, String message) { return new RuleIssue(code, message, null, null); }
    }

    private DailyReportRules() {}

    /**
     * @param date      the report's day
     * @param from      first day owed (later of project start and cutover)
     * @param before    live reports of the project for [from, date-1], any owner
     * @param holder    the live report that already holds {@code date} (other than the one being saved), or null
     * @param pocId     the current filing POC
     * @param quick     only what is needed to SAVE (future, window, weekend/holiday, duplicate), not "earlier days first"
     */
    public static List<RuleIssue> check(LocalDate date, LocalDate today, LocalDate from, Set<LocalDate> holidays, Set<LocalDate> excused,
                                        Map<LocalDate, DailyReportCalendar.Filed> before, DailyReportCalendar.Filed holder,
                                        long pocId, boolean quick) {
        List<RuleIssue> issues = new ArrayList<>();
        if (date.isAfter(today)) {
            issues.add(RuleIssue.of("future", "You cannot create a report for a future date (" + describe(date) + ")."));
            return issues;
        }
        if (date.isBefore(from)) {
            issues.add(RuleIssue.of("outside_window", describe(date) + " is before reporting started for this project (from " + describe(from) + ")."));
            return issues;
        }
        if (holidays.contains(date)) {
            issues.add(RuleIssue.of("holiday", describe(date) + " is a company holiday. Reports are filed on working days only."));
            return issues;
        }
        if (DailyReportCalendar.isWeekend(date)) {
            issues.add(RuleIssue.of("weekend", describe(date) + " is a weekend day. Reports are filed on working days only."));
            return issues;
        }

        // A Draft / Sent-back report left by a previous POC does not hold the day: the new report supersedes it.
        if (holder != null && !DailyReportCalendar.isOrphan(holder, pocId)) {
            issues.add(new RuleIssue("duplicate",
                    "A daily report for " + describe(date) + " already exists. Open that report instead of creating another.", null, holder.id()));
        }

        if (!quick) {
            List<LocalDate> missing = new ArrayList<>();
            for (LocalDate d = from; d.isBefore(date); d = d.plusDays(1)) {
                if (!DailyReportCalendar.isWorkingDay(d, holidays) || excused.contains(d)) continue;
                if (!DailyReportCalendar.counts(before.get(d))) missing.add(d);
            }
            if (!missing.isEmpty()) {
                StringBuilder sb = new StringBuilder("Submit the missing daily reports first, in date order: ");
                for (int i = 0; i < Math.min(6, missing.size()); i++) sb.append(i > 0 ? ", " : "").append(describe(missing.get(i)));
                if (missing.size() > 6) sb.append(" and ").append(missing.size() - 6).append(" more");
                issues.add(new RuleIssue("missed_days", sb.append('.').toString(), missing, null));
            }
        }
        return issues;
    }

    /** "Thursday 11/26/2026" */
    public static String describe(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " "
                + String.format("%02d/%02d/%d", d.getMonthValue(), d.getDayOfMonth(), d.getYear());
    }
}
