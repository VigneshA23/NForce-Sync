package com.nforceone.sync.statusreport.daily;

/**
 * Something that happened to a report and somebody must be told, published INSIDE the transaction that did it and delivered by
 * {@link StatusReportNotifier} only after that transaction commits.
 *
 * @param actorId   who did it (never a recipient)
 * @param ownerId   the report's original owner
 * @param comment   the reviewer's comment on a send-back, else null
 * @param approverId for SUBMITTED, who must decide it (fixed at submit time); null for the other kinds
 * @param weekly    true for a Weekly report: the words say "weekly report" and the links open the weekly pages
 * @param submission for SUBMITTED: which submission this is (1 = the first, 2 = the first resubmission...); null when not known
 * @param hoursWaiting for ESCALATED: how many hours the report had waited for a decision; null when not known
 */
public record StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                                 String title, String comment, Long approverId, boolean weekly, Integer submission, Integer hoursWaiting) {

    /** The original shape: no submission number and no waiting time. */
    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment, Long approverId, boolean weekly) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, approverId, weekly, null, null);
    }

    /** The same notice, marked as the n-th submission of the report (n above 1 is a resubmission). */
    public StatusReportNotice withSubmission(int n) {
        return new StatusReportNotice(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, approverId, weekly, n, hoursWaiting);
    }

    /** The same notice, saying the report had waited this many hours. */
    public StatusReportNotice withHoursWaiting(int hours) {
        return new StatusReportNotice(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, approverId, weekly, submission, hours);
    }

    /** ESCALATED: the Team Lead did not decide in time, so the PM may now decide too (told by the escalation job, actor = nobody). */
    public enum Kind { SUBMITTED, APPROVED, SENT_BACK, ESCALATED,
        /** The POC took the report back before anyone decided it: its approver is told it is no longer waiting (actor = the POC). */
        WITHDRAWN }

    /** A Daily report's notice with no approver (the original shape). */
    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, null, false);
    }

    /** A Daily report's notice that names its approver. */
    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment, Long approverId) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, approverId, false);
    }

    /** A notice with no approver, for a Daily ({@code weekly} false) or Weekly ({@code weekly} true) report. */
    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment, boolean weekly) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, null, weekly);
    }
}
