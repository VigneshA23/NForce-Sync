package com.nforceone.sync.statusreport.daily;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/**
 * The Weekly Report's two settings.
 *
 * <ul>
 *   <li>{@code app.status-reports.weekly.owed-from} (ISO date, default 2026-12-07): the first week anyone owes. Nothing before the
 *       Monday on or after this date is ever owed or shown as missed, so switching weekly reports on does not create a wall of
 *       false "missed" weeks. Set it to the Monday after the day Weekly goes live. An invalid value fails at startup.</li>
 *   <li>{@code app.status-reports.weekly.back-weeks} (default 4): how many weeks back the POC may still file a missed week; older
 *       weeks need an Admin or Super Admin (an audited override).</li>
 * </ul>
 * A project's own first owed week is also never earlier than the Monday on or after its {@link ReportingWindow} start, so only FULL
 * weeks are owed.
 */
@Component
public class WeeklySettings {

    private final LocalDate owedFrom;
    private final int backWeeks;

    public WeeklySettings(@Value("${app.status-reports.weekly.owed-from:2026-12-07}") String owedFrom,
                          @Value("${app.status-reports.weekly.back-weeks:4}") int backWeeks) {
        this.owedFrom = mondayOnOrAfter(LocalDate.parse(owedFrom.trim()));
        this.backWeeks = Math.max(0, backWeeks);
    }

    public static LocalDate mondayOnOrAfter(LocalDate d) {
        return d.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    }

    public static LocalDate mondayOf(LocalDate d) {
        return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** The first week (its Monday) this project owes a weekly report. */
    public LocalDate firstOwedMonday(LocalDate reportingFrom) {
        LocalDate projectFirst = mondayOnOrAfter(reportingFrom);
        return projectFirst.isAfter(owedFrom) ? projectFirst : owedFrom;
    }

    public int backWeeks() {
        return backWeeks;
    }
}
