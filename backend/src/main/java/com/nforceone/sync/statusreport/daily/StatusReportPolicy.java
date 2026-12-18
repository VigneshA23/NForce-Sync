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
 * A DRAFT is private: only its OWNER and the project's current valid filing POC may read it (a new POC can pick up what a previous POC
 * left). The Team Lead, the PM, Admins and Super Admins never see a draft, even by its id; the service answers them as if it did not
 * exist. Everything else, once the report has been submitted: an ACTIVE person may read a report when they are its OWNER (an old POC keeps seeing what they filed), the project's current
 * valid filing POC, the project's PM (role PM and {@code project.pm_id}), an Admin or Super Admin, or the project's Team Lead.
 * Everybody else - another project's employee, another project's PM, another project's lead - is refused with a 403 that says
 * nothing about the report.
 *
 * <h3>Deciding (approve / send back)</h3>
 * The approver fixed at submit time (the project's Team Lead, or the PM when the POC is the Team Lead), and the project's PM once
 * the report has escalated. Admins and Super Admins only view. NEVER the report's owner, whatever their role. Deciding does not
 * depend on POC validity, so a report that is pending when the POC changes can still be approved or sent back.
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

    /** SYNC-922: the stored POC, who keeps the project in any status (an On Hold, Inactive or Completed project too) and so can still READ its reports. */
    public boolean isRetainedPoc(AppUser user, Project project) {
        return isActive(user)
                && project.getStatusReportPocId() != null
                && project.getStatusReportPocId().equals(user.getId())
                && validity.failure(project, user, validity.today()).isEmpty();
    }

    public void requireFilingPoc(AppUser user, Project project) {
        if (isFilingPoc(user, project)) return;
        if (isRetainedPoc(user, project) && project.getStatus() != Project.Status.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This project is " + statusWord(project.getStatus())
                    + ", so its status reports can only be viewed: no new report can be filed or submitted.");
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, NOT_POC);
    }

    private static String statusWord(Project.Status status) {
        return switch (status) {
            case ON_HOLD -> "On Hold";
            case INACTIVE -> "Inactive";
            case COMPLETED -> "Completed";
            default -> "not active";
        };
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
                || isRetainedPoc(actor, project)
                || isProjectPm(actor, project)
                || isAdminGroup(actor)
                || leads.leadsThisProject(actor.getId(), project.getId());
    }

    /**
     * Reading a report whose state is known. A DRAFT is readable only by its owner and the project's current filing POC; any other
     * state follows {@link #canRead(AppUser, Project, long)}.
     */
    public boolean canRead(AppUser actor, Project project, long ownerId, String state) {
        if (!"DRAFT".equals(state)) return canRead(actor, project, ownerId);
        return isActive(actor) && (actor.getId().equals(ownerId) || isFilingPoc(actor, project));
    }

    public void requireCanRead(AppUser actor, Project project, long ownerId) {
        if (!canRead(actor, project, ownerId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_SEE);
    }

    /**
     * SYNC-773: the approver fixed at submit time may always read the report routed to them, even after the project's Team Lead was
     * changed and they no longer lead it - otherwise they could neither open it nor decide it. A draft has no approver, so it stays private.
     */
    public boolean canRead(AppUser actor, Project project, long ownerId, String state, Long approverId) {
        if (canRead(actor, project, ownerId, state)) return true;
        return isActive(actor) && !"DRAFT".equals(state) && approverId != null && actor.getId().equals(approverId);
    }

    /**
     * SYNC-886: reading is the project's current people plus the stored approver of THIS report. A replaced Team Lead is no longer given the rest of the
     * project (SYNC-843 did): a report submitted or resubmitted after the change is routed to the new Team Lead, so it is not theirs to read.
     */
    public void requireCanRead(AppUser actor, Project project, long ownerId, Long approverId) {
        if (!canRead(actor, project, ownerId) && !(isActive(actor) && approverId != null && actor.getId().equals(approverId))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_SEE);
        }
    }

    /**
     * Who must decide a report that is being submitted, fixed at submit time: the project's Team Lead, or the project's PM when the
     * submitter is the Team Lead (nobody approves their own report) or the project has no usable Team Lead. A TL can never also be
     * the PM, so there is always somebody. Null only when the project has neither (the caller must refuse the submit).
     * The same rule serves a RESUBMISSION, whoever sent the report back: a report the PM rejected after escalation goes back to the
     * Team Lead first, with a fresh clock (the PM may decide it again only if it escalates again).
     */
    public AppUser approverFor(Project project, long ownerId) {
        AppUser lead = project.getLead();
        if (isActive(lead) && lead.getId() != ownerId) return lead;
        AppUser pm = project.getPm();
        if (isActive(pm) && pm.getId() != ownerId) return pm;
        return null;
    }

    /**
     * May this person approve or send back the report?
     * <ul>
     *   <li>Never the report's owner, never an inactive person, and never an Admin or Super Admin (they only view).</li>
     *   <li>The stored approver (the Team Lead, or the PM when the report was routed to them), always; and (SYNC-773) the project's
 *       CURRENT Team Lead too when the report was routed to a Team Lead who has since been replaced.</li>
     *   <li>The project's PM once the report has escalated (48 hours without a decision), alongside the Team Lead; the first
     *       decision wins and the other gets a 409 from the state / version guard.</li>
     *   <li>A report submitted before V123 has no stored approver: then the project's current Team Lead or PM may decide it, so
     *       old pending reports are not stranded.</li>
     * </ul>
     */
    public boolean canDecide(AppUser actor, Project project, long ownerId, Long approverId, boolean escalated) {
        if (!isActive(actor) || actor.getId().equals(ownerId)) return false;
        if (approverId == null) return leadsProject(actor, project) || isProjectPm(actor, project);
        if (actor.getId().equals(approverId)) return true;
        // SYNC-773: after the Team Lead was replaced, the CURRENT Team Lead may decide what was routed to the previous one as well (both
        // may act; the first decision wins, the other gets a 409). A report routed to the PM (its filer was the Team Lead) stays the PM's.
        boolean routedToPm = project.getPm() != null && project.getPm().getId().equals(approverId);
        if (leadsProject(actor, project) && !routedToPm) return true;
        return escalated && isProjectPm(actor, project);
    }

    private boolean leadsProject(AppUser actor, Project project) {
        return project.getLead() != null && project.getLead().getId().equals(actor.getId());
    }

    /**
     * The capacity a decision is recorded in: {@code tl} for the project's Team Lead, {@code pm} for its PM. SYNC-773: somebody who is
     * neither any more - the approver the report was routed to before the Team Lead was replaced - decides as the Team Lead they were.
     */
    public String capacity(AppUser actor, Project project) {
        return leadsProject(actor, project) || !isProjectPm(actor, project) ? "tl" : "pm";
    }

    public void requireCanDecide(AppUser actor, Project project, long ownerId, Long approverId, boolean escalated) {
        if (!canDecide(actor, project, ownerId, approverId, escalated)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_DECIDE);
    }

    /**
     * {@link #canDecide(AppUser, Project, long, Long, boolean)} for a report of a known type. A Weekly report follows the SAME rule as
     * a Daily one (the Team Lead first, the PM once it has escalated), so the type changes nothing; it is kept so callers say which
     * report they mean.
     */
    public boolean canDecide(AppUser actor, Project project, long ownerId, Long approverId, boolean escalated, String reportType) {
        return canDecide(actor, project, ownerId, approverId, escalated);
    }

    public void requireCanDecide(AppUser actor, Project project, long ownerId, Long approverId, boolean escalated, String reportType) {
        if (!canDecide(actor, project, ownerId, approverId, escalated, reportType)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, CANNOT_DECIDE);
    }
}
