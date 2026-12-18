package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Story 3: clears a project's Status Report POC when its holder stops qualifying (see {@link PocValidity}).
 *
 * <p><b>It joins the caller's transaction</b> ({@code REQUIRED}, never {@code REQUIRES_NEW}): the allocation edit, the user
 * deactivation or the project close that made the POC invalid, the clear, its audit row and — because PocWriter publishes
 * inside the transaction and PocNotifier waits for the commit — the notices all stand or fall together. If the trigger rolls
 * back, nothing here survives.
 *
 * <p><b>Call it LAST</b> in the triggering method. Clearing runs the compare-and-increment UPDATE, which flushes and then clears
 * the persistence context (see ProjectRepository), so entities the caller loaded earlier become detached; the caller must
 * already have built whatever it returns.
 *
 * <p>Every clear goes through {@link PocWriter#clearIfStillPoc}: the same single UPDATE as any other change, written only if
 * it matches. A lost race re-reads and decides again (bounded), and never writes an audit row or sends a notice of its own.
 */
@Service
@Transactional(propagation = Propagation.REQUIRED)
public class PocAutoClearer {

    private static final Logger log = LoggerFactory.getLogger(PocAutoClearer.class);

    /** Re-reads after a lost race before giving up; the next trigger or the daily re-check picks it up. */
    static final int MAX_ATTEMPTS = 3;

    private final ProjectRepository projectRepository;
    private final AppUserRepository userRepository;
    private final PocWriter writer;
    private final PocValidity validity;

    public PocAutoClearer(ProjectRepository projectRepository, AppUserRepository userRepository,
                          PocWriter writer, PocValidity validity) {
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.writer = writer;
        this.validity = validity;
    }

    /**
     * An allocation of {@code employeeId} on {@code projectId} was removed or changed. If that person is the project's POC and,
     * AFTER the change, no allocation row of theirs on the project covers today, the POC is cleared. A percentage-only edit
     * keeps a covering row, so it never clears.
     *
     * @param actor the Admin who made the change (the audit actor); null = the system
     * @return true if this call cleared the POC
     */
    public boolean onAllocationChanged(Long employeeId, Long projectId, PocChangeReason reason, AppUser actor) {
        // SYNC-922: a closed project (Completed / Inactive) keeps its POC whatever happens to the allocation
        return clearWhile(projectId, employeeId,
                () -> !validity.allocatedOn(projectId, employeeId, validity.today())
                        && !projectRepository.findById(projectId).map(PocValidity::isClosed).orElse(false), reason, actor);
    }

    /**
     * The person was deactivated or deleted: they stop being POC of every project they were POC of. Projects are processed in
     * ascending id so concurrent callers always take their row locks in the same order.
     */
    public int onUserLeft(Long userId, PocChangeReason reason) {
        int cleared = 0;
        List<Long> projectIds = projectRepository.findProjectIdsWherePocIs(userId);   // ORDER BY id
        for (Long projectId : projectIds) {
            if (clearWhile(projectId, userId, () -> true, reason, null)) cleared++;
        }
        return cleared;
    }

    /**
     * The project was closed (COMPLETED or INACTIVE): its POC, if any, is cleared. NOT used by the project edit any more (SYNC-922: a closed
     * project keeps its POC, who can still read the reports); kept for an explicit "close and clear" caller.
     */
    public boolean onProjectClosed(Long projectId) {
        Long poc = currentPoc(projectId);
        if (poc == null) return false;
        return clearWhile(projectId, poc, () -> true, PocChangeReason.PROJECT_CLOSED, null);
    }

    /**
     * The full re-check of one project (the daily job): clears the POC if the whole rule fails today. The reason says which
     * part failed; actor is the system. Returns true if this call cleared it.
     */
    public boolean revalidate(Long projectId, LocalDate today) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Project project = projectRepository.findById(projectId).orElse(null);
            Long pocId = project == null ? null : project.getStatusReportPocId();
            if (pocId == null) return false;

            AppUser poc = userRepository.findById(pocId).orElse(null);
            PocValidity.Failure failure = poc == null
                    ? PocValidity.Failure.USER_DELETED                    // cannot happen (FK SET NULL), but never leave it
                    : validity.failure(project, poc, today).orElse(null);
            if (failure == null) return false;                           // still valid: nothing to do

            if (writer.clearIfStillPoc(projectId, pocId, null, reasonFor(failure, projectId, pocId, today))) return true;
        }
        log.warn("Status Report POC re-check of project {} gave up after {} lost races; the next run will retry", projectId, MAX_ATTEMPTS);
        return false;
    }

    /** Maps what failed to the audit reason. A lapsed allocation is ALLOCATION_ENDED; anything else without a row is NOT_ALLOCATED. */
    PocChangeReason reasonFor(PocValidity.Failure failure, Long projectId, Long userId, LocalDate today) {
        return switch (failure) {
            case USER_DELETED -> PocChangeReason.USER_DELETED;
            case USER_INACTIVE -> PocChangeReason.USER_DEACTIVATED;
            case PROJECT_CLOSED -> PocChangeReason.PROJECT_CLOSED;
            case NOT_ALLOCATED -> validity.allocationEndedBefore(projectId, userId, today)
                    ? PocChangeReason.ALLOCATION_ENDED : PocChangeReason.NOT_ALLOCATED;
        };
    }

    /**
     * Clears {@code targetUserId} from the project if they are still its POC AND {@code stillApplies} says the trigger still
     * holds, retrying (re-reading) when another writer got in between. Returns true only when this call cleared it.
     */
    private boolean clearWhile(Long projectId, Long targetUserId, BooleanSupplier stillApplies,
                               PocChangeReason reason, AppUser actor) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (!Objects.equals(currentPoc(projectId), targetUserId)) return false;   // someone else already changed it
            if (!stillApplies.getAsBoolean()) return false;
            if (writer.clearIfStillPoc(projectId, targetUserId, actor, reason)) return true;
        }
        log.warn("Could not clear the Status Report POC of project {} after {} attempts (lost races)", projectId, MAX_ATTEMPTS);
        return false;
    }

    private Long currentPoc(Long projectId) {
        return projectRepository.findById(projectId).map(Project::getStatusReportPocId).orElse(null);
    }
}
