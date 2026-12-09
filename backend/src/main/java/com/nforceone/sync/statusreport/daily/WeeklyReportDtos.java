package com.nforceone.sync.statusreport.daily;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** What the Weekly Report endpoints answer. A week is identified by its Monday ({@code weekStart}); {@code weekEnd} is its Friday. Plain data. */
public final class WeeklyReportDtos {

    private WeeklyReportDtos() {}

    /** One project's weekly strip and the unfiled weeks. {@code firstOwedWeek} is the first week anyone owes; {@code canFile} is true for the project's filing POC only. */
    public record ProjectStrip(long projectId, String projectName, boolean canFile, LocalDate firstOwedWeek,
                               List<WeeklyReportCalendar.Week> weeks, List<WeeklyReportCalendar.MissingWeek> missing, LocalDate nextRequired) {}

    /** GET /weekly/board: today, this week's Monday, a strip per project, the caller's own counters. */
    public record Board(LocalDate today, LocalDate thisWeekStart, List<ProjectStrip> projects, Map<String, Integer> counts) {}

    public record Row(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                      LocalDate weekStart, LocalDate weekEnd, String title, Instant updatedAt, boolean editable) {}

    /**
     * One weekly report. {@code editable} / {@code readOnlyReason} as for the daily report. {@code late} (submission side only, never in
     * the admin list): the report was submitted after the end of the following Monday, or is still unsubmitted after it.
     */
    public record Report(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                         String title, int version, boolean superseded, boolean editable, String readOnlyReason, DailyReportBody body,
                         LocalDate weekStart, LocalDate weekEnd, boolean late, String reviewComment, Instant submittedAt, Instant decidedAt,
                         String decidedByName, String businessZone, Instant updatedAt, boolean canWithdraw) {}

    /** "Generate": the starting text of a weekly report merged from the week's approved dailies, and the days it was merged from. */
    public record Generated(DailyReportBody body, List<LocalDate> days) {}
}
