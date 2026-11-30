package com.nforceone.sync.statusreport.daily;

/**
 * Something that happened to a report and somebody must be told, published INSIDE the transaction that did it and delivered by
 * {@link StatusReportNotifier} only after that transaction commits.
 *
 * @param actorId   who did it (never a recipient)
 * @param ownerId   the report's original owner
 * @param comment   the reviewer's comment on a send-back, else null
 */
public record StatusReportNotice(Kind kind, long reportId, long projectId, long actorId, String actorName, long ownerId, String ownerName,
                                 String title, String comment) {

    public enum Kind { SUBMITTED, APPROVED, SENT_BACK }
}
