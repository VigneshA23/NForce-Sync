package com.nforceone.sync.statusreport;

/**
 * Published by ProjectService.update, inside its transaction, when a project's Project Manager (pm_id) changes. The project's
 * Status Report POC does NOT change with it — a new PM inherits whoever is POC — so this only exists to tell the new PM, after
 * the commit (PocNotifier), who the POC is.
 *
 * @param newPmId   the Project Manager the project now has
 * @param previousPmId the Project Manager the project had before (null when none, e.g. at creation); told they were removed (SYNC-917)
 * @param actorId   who made the edit (never notified), or null when unknown
 * @param pocName   the project's POC after this edit, or null if there is none (also null when the same edit closed the
 *                  project and so cleared it)
 */
public record ProjectPmChanged(Long projectId, String projectCode, String projectName,
                               Long newPmId, Long actorId, String pocName, Long previousPmId) {

    public ProjectPmChanged(Long projectId, String projectCode, String projectName, Long newPmId, Long actorId, String pocName) {
        this(projectId, projectCode, projectName, newPmId, actorId, pocName, null);
    }
}
