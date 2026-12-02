package com.nforceone.sync.statusreport.daily;

/**
 * Something that happened to a report and somebody must be told, published INSIDE the transaction that did it and delivered by
 * {@link StatusReportNotifier} only after that transaction commits.
 *
 * @param actorId   who did it (never a recipient)
 * @param ownerId   the report's original owner
 * @param comment   the reviewer's comment on a send-back, else null
 * @param approverId for SUBMITTED, who must decide it (fixed at submit time); null for the other kinds
 */
public record StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                                 String title, String comment, Long approverId) {

    /** ESCALATED: the Team Lead did not decide in time, so the PM may now decide too (told by the escalation job, actor = nobody). */
    public enum Kind { SUBMITTED, APPROVED, SENT_BACK, ESCALATED }

    public StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                              String title, String comment) {
        this(kind, reportId, projectId, actorId, actorName, ownerId, ownerName, title, comment, null);
    }
}
