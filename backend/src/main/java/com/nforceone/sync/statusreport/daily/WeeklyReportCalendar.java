package com.nforceone.sync.statusreport.daily;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The weekly strip and the list of unfiled weeks. Pure: every date comes in as an argument ({@code today} from BusinessClock, never
 * the JVM's). A week is identified by its MONDAY and always runs Monday to Friday (the stored period is never changed by holidays or
 * excuses; they only decide what is OWED).
 *
 * <h3>What is owed (decided)</h3>
 * A week is owed when at least one of its Monday-Friday days is neither a company holiday nor excused. A week where EVERY day is a
 * holiday is {@code holiday}; a week where every remaining day was excused is {@code excused}. Neither needs a report. Weeks before
 * the project's first owed week (see {@link WeeklySettings}) are not owed and not listed.
 *
 * <h3>When it can be filed (decided)</h3>
 * From the week's last working day (normally Friday) until the end of the FOLLOWING Monday it is {@code due}; after that it is still
 * accepted but shows {@code late}, up to {@code backWeeks} weeks back; further back it is {@code missed}, which only an Admin or
 * Super Admin may still file. Before the last working day the week is {@code not_open}. Future weeks are never shown. Weeks are
 * independent: an unfiled week never blocks the next one.
 *
 * <h3>A week's status, first match wins</h3>
 * <ol>
 *   <li>a LIVE report holds it: {@code approved} / {@code submitted} / {@code draft} / {@code sent_back}, or {@code previous_poc} for a
 *       Draft or Sent-back one left by someone who is not the current POC (the current POC files the week again; that supersedes it);</li>
 *   <li>not owed: {@code holiday} or {@code excused};</li>
 *   <li>{@code not_open}, {@code due}, {@code late} or {@code missed} as above.</li>
 * </ol>
 */
public final class WeeklyReportCalendar {

    public static final int WINDOW_WEEKS = 8;
    public static final String PREVIOUS_POC_NOTE = "Filed by a previous POC, file again";

    public record Week(LocalDate weekStart, LocalDate weekEnd, String status, Long reportId, boolean orphaned, String note,
                       LocalDate opensOn, LocalDate dueBy) {}

    public record MissingWeek(LocalDate weekStart, String status, Long reportId, boolean orphaned) {}

    public record Strip(List<Week> weeks, List<MissingWeek> missing, LocalDate nextRequired) {}

    private WeeklyReportCalendar() {}

    public static LocalDate friday(LocalDate monday) {
        return monday.plusDays(4);
    }

    /** The end of the filing window: the Monday after the week. A report filed after it is "late". */
    public static LocalDate dueBy(LocalDate monday) {
        return monday.plusDays(7);
    }

    /** The week's last working day (Monday-Friday, not a holiday); null when every day is a holiday. */
    public static LocalDate lastWorkingDay(LocalDate monday, Set<LocalDate> holidays) {
        for (LocalDate d = friday(monday); !d.isBefore(monday); d = d.minusDays(1)) {
            if (!holidays.contains(d)) return d;
        }
        return null;
    }

    public static boolean allHolidays(LocalDate monday, Set<LocalDate> holidays) {
        return lastWorkingDay(monday, holidays) == null;
    }

    /** At least one Monday-Friday day that is neither a holiday nor excused. */
    public static boolean isOwed(LocalDate monday, Set<LocalDate> holidays, Set<LocalDate> excused) {
        for (LocalDate d = monday; !d.isAfter(friday(monday)); d = d.plusDays(1)) {
            if (!holidays.contains(d) && !excused.contains(d)) return true;
        }
        return false;
    }

    /** Whole weeks between a week and the current week (0 = this week). */
    public static long weeksBack(LocalDate monday, LocalDate today) {
        return ChronoUnit.WEEKS.between(monday, WeeklySettings.mondayOf(today));
    }

    /** A Draft or Sent-back live report owned by someone who is not the current POC. */
    public static boolean isOrphan(DailyReportCalendar.Filed f, long currentPocId) {
        return DailyReportCalendar.isOrphan(f, currentPocId);
    }

    /**
     * @param firstOwed first owed Monday ({@link WeeklySettings#firstOwedMonday})
     * @param filed     live WEEKLY reports of the project by Monday, covering at least the window
     * @param pocId     the project's current filing POC (-1 when none)
     */
    public static Strip build(LocalDate today, LocalDate firstOwed, Set<LocalDate> holidays, Set<LocalDate> excused,
                              Map<LocalDate, DailyReportCalendar.Filed> filed, long pocId, int backWeeks) {
        LocalDate thisWeek = WeeklySettings.mondayOf(today);
        if (firstOwed.isAfter(thisWeek)) return new Strip(List.of(), List.of(), null);

        LocalDate windowStart = thisWeek.minusWeeks(WINDOW_WEEKS - 1L);
        if (windowStart.isBefore(firstOwed)) windowStart = firstOwed;
        List<Week> weeks = new ArrayList<>();
        for (LocalDate m = windowStart; !m.isAfter(thisWeek); m = m.plusWeeks(1)) {
            weeks.add(week(m, today, holidays, excused, filed.get(m), pocId, backWeeks));
        }

        List<MissingWeek> missing = new ArrayList<>();
        for (LocalDate m = firstOwed; !m.isAfter(thisWeek); m = m.plusWeeks(1)) {
            DailyReportCalendar.Filed f = filed.get(m);
            if (DailyReportCalendar.counts(f)) continue;
            Week w = week(m, today, holidays, excused, f, pocId, backWeeks);
            if (w.status().equals("late") || w.status().equals("missed") || w.status().equals("previous_poc")
                    || ((w.status().equals("draft") || w.status().equals("sent_back")) && today.isAfter(dueBy(m)))) {
                missing.add(new MissingWeek(m, w.status(), f == null ? null : f.id(), w.orphaned()));
            }
        }
        return new Strip(weeks, missing, missing.isEmpty() ? null : missing.get(0).weekStart());
    }

    private static Week week(LocalDate monday, LocalDate today, Set<LocalDate> holidays, Set<LocalDate> excused,
                             DailyReportCalendar.Filed f, long pocId, int backWeeks) {
        LocalDate fri = friday(monday), opens = lastWorkingDay(monday, holidays), due = dueBy(monday);
        if (f != null) {
            if (isOrphan(f, pocId)) return new Week(monday, fri, "previous_poc", f.id(), true, PREVIOUS_POC_NOTE, opens, due);
            return new Week(monday, fri, stateName(f.state()), f.id(), false, null, opens, due);
        }
        if (allHolidays(monday, holidays)) return new Week(monday, fri, "holiday", null, false, null, opens, due);
        if (!isOwed(monday, holidays, excused)) return new Week(monday, fri, "excused", null, false, null, opens, due);
        if (today.isBefore(opens)) return new Week(monday, fri, "not_open", null, false, null, opens, due);
        if (!today.isAfter(due)) return new Week(monday, fri, "due", null, false, null, opens, due);
        return new Week(monday, fri, weeksBack(monday, today) <= backWeeks ? "late" : "missed", null, false, null, opens, due);
    }

    private static String stateName(String state) {
        return switch (state) {
            case "APPROVED" -> "approved";
            case "SUBMITTED" -> "submitted";
            case "SENT_BACK" -> "sent_back";
            default -> "draft";
        };
    }

    public static boolean isWeekday(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
    }
}
