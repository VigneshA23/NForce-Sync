package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Option;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Wire shapes of the "Missing status reports" tab (Team Lead and PM): the projects whose POC has not filed the Daily report on some working days. */
public final class MissingStatusReportDtos {

    private MissingStatusReportDtos() {}

    /** Some working days in the range have no report. */
    public static final String AT_RISK = "AT_RISK";
    /** EVERY working day in the range has no report. */
    public static final String MISSING = "MISSING";

    /**
     * One project with gaps. {@code missedDays} / {@code workingDays} are the "5/6 (83%)" figure; {@code dates} are the exact missing days
     * (the Gaps button). {@code remindedAt} is when the POC was last reminded TODAY for this project (null = not yet).
     */
    public record Row(long projectId, String projectName, long pocId, String pocName, String designation, String employeeCode,
                      int missedDays, int workingDays, int missedPct, String status, List<LocalDate> dates, Instant remindedAt) {}

    public record Tiles(int projectsWithGaps, int missingDays, int atRisk, int missing) {}

    /** {@code pocs} / {@code missingDays}: the line above the table. {@code from} / {@code to} are the range actually used (to is never after today). */
    public record Response(String role, LocalDate from, LocalDate to, int pocs, int missingDays, Tiles tiles, List<Row> rows, List<Option> projects) {}

    /** The filters: both dates are required; {@code q} matches the POC's name or employee ID. */
    public record Filters(Long project, String q, LocalDate from, LocalDate to) {}

    /** {@code sent}: reminders sent; {@code alreadyReminded}: projects skipped because their POC was already reminded today. */
    public record RemindResult(int sent, int alreadyReminded) {}
}
