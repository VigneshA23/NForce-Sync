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
                               List<DailyReportCalendar.Day> days, List<DailyReportCalendar.MissingDay> missing, LocalDate nextRequired,
                               List<LocalDate> holidays) {}

    /** GET /board: today (business day), a strip per project the caller is the filing POC of, and the caller's own counters. */
    public record Board(LocalDate today, boolean workingDay, List<ProjectStrip> projects, Map<String, Integer> counts) {}

    /**
     * A report in the list. {@code stage} is the word the person sees: DRAFT, PENDING_TL, PENDING_PM (the Team Lead filed it, so the PM
     * decides), ESCALATED_PM, APPROVED or REJECTED. {@code approverName} is who must decide a pending report, {@code decidedByName} who
     * approved or rejected it, and {@code reviewComment} the full comment of a rejection.
     */
    public record ReportRow(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                            LocalDate periodDate, String title, Instant updatedAt, boolean editable,
                            String stage, String approverName, String decidedByName, String reviewComment) {}

    /**
     * One report. {@code editable} is true only for the owner who is still the filing POC, on a live Draft / Sent-back report;
     * otherwise {@code readOnlyReason} says why: LOCKED (pending or approved), NOT_POC (the owner is no longer the project's
     * filing POC), NOT_OWNER, SUPERSEDED.
     */
    public record Report(long id, long projectId, String projectName, long ownerId, String ownerName, boolean ownedByMe, String state,
                         String title, int version, boolean superseded, boolean editable, String readOnlyReason, DailyReportBody body,
                         String reviewComment, Instant submittedAt, Instant decidedAt, String decidedByName, String businessZone, Instant updatedAt,
                         String stage, String approverName, boolean canWithdraw) {}

    /**
     * A row of the reviewers' queue. {@code canDecide} is true for the report's approver (the Team Lead, or the PM when the POC is the
     * Team Lead), and for the PM once the report has escalated; it is false for the owner, Admins and anyone else who only reads.
     * {@code submittedAt} is when it was sent for approval, {@code escalated} says it now waits on the PM too, and
     * {@code decidedByName} / {@code decidedAt} say who approved or rejected it and when. {@code approverName} is the Team Lead the report
     * was waiting on; it is filled only for a pending escalated report (null otherwise). {@code versionCount} is how many versions the
     * report has: 1 until it is rejected, then one more for each rejection (the earlier ones are kept, see {@link VersionItem}).
     */
    public record ReviewRow(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                            String title, Instant updatedAt, boolean canDecide, String reportType, LocalDate periodStart,
                            Instant submittedAt, boolean escalated, String decidedByName, Instant decidedAt, String approverName,
                            int versionCount) {

        /** The shape before the Team Lead's name and the version count were added: no approver name, one version. */
        public ReviewRow(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                         String title, Instant updatedAt, boolean canDecide, String reportType, LocalDate periodStart,
                         Instant submittedAt, boolean escalated, String decidedByName, Instant decidedAt) {
            this(id, projectId, projectName, ownerId, ownerName, state, periodDate, title, updatedAt, canDecide, reportType, periodStart,
                    submittedAt, escalated, decidedByName, decidedAt, null, 1);
        }

        /** A Daily row (the original shape): the type is DAILY and the period starts on its day. */
        public ReviewRow(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                         String title, Instant updatedAt, boolean canDecide) {
            this(id, projectId, projectName, ownerId, ownerName, state, periodDate, title, updatedAt, canDecide, "DAILY", periodDate,
                    null, false, null, null);
        }
    }

    /** One line of a report's history: {@code action} is SUBMIT, ESCALATE, APPROVE, SEND_BACK (rejected) or TAKEOVER; {@code detail} carries a rejection's full comment. */
    public record HistoryItem(String action, String actorName, String capacity, String detail, Instant at) {}

    /** An earlier version of a report, kept when it was rejected: {@code no} counts from 1, {@code label} is always "Superseded", {@code comment} is the rejection comment. */
    public record VersionItem(int no, String label, Instant submittedAt, Instant decidedAt, String decidedByName, String comment) {}

    /** One earlier version in full, read-only: its content as it was rejected, plus what {@link VersionItem} says. */
    public record VersionDetail(int no, String label, long projectId, String projectName, String title, Instant submittedAt, Instant decidedAt,
                                String decidedByName, String comment, DailyReportBody body) {}

    /** The reviewer's body for approve / send back: the version they read, and (send back only) the required comment. */
    public record DecisionRequest(Long expectedVersion, String comment) {}

    public record ExcuseRequest(Long projectId, String date, String reason) {}

    public record Excuse(LocalDate date, String reason, long excusedBy, String excusedByName, Instant createdAt) {}

    public record SaveResult(long id, int version, List<DailyReportIssue> issues) {}

    public record RulesCheck(boolean ok, List<DailyReportRules.RuleIssue> issues, LocalDate today) {}

    /** A report as an Excel file: the name to save it as and its bytes. */
    public record ExcelFile(String filename, byte[] bytes) {}

    /** One sprint of a project's sprint plan. */
    public record Sprint(int number, LocalDate startDate, LocalDate endDate) {}

    /**
     * GET /context: what the form fills in by itself for a project the caller files for. {@code preparedBy} is the caller,
     * {@code reviewedBy} the person who will review it (the Team Lead, or the PM when the caller is the Team Lead); both are
     * read-only on the form and set again by the server on every save. {@code sprints} is the project's sprint plan.
     */
    public record Context(long projectId, String projectName, String preparedBy, String reviewedBy, List<Sprint> sprints) {}
}
