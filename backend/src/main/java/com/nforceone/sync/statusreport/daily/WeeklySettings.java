package com.nforceone.sync.statusreport.daily;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/**
 * The Weekly Report's setting.
 *
 * <ul>
 *   <li>{@code app.status-reports.weekly.owed-from} (ISO date, default 2026-12-07): the first week anyone owes. Nothing before the
 *       Monday on or after this date is ever owed or shown as missed, so switching weekly reports on does not create a wall of
 *       false "missed" weeks. Set it to the Monday after the day Weekly goes live. An invalid value fails at startup.
 *       From that week onward the POC may file any owed week, however far back (the old {@code back-weeks} limit is gone; a leftover
 *       {@code app.status-reports.weekly.back-weeks} value is simply ignored). It does NOT stop a POC FILING an older week (one whose
 *       daily reports exist and are approved): filing is limited only by the project's own first full week.</li>
 * </ul>
 * A project's own first owed week is also never earlier than the Monday on or after its {@link ReportingWindow} start, so only FULL
 * weeks are owed.
 */
@Component
public class WeeklySettings {

    private final LocalDate owedFrom;

    public WeeklySettings(@Value("${app.status-reports.weekly.owed-from:2026-12-07}") String owedFrom) {
        this.owedFrom = mondayOnOrAfter(LocalDate.parse(owedFrom.trim()));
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
}
