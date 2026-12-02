package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.statusreport.PocValidity;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who may do what with a Status Report. The one place these rules live; the service asks, it does not decide.
 *
 * <h3>Filing (create, edit, save, submit, copy, delete)</h3>
 * Only the project's stored Status Report POC, and only while {@link PocValidity#isFilingValid} still says they may file TODAY
 * (business day): not deleted, ACTIVE, project ACTIVE, allocated to it today. Checked on every call - never from a cached
 * capability - so the window between an allocation ending at midnight and the daily sweep is closed. NO system role is exempt, for
 * Daily and Weekly alike: a PM, Admin or Super Admin who is not the POC gets 403. (POC is a PROJECT role: an Admin or Super Admin
 * who IS the assigned POC files for that project like any POC. Read literally, "Admin cannot file" would forbid that too; this is an
 * open point in the plan.) Anything else is 403 too.
 *
 * <h3>Reading one report</h3>
 * An ACTIVE person may read a report when they are its OWNER (an old POC keeps seeing what they filed), the project's current
 * valid filing POC, the project's PM ({@code project.pm_id}), an Admin or Super Admin (read-only), or the project's Team Lead.
 * Everybody else - another project's employee, another project's PM, another project's lead - is refused with a 403 that says
 * nothing about the report.
 *
 * <h3>Deciding (approve / send back)</h3>
 * ONLY the project's PM: an ACTIVE user whose id is {@code project.pm_id}, whatever their system role, and for that project only.
 * Admin and Super Admin are READ-ONLY on every report unless they are that project's PM; a Team Lead decides nothing (read-only
 * until a Team Lead review flow exists). NEVER the report's owner. Deciding does not depend on POC validity, so a report that is
 * pending when the POC changes can still be approved or sent back. {@link #canDecide(AppUser, Project)} is the ONE place that
 * says who may decide; the review service (Daily and Weekly share it) and the queue's {@code can} flag both ask it.
 *
 * <p>Reads lazy associations (project.pm): call inside a transaction.
 */
@Component
public class StatusReportPolicy {

    public static final String NOT_POC = "Only this project's Status Report POC can do that.";
    public static final String CANNOT_SEE = "You cannot see this report.";
    public static final String CANNOT_DECIDE = "You cannot decide this report.";

    private final PocValidity validity;
    private final LeadAccessService leads;

    public StatusReportPolicy(PocValidity validity, LeadAccessService leads) {
        this.validity = validity;
        this.leads = leads;
    }

    public static boolean isActive(AppUser u) {
        return u != null && u.getDeletedAt() == null && u.getStatus() == AppUser.Status.ACTIVE;
    }

    /** Stored POC is this user AND the filing-validity rule still holds today. */
    public boolean isFilingPoc(AppUser user, Project project) {
        return isActive(user)
                && project.getStatusReportPocId() != null
                && project.getStatusReportPocId().equals(user.getId())
                && validity.isFilingValid(project, user, validity.today());
    }

    public void requireFilingPoc(AppUser user, Project project) {
        if (!isFilingPoc(user, project)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, NOT_POC);
    }

    /** This user is the project's PM ({@code project.pm_id}), any system role: the PM is a per-project role, not the PM system role. */
    public boolean isProjectPm(AppUser user, Project project) {
        return isActive(user) && project.getPm() != null && project.getPm().getId().equals(user.getId());
    }

    public static boolean isAdminGroup(AppUser user) {
        return isActive(user) && (user.getRole() == AppUser.Role.ADMIN || user.getRole() == AppUser.Role.SUPERADMIN);
    }

    public boolean canRead(AppUser actor, Project project, long ownerId) {
        if (!isActive(actor)) return false;
        return actor.getId().equals(ownerId)
                || isFilingPoc(actor, project)
                || isProjectPm(actor, project)
                || isAdminGroup(actor)
                || leads.leadsThisProject(actor.getId(), project.getId());
    }

    public void requireCanRead(AppUser actor, Project project, long ownerId) {
        if (!canRead(actor, project, ownerId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_SEE);
    }

    /**
     * THE rule: may this user approve or send back reports of this project? Only its active PM. Change it here to let a Team Lead
     * (or anyone else) decide later; nothing else in the code names a role for this.
     */
    public boolean canDecide(AppUser actor, Project project) {
        return isProjectPm(actor, project);
    }

    /** {@link #canDecide(AppUser, Project)} for one report: nobody ever decides their own. */
    public boolean canDecide(AppUser actor, Project project, long ownerId) {
        return canDecide(actor, project) && !actor.getId().equals(ownerId);
    }

    public void requireCanDecide(AppUser actor, Project project, long ownerId) {
        if (!canDecide(actor, project, ownerId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_DECIDE);
    }
}
