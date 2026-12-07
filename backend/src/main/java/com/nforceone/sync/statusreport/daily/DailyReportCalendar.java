package com.nforceone.sync.statusreport.daily;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The "last four weeks" strip and the missing-days list, from the checkpoint's /api/dashboard logic (status-app commit 75521a8,
 * routes/me.ts). Pure: every date comes in as an argument. The caller passes {@code today} from BusinessClock - never the JVM's -
 * so the day rolls over at midnight business time (00:30 IST is already tomorrow, whatever zone the server runs in).
 *
 * <h3>A day's state, first match wins</h3>
 * <ol>
 *   <li>a LIVE report holds the day: Approved / Waiting for approval; a Draft or Sent-back one is {@code previous_poc} when its
 *       owner is not the current POC (see below), else Draft / Sent back;</li>
 *   <li>a company holiday - {@code holiday}; Saturday or Sunday - {@code weekend};</li>
 *   <li>an Admin excused it - {@code excused};</li>
 *   <li>today - {@code due}; any earlier day - {@code missed}.</li>
 * </ol>
 *
 * <h3>Orphaned days</h3>
 * A Draft or Sent-back report whose owner is NOT the current filing POC was left behind by a previous POC. The day shows as
 * {@code previous_poc} ("Filed by a previous POC, file again"), still counts as not filed (it blocks later days like any
 * unfiled day), and the current POC may create a report for it: that report supersedes the orphan, which stays readable with
 * its original owner. A Submitted or Approved report by a previous POC is not an orphan; it counts as filed.
 *
 * <p>On Hold: nobody files while a project is not ACTIVE, so those days show {@code missed}; an Admin or Super Admin clears
 * them with an excuse ({@code status_report_excuse}).
 */
public final class DailyReportCalendar {

    public static final int WINDOW_DAYS = 28;
    public static final String PREVIOUS_POC_NOTE = "Filed by a previous POC, file again";

    /** A live report as the calendar sees it. */
    public record Filed(long id, String state, long ownerId, boolean escalated) {
        public Filed(long id, String state, long ownerId) { this(id, state, ownerId, false); }
    }

    public record Day(LocalDate date, String weekday, String status, Long reportId, boolean orphaned, String note) {}

    public record MissingDay(LocalDate date, String status, Long reportId, boolean orphaned) {}

    public record Strip(List<Day> days, List<MissingDay> missing, LocalDate nextRequired) {}

    private DailyReportCalendar() {}

    public static boolean isWeekend(LocalDate d) {
        DayOfWeek w = d.getDayOfWeek();
        return w == DayOfWeek.SATURDAY || w == DayOfWeek.SUNDAY;
    }

    public static boolean isWorkingDay(LocalDate d, Set<LocalDate> holidays) {
        return !isWeekend(d) && !holidays.contains(d);
    }

    /**
     * THE definition of "a report is owed for this day": on or after the project's first owed day, a working day (not a weekend or a
     * company holiday) and not excused. Used by the missing-days list and the Admin "Missing today" count.
     * (Whether anyone may FILE it, the valid POC, is a separate question: {@code PocValidity}.)
     */
    public static boolean isOwed(LocalDate day, LocalDate from, Set<LocalDate> holidays, Set<LocalDate> excused) {
        return !day.isBefore(from) && isWorkingDay(day, holidays) && !excused.contains(day);
    }

    /** A Draft or Sent-back live report owned by someone who is not the current POC. (Weekly reports still use this; Daily no longer does.) */
    public static boolean isOrphan(Filed f, long currentPocId) {
        return f != null && ("DRAFT".equals(f.state()) || "SENT_BACK".equals(f.state())) && f.ownerId() != currentPocId;
    }

    /**
     * Daily reports have no orphans: a Draft or Sent-back report a previous POC left is the CURRENT POC's to finish (they open, edit and
     * submit it; see StatusReportService#takeOver), so on the calendar it is an ordinary draft, not a day to "file again".
     */
    static boolean isDailyOrphan(Filed f, long currentPocId) {
        return false;
    }

    /** Submitted or Approved: the day counts as filed. */
    public static boolean counts(Filed f) {
        return f != null && ("SUBMITTED".equals(f.state()) || "APPROVED".equals(f.state()));
    }

    /**
     * @param from  first day anyone has to report (the later of the project start and the cutover); nothing before it is owed
     * @param filed live reports of the project by date (any owner), covering at least the 28-day window and everything owed
     */
    public static Strip build(LocalDate today, LocalDate from, Set<LocalDate> holidays, Set<LocalDate> excused,
                              Map<LocalDate, Filed> filed, long currentPocId) {
        if (from.isAfter(today)) return new Strip(List.of(), List.of(), null);

        LocalDate windowStart = today.minusDays(WINDOW_DAYS - 1);
        if (windowStart.isBefore(from)) windowStart = from;
        List<Day> days = new ArrayList<>();
        for (LocalDate d = windowStart; !d.isAfter(today); d = d.plusDays(1)) {
            days.add(day(d, today, holidays, excused, filed.get(d), currentPocId));
        }

        List<MissingDay> missing = new ArrayList<>();
        for (LocalDate d = from; d.isBefore(today); d = d.plusDays(1)) {
            if (!isOwed(d, from, holidays, excused)) continue;
            Filed f = filed.get(d);
            if (counts(f)) continue;
            boolean orphan = isDailyOrphan(f, currentPocId);
            String status = f == null ? "missed" : orphan ? "previous_poc" : "DRAFT".equals(f.state()) ? "draft" : "sent_back";
            missing.add(new MissingDay(d, status, f == null ? null : f.id(), orphan));
        }
        return new Strip(days, missing, missing.isEmpty() ? null : missing.get(0).date());
    }

    private static Day day(LocalDate d, LocalDate today, Set<LocalDate> holidays, Set<LocalDate> excused, Filed f, long pocId) {
        String weekday = d.getDayOfWeek().name().substring(0, 1) + d.getDayOfWeek().name().substring(1, 3).toLowerCase(Locale.ROOT);
        if (f != null) {
            if (isDailyOrphan(f, pocId)) return new Day(d, weekday, "previous_poc", f.id(), true, PREVIOUS_POC_NOTE);
            return new Day(d, weekday, stateName(f), f.id(), false, null);
        }
        if (holidays.contains(d)) return new Day(d, weekday, "holiday", null, false, null);
        if (isWeekend(d)) return new Day(d, weekday, "weekend", null, false, null);
        if (excused.contains(d)) return new Day(d, weekday, "excused", null, false, null);
        return new Day(d, weekday, d.equals(today) ? "due" : "missed", null, false, null);
    }

    /** A submitted report that has waited past the limit for its Team Lead is "escalated": it is now with the PM too. */
    private static String stateName(Filed f) {
        return switch (f.state()) {
            case "APPROVED" -> "approved";
            case "SUBMITTED" -> f.escalated() ? "escalated" : "submitted";
            case "SENT_BACK" -> "sent_back";
            default -> "draft";
        };
    }
}
