package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportRules.RuleIssue;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What must be true to create (or submit) the report of one week. Pure; {@code today} comes from BusinessClock. The decided rules:
 * <ul>
 *   <li>{@code not_monday}: a week is identified by its Monday;</li>
 *   <li>{@code future}: no future weeks;</li>
 *   <li>{@code outside_window}: before the project's first owed week ({@link WeeklySettings});</li>
 *   <li>{@code not_owed}: every Monday-Friday day is a holiday or excused (see {@link WeeklyReportCalendar});</li>
 *   <li>{@code too_old}: more than {@code backWeeks} weeks back, which only an Admin / Super Admin may still file (audited override);</li>
 *   <li>{@code duplicate}: another live report already holds the week (an orphan Draft / Sent-back of a previous POC does not);</li>
 *   <li>{@code not_open} (SUBMIT only): the week is submitted from its last working day. A draft may be saved earlier in the week.</li>
 * </ul>
 * There is NO "earlier weeks first" rule: weeks are independent. "Late" is not a refusal; it is a label on the submission side only.
 */
public final class WeeklyReportRules {

    private WeeklyReportRules() {}

    /**
     * @param weekStart     the week's Monday
     * @param firstOwed     the project's first owed Monday
     * @param holidays      holidays inside the week
     * @param excused       excused days inside the week
     * @param holder        the live report that already holds the week (other than the one being saved), or null
     * @param pocId         the project's current filing POC (-1 when none)
     * @param adminOverride the caller is filing as Admin / Super Admin, not as the POC
     * @param holderOwnerIsAdmin the holder's owner is an Admin / Super Admin: an override draft. The current POC may still replace it
     *                      (the POC is the primary filer), but another Admin may not: that would silently discard the first Admin's work
     * @param forSubmit     also require that the filing window has opened
     */
    public static List<RuleIssue> check(LocalDate weekStart, LocalDate today, LocalDate firstOwed, Set<LocalDate> holidays, Set<LocalDate> excused,
                                        DailyReportCalendar.Filed holder, long pocId, boolean adminOverride, boolean holderOwnerIsAdmin,
                                        int backWeeks, boolean forSubmit) {
        List<RuleIssue> issues = new ArrayList<>();
        if (weekStart.getDayOfWeek() != DayOfWeek.MONDAY) {
            issues.add(RuleIssue.of("not_monday", DailyReportRules.describe(weekStart) + " is not a Monday. A weekly report starts on a Monday."));
            return issues;
        }
        if (weekStart.isAfter(WeeklySettings.mondayOf(today))) {
            issues.add(RuleIssue.of("future", "You cannot create a report for a future week (" + describe(weekStart) + ")."));
            return issues;
        }
        if (weekStart.isBefore(firstOwed)) {
            issues.add(RuleIssue.of("outside_window", "Weekly reports start with the week of " + DailyReportRules.describe(firstOwed)
                    + ", so " + describe(weekStart) + " is not owed."));
            return issues;
        }
        if (!WeeklyReportCalendar.isOwed(weekStart, holidays, excused)) {
            issues.add(RuleIssue.of("not_owed", "No report is owed for " + describe(weekStart)
                    + ": every working day in it is a holiday or excused."));
            return issues;
        }
        long back = WeeklyReportCalendar.weeksBack(weekStart, today);
        if (back > backWeeks && !adminOverride) {
            issues.add(RuleIssue.of("too_old", describe(weekStart) + " is more than " + backWeeks
                    + " weeks back. Only an Admin or Super Admin can still file it."));
            return issues;
        }
        boolean supersedable = holder != null && WeeklyReportCalendar.isOrphan(holder, pocId) && !(adminOverride && holderOwnerIsAdmin);
        if (holder != null && !supersedable) {
            issues.add(new RuleIssue("duplicate", "A weekly report for " + describe(weekStart)
                    + " already exists. Open that report instead of creating another.", null, holder.id()));
        }
        if (forSubmit) {
            LocalDate opens = WeeklyReportCalendar.lastWorkingDay(weekStart, holidays);
            if (opens != null && today.isBefore(opens)) {
                issues.add(RuleIssue.of("not_open", "This week can be submitted from " + DailyReportRules.describe(opens)
                        + ". You can keep it as a draft until then."));
            }
        }
        return issues;
    }

    /** "the week of Monday 11/23/2026" */
    public static String describe(LocalDate monday) {
        return "the week of " + DailyReportRules.describe(monday);
    }
}
