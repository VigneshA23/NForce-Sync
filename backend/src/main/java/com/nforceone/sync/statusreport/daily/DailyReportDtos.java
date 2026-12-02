package com.nforceone.sync.statusreport.daily;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** What the Status Report endpoints answer. Plain data; the page renders every text field as plain text. */
public final class DailyReportDtos {

    private DailyReportDtos() {}

    /** One project's calendar strip and the days that still block the next report. */
    public record ProjectStrip(long projectId, String projectName, boolean canFile, LocalDate reportingFrom,
                               List<DailyReportCalendar.Day> days, List<DailyReportCalendar.MissingDay> missing, LocalDate nextRequired) {}

    /** GET /board: today (business day), a strip per project the caller is the filing POC of, and the caller's own counters. */
    public record Board(LocalDate today, boolean workingDay, List<ProjectStrip> projects, Map<String, Integer> counts) {}

    public record ReportRow(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                            LocalDate periodDate, String title, Instant updatedAt, boolean editable) {}

    /**
     * One report. {@code editable} is true only for the owner who is still the filing POC, on a live Draft / Sent-back report;
     * otherwise {@code readOnlyReason} says why: LOCKED (pending or approved), NOT_POC (the owner is no longer the project's
     * filing POC), NOT_OWNER, SUPERSEDED.
     */
    public record Report(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                         String title, int version, boolean superseded, boolean editable, String readOnlyReason, DailyReportBody body,
                         String reviewComment, Instant submittedAt, Instant decidedAt, String decidedByName, String businessZone, Instant updatedAt) {}

    /** A row of the reviewers' queue. {@code canDecide} is false for a Team Lead (read-only), for the owner and for anyone not allowed to decide. */
    public record ReviewRow(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                            String title, Instant updatedAt, boolean canDecide, String reportType, LocalDate periodStart) {

        /** A Daily row (the original shape): the type is DAILY and the period starts on its day. */
        public ReviewRow(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                         String title, Instant updatedAt, boolean canDecide) {
            this(id, projectId, projectName, ownerId, ownerName, state, periodDate, title, updatedAt, canDecide, "DAILY", periodDate);
        }
    }

    /** The reviewer's body for approve / send back: the version they read, and (send back only) the required comment. */
    public record DecisionRequest(Long expectedVersion, String comment) {}

    public record ExcuseRequest(Long projectId, String date, String reason) {}

    public record Excuse(LocalDate date, String reason, long excusedBy, String excusedByName, Instant createdAt) {}

    public record SaveResult(long id, int version, List<DailyReportIssue> issues) {}

    public record RulesCheck(boolean ok, List<DailyReportRules.RuleIssue> issues, LocalDate today) {}
}
