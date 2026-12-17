package com.nforceone.sync.statusreport;

/**
 * Published by ProjectService, inside its transaction, when a project gets a Team Lead it did not have: at creation, when an
 * Edit replaces the Team Lead, or via the explicit assign-lead endpoint (SYNC-890 / SYNC-891). It only exists so the new Team
 * Lead is told after the commit (PocNotifier); a Team Lead who is unchanged never produces one.
 *
 * @param newLeadId the Team Lead the project now has (null when the Team Lead was cleared)
 * @param previousLeadId the Team Lead the project had before (null when it had none); told they were removed (SYNC-916)
 * @param actorId   who made the change (never notified), or null when unknown
 */
public record ProjectLeadChanged(Long projectId, String projectCode, String projectName, Long newLeadId, Long actorId, Long previousLeadId) {

    public ProjectLeadChanged(Long projectId, String projectCode, String projectName, Long newLeadId, Long actorId) {
        this(projectId, projectCode, projectName, newLeadId, actorId, null);
    }
}
