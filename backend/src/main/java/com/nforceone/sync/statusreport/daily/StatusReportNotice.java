package com.nforceone.sync.statusreport.daily;

/**
 * Something that happened to a report and somebody must be told, published INSIDE the transaction that did it and delivered by
 * {@link StatusReportNotifier} only after that transaction commits.
 *
 * @param actorId   who did it (never a recipient)
 * @param ownerId   the report's original owner
 * @param comment   the reviewer's comment on a send-back, else null
 * @param weekly    true for a Weekly report: the words say "weekly report" and the links open the weekly pages
 */
public record StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                                 String title, String comment, boolean weekly) {

    public enum Kind { SUBMITTED, APPROVED, SENT_BACK }

    /** A Daily report's notice (the original shape). */
    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, false);
    }
}
