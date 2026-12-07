package com.nforceone.sync.statusreport.daily;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What must be true for the current filing POC to create (or submit) the report of one day: the checkpoint's policy.check for
 * "daily" (status-app commit 75521a8, policy.ts), minus the permission requests (replaced by Admin excuses) and the membership
 * window (replaced by the POC rule and the reporting start). Pure; {@code today} comes from BusinessClock.
 *
 * <p>Codes: {@code future}, {@code outside_window}, {@code weekend}, {@code holiday}, {@code duplicate}.
 * The service turns a non-empty list into a 409 carrying every reason.
 *
 * <p>There is deliberately NO "earlier days first" rule: the POC may file any owed working day, in any order, without first filing
 * the days before it. Days not yet filed still show as missed on the calendar (see {@link DailyReportCalendar}); they just do not block anything.
 */
public final class DailyReportRules {

    public record RuleIssue(String code, String message, List<LocalDate> missing, Long existingReportId) {
        static RuleIssue of(String code, String message) { return new RuleIssue(code, message, null, null); }
    }

    private DailyReportRules() {}

    /**
     * @param date      the report's day
     * @param from      first day owed (later of project start and cutover)
     * @param holder    the live report that already holds {@code date} (other than the one being saved), or null
     * @param pocId     the current filing POC
     */
    public static List<RuleIssue> check(LocalDate date, LocalDate today, LocalDate from, Set<LocalDate> holidays,
                                        DailyReportCalendar.Filed holder, long pocId) {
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
        if (holder != null && !DailyReportCalendar.isDailyOrphan(holder, pocId)) {
            issues.add(new RuleIssue("duplicate",
                    "A daily report for " + describe(date) + " already exists. Open that report instead of creating another.", null, holder.id()));
        }

        return issues;
    }

    /** "Thursday 26-11-2026": the weekday and the date as Sync writes dates everywhere (dd-MM-yyyy). */
    public static String describe(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + dmy(d);
    }

    /** "26-11-2026": a date as people read it in Sync. The wire and database formats stay yyyy-MM-dd. */
    public static String dmy(LocalDate d) {
        return d == null ? "" : String.format("%02d-%02d-%d", d.getDayOfMonth(), d.getMonthValue(), d.getYear());
    }

    /** "2026-11-26" -> "26-11-2026"; anything that is not an ISO date is returned as it came. */
    public static String dmy(String iso) {
        LocalDate d = DailyReportValidator.parseDate(iso);
        return d == null ? iso : dmy(d);
    }
}
