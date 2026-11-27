package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who may manage a project's Status Report POC, and who may be chosen as one. The single place these rules live: the
 * settings read, the candidate search and the save all go through it, so the three cannot disagree.
 *
 * <p><b>Authorization is project-scoped and strict.</b> The actor must be
 * <ul>
 *   <li>ACTIVE and not deleted (this is about the ACTOR; it says nothing about the project's status),</li>
 *   <li>a user whose role is PM, and</li>
 *   <li>the Project Manager of THIS project ({@code project.pm_id} equals the actor's id).</li>
 * </ul>
 * Everyone else gets 403: the PM of another project, a Team Lead of this project, an Employee, an Admin, a Super Admin
 * (even one who happens to be this project's {@code pm_id}), a deactivated PM. An unknown project id is the same 403, so
 * the endpoint cannot be used to find out which ids exist. Deliberately NOT {@code PmScopeService}: its checks also admit
 * Super Admin and any user who is merely a PM by assignment, which this rule must not.
 *
 * <p>Methods read lazy associations, so they must be called inside a transaction (StatusReportPocService is).
 */
@Component
public class StatusReportPocPolicy {

    private final AppUserRepository userRepository;
    private final ProjectRepository projectRepository;
    private final PocValidity validity;
    private final BusinessClock clock;

    public StatusReportPocPolicy(AppUserRepository userRepository,
                                 ProjectRepository projectRepository,
                                 AllocationRepository allocationRepository,
                                 BusinessClock clock) {
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
        // PocValidity is stateless, so building it here (rather than injecting) keeps this constructor, and everything that
        // builds a policy, unchanged. The hooks and the job get the same rule through the PocValidity bean.
        this.validity = new PocValidity(allocationRepository, clock);
        this.clock = clock;
    }

    /** The signed-in user, from the email in the security context. */
    public AppUser requireActor(String email) {
        return userRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown user"));
    }

    /** The actor-only half of the rule: ACTIVE, not deleted, role PM. */
    private static boolean isActivePm(AppUser actor) {
        return actor.getStatus() == AppUser.Status.ACTIVE
                && actor.getDeletedAt() == null
                && actor.getRole() == AppUser.Role.PM;
    }

    /**
     * For the "my projects" list: the actor must be an ACTIVE, non-deleted user whose role is PM. Which projects they then see
     * is decided by the query (project.pm_id equals their id), so nobody can list anyone else's. Admin, Super Admin, Employee,
     * a Team Lead and a deactivated PM all get 403 — even one who happens to be some project's pm_id.
     */
    public void requireActivePm(AppUser actor) {
        if (!isActivePm(actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only a Project Manager can manage Status Report POCs");
        }
    }

    /** The project, if and only if the actor is its Project Manager under the rule above; otherwise 403. */
    public Project requireManagerOf(AppUser actor, Long projectId) {
        boolean actorMayManage = isActivePm(actor);
        Project project = actorMayManage ? projectRepository.findById(projectId).orElse(null) : null;
        // pm_id is NOT NULL in the schema (V55, renamed in V104), so a null PM cannot occur in the real database; it is still
        // checked so that a bad row would be a 403, never a NullPointerException surfacing as a 500.
        if (project == null || project.getPm() == null || !project.getPm().getId().equals(actor.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only the Project Manager of this project can manage its Status Report POC");
        }
        return project;
    }

    /** Manual changes are allowed while the project is ACTIVE or ON_HOLD; a closed project (COMPLETED/INACTIVE) is 422. */
    public void requireChangeable(Project project) {
        if (project.getStatus() == Project.Status.COMPLETED || project.getStatus() == Project.Status.INACTIVE) {
            throw PocRejection.unprocessable(PocRejection.PROJECT_CLOSED,
                    "This project is closed; its Status Report POC can no longer be changed");
        }
    }

    /**
     * The chosen user must exist, be ACTIVE and not deleted, and be allocated to THIS project today (BusinessClock's
     * today, through any allocation row). The UI only offers such users, but this is the authority: a hand-made request
     * for anyone else is 422.
     */
    public AppUser requireEligible(Project project, Long userId) {
        AppUser user = userRepository.findById(userId).orElseThrow(() ->
                PocRejection.unprocessable(PocRejection.UNKNOWN_USER, "That user does not exist"));
        // The same rule the auto-clear hooks and the daily job use (PocValidity): deleted and inactive are both "not active"
        // to the caller; the reason codes and their order are unchanged.
        PocValidity.Failure failure = validity.personFailure(project, user, clock.today()).orElse(null);
        if (failure == PocValidity.Failure.USER_DELETED || failure == PocValidity.Failure.USER_INACTIVE) {
            throw PocRejection.unprocessable(PocRejection.INACTIVE_USER, "That user is not active");
        }
        if (failure == PocValidity.Failure.NOT_ALLOCATED) {
            throw PocRejection.unprocessable(PocRejection.NOT_ALLOCATED,
                    "That user is not allocated to this project today");
        }
        return user;
    }
}
