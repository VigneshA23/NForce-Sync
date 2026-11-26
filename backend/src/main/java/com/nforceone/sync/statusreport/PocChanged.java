package com.nforceone.sync.statusreport;

/**
 * Published by {@link PocWriter} INSIDE its transaction, only for a real change (never for a no-op, a 409, a lost race or a
 * failed audit write). PocNotifier acts on it after the commit. Everything the notifier needs is resolved here, before the
 * commit, so it never has to read the database to find out who or what the change was about.
 *
 * @param oldPocId    the POC before, or null if there was none
 * @param newPocId    the POC after, or null if it was cleared
 * @param actorId     who made the change; null for the system (an automatic clear that no person triggered)
 * @param actorName   the actor's name, or null when there is no actor
 * @param reason      why: MANUAL for the Project Manager's own change, otherwise the automatic-clear rule that fired
 * @param pmId        the project's Project Manager when the change was made, or null
 * @param oldPocName  the old POC's name, or null (an automatic clear's notice names who is no longer the POC)
 */
public record PocChanged(Long projectId, String projectCode, String projectName,
                         Long oldPocId, Long newPocId, Long actorId, String actorName,
                         PocChangeReason reason, Long pmId, String oldPocName) {}
