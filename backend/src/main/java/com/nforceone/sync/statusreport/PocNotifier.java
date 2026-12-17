package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.Set;

/**
 * Tells the people a Status Report POC change affects, in the app only (NotificationService — no email).
 *
 * <p>Runs only AFTER the change has committed ({@code AFTER_COMMIT}, no {@code fallbackExecution}: with no transaction, or
 * a rolled-back one, nothing is sent). The notification rows are written in their own new transaction
 * ({@code REQUIRES_NEW}) because the original one is already over. Everything is caught and logged: a notification problem
 * must never turn a change that has already been saved into an error for the caller. The new transaction is opened by a
 * template inside the try block rather than by {@code @Transactional} on the method, because with the annotation a failure
 * while COMMITTING the notification rows would be thrown outside any catch.
 *
 * <p>Nobody who is not an ACTIVE, non-deleted user is ever notified, and the actor (the person who made the change) never is.
 * The wording says who did what and for which project; it deliberately says nothing about menus or enforcement.
 *
 * <p><b>The Project Manager's own change</b> (reason MANUAL; the Project Manager is the actor and is never a recipient):
 * <ul>
 *   <li>assign (none to X): X</li>
 *   <li>replace (A to B): B and A</li>
 *   <li>clear (A to none): A</li>
 * </ul>
 *
 * <p><b>An automatic clear</b> (Story 3: the POC stopped qualifying; the actor is the Admin who removed the allocation, or
 * nobody — the system):
 * <ul>
 *   <li>the Project Manager is told on every automatic clear;</li>
 *   <li>the old POC is told when they were de-allocated or the project closed (ALLOCATION_REMOVED, ALLOCATION_ENDED,
 *       NOT_ALLOCATED, PROJECT_CLOSED) but not when their account was deactivated or deleted;</li>
 *   <li>one person is one notice: a Project Manager who is also the old POC gets the old-POC notice only.</li>
 * </ul>
 */
@Component
public class PocNotifier {

    public static final String TYPE_ASSIGNED = "STATUS_REPORT_POC_ASSIGNED";
    public static final String TYPE_REMOVED = "STATUS_REPORT_POC_REMOVED";
    public static final String TYPE_AUTO_CLEARED = "STATUS_REPORT_POC_AUTO_CLEARED";
    public static final String TYPE_PM_ASSIGNED = "PROJECT_PM_ASSIGNED";
    public static final String TYPE_PM_REMOVED = "PROJECT_PM_REMOVED";
    public static final String TYPE_LEAD_ASSIGNED = "PROJECT_LEAD_ASSIGNED";
    public static final String TYPE_LEAD_REMOVED = "PROJECT_LEAD_REMOVED";

    public static final String TITLE_ASSIGNED = "You are now the Status Report POC";
    public static final String TITLE_REMOVED = "You are no longer the Status Report POC";
    public static final String TITLE_AUTO_CLEARED = "Status Report POC cleared";
    public static final String TITLE_PM_ASSIGNED = "You are now the Project Manager";
    public static final String TITLE_PM_REMOVED = "You are no longer the Project Manager";
    public static final String TITLE_LEAD_ASSIGNED = "You are now a Team Lead";
    public static final String TITLE_LEAD_REMOVED = "You are no longer a Team Lead";

    /** Reasons for which the OLD POC is told (they stopped being allocated, or the project ended). */
    static final Set<PocChangeReason> TELLS_OLD_POC = Set.of(PocChangeReason.ALLOCATION_REMOVED,
            PocChangeReason.ALLOCATION_ENDED, PocChangeReason.NOT_ALLOCATED, PocChangeReason.PROJECT_CLOSED);

    private static final Logger log = LoggerFactory.getLogger(PocNotifier.class);

    private final NotificationService notifications;
    private final AppUserRepository users;
    private final TransactionTemplate newTransaction;

    public PocNotifier(NotificationService notifications, AppUserRepository users, PlatformTransactionManager transactionManager) {
        this.notifications = notifications;
        this.users = users;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPocChanged(PocChanged event) {
        try {
            newTransaction.executeWithoutResult(status -> deliver(event));
        } catch (Exception e) {
            log.error("Could not notify about the Status Report POC change on project {}: {}", event.projectId(), e.toString(), e);
        }
    }

    /**
     * A project's Project Manager changed: tells the NEW Project Manager that they were assigned (SYNC-892/893; never the old one, never the person who made the edit,
     * never someone who is not an active user). The POC itself is unchanged.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProjectPmChanged(ProjectPmChanged event) {
        try {
            newTransaction.executeWithoutResult(status -> deliverPmAssigned(event));
        } catch (Exception e) {
            log.error("Could not notify the new Project Manager of project {}: {}", event.projectId(), e.toString(), e);
        }
    }

    /** SYNC-890/891: a project got a (new) Team Lead: tells them, unless they made the change themselves or are not an active user. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProjectLeadChanged(ProjectLeadChanged event) {
        try {
            newTransaction.executeWithoutResult(status -> deliverLeadAssigned(event));
        } catch (Exception e) {
            log.error("Could not notify the new Team Lead of project {}: {}", event.projectId(), e.toString(), e);
        }
    }

    private void deliverLeadAssigned(ProjectLeadChanged e) {
        deliverLeadRemoved(e);
        if (e.newLeadId() == null || e.newLeadId().equals(e.actorId())) {
            return;
        }
        AppUser lead = users.findById(e.newLeadId())
                .filter(u -> u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null).orElse(null);
        if (lead == null) {
            return;
        }
        notifications.send(lead.getId(), TYPE_LEAD_ASSIGNED, TITLE_LEAD_ASSIGNED,
                "You have been assigned as Team Lead for " + e.projectName() + ".", null);
    }

    /** SYNC-916: the Team Lead who was replaced (or cleared) is told; never the actor, never the same person as the new lead, never a non-active user. */
    private void deliverLeadRemoved(ProjectLeadChanged e) {
        Long old = e.previousLeadId();
        if (old == null || old.equals(e.newLeadId()) || old.equals(e.actorId())) {
            return;
        }
        AppUser prev = users.findById(old)
                .filter(u -> u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null).orElse(null);
        if (prev == null) {
            return;
        }
        notifications.send(prev.getId(), TYPE_LEAD_REMOVED, TITLE_LEAD_REMOVED,
                "You have been removed as Team Lead for " + e.projectName() + ".", null);
    }

    /** SYNC-917: the Project Manager who was replaced is told; never the actor, never the new PM, never a non-active user. */
    private void deliverPmRemoved(ProjectPmChanged e) {
        Long old = e.previousPmId();
        if (old == null || old.equals(e.newPmId()) || old.equals(e.actorId())) {
            return;
        }
        AppUser prev = users.findById(old)
                .filter(u -> u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null).orElse(null);
        if (prev == null) {
            return;
        }
        notifications.send(prev.getId(), TYPE_PM_REMOVED, TITLE_PM_REMOVED,
                "You have been removed as Project Manager for " + e.projectName() + ".", null);
    }

    private void deliverPmAssigned(ProjectPmChanged e) {
        deliverPmRemoved(e);
        if (e.newPmId() == null || e.newPmId().equals(e.actorId())) {
            return;
        }
        AppUser pm = users.findById(e.newPmId())
                .filter(u -> u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null).orElse(null);
        if (pm == null) {
            return;
        }
        // SYNC-892/893: the wording QA expects, the same at project creation and on an Edit.
        String message = "You have been assigned as Project Manager for " + e.projectName() + ".";
        notifications.send(pm.getId(), TYPE_PM_ASSIGNED, TITLE_PM_ASSIGNED, message,
                pm.getRole() == AppUser.Role.PM ? settingsLink(e.projectId()) : null);
    }

    private void deliver(PocChanged e) {
        if (e.reason() == null || e.reason() == PocChangeReason.MANUAL) {
            deliverManual(e);
        } else {
            deliverAutomatic(e);
        }
    }

    // ------------------------------------------------------------------------------ the Project Manager's own change

    private void deliverManual(PocChanged e) {
        // No human actor has no "<PM name>" to put in the sentence.
        if (e.actorId() == null || e.actorName() == null) {
            return;
        }
        String where = where(e);
        if (e.newPocId() != null && !e.newPocId().equals(e.actorId())) {
            sendTo(e.newPocId(), e, TYPE_ASSIGNED, TITLE_ASSIGNED,
                    e.actorName() + " assigned you as the Status Report POC for " + where + ".", false);
        }
        if (e.oldPocId() != null && !e.oldPocId().equals(e.actorId())) {
            String verb = e.newPocId() == null ? "removed" : "replaced";
            sendTo(e.oldPocId(), e, TYPE_REMOVED, TITLE_REMOVED,
                    e.actorName() + " " + verb + " you as the Status Report POC for " + where + ".", false);
        }
    }

    // ------------------------------------------------------------------------------ an automatic clear

    private void deliverAutomatic(PocChanged e) {
        String where = where(e);
        boolean tellOldPoc = e.oldPocId() != null && TELLS_OLD_POC.contains(e.reason());
        boolean pmIsOldPoc = e.pmId() != null && e.pmId().equals(e.oldPocId());

        if (tellOldPoc) {
            // The Project Manager, when they are the old POC too, gets just this one notice — with the settings link a PM gets.
            sendTo(e.oldPocId(), e, TYPE_REMOVED, TITLE_REMOVED,
                    "You are no longer the Status Report POC for " + where + " because " + youClause(e.reason()) + ".", pmIsOldPoc);
        }
        if (e.pmId() != null && !(tellOldPoc && pmIsOldPoc)) {
            String who = e.oldPocName() == null || e.oldPocName().isBlank() ? "The Status Report POC" : e.oldPocName();
            String message = who + " is no longer the Status Report POC for " + where + " because " + theyClause(e.reason()) + "."
                    + (e.reason() == PocChangeReason.PROJECT_CLOSED ? "" : " Set a new POC in the project settings.");
            sendTo(e.pmId(), e, TYPE_AUTO_CLEARED, TITLE_AUTO_CLEARED, message, true);
        }
    }

    /** The old POC's own reason, in the second person. */
    static String youClause(PocChangeReason reason) {
        return switch (reason) {
            case ALLOCATION_REMOVED -> "your allocation was removed";
            case ALLOCATION_ENDED -> "your allocation ended";
            case NOT_ALLOCATED -> "you are no longer allocated to this project";
            case PROJECT_CLOSED -> "the project was closed";
            case USER_DEACTIVATED -> "your account was deactivated";
            case USER_DELETED -> "your account was deleted";
            case MANUAL -> "it was changed";
        };
    }

    /** The same reason, told to the Project Manager about someone else. */
    static String theyClause(PocChangeReason reason) {
        return switch (reason) {
            case ALLOCATION_REMOVED -> "their allocation was removed";
            case ALLOCATION_ENDED -> "their allocation ended";
            case NOT_ALLOCATED -> "they are no longer allocated to this project";
            case PROJECT_CLOSED -> "the project was closed";
            case USER_DEACTIVATED -> "their account was deactivated";
            case USER_DELETED -> "their account was deleted";
            case MANUAL -> "it was changed";
        };
    }

    // ------------------------------------------------------------------------------ shared

    private static String where(PocChanged e) {
        return e.projectCode() + " – " + e.projectName();
    }

    /** The settings page, offered only to someone with the Project Manager role (others could not open it). */
    static String settingsLink(Long projectId) {
        return "/projects/" + projectId + "/settings";
    }

    /**
     * Sends one notice, unless the recipient is the actor or is not a live (ACTIVE, non-deleted) user.
     *
     * @param linkForPmRole whether this notice carries the settings link — and then only when the recipient's role is PM
     */
    private void sendTo(Long recipientId, PocChanged e, String type, String title, String message, boolean linkForPmRole) {
        if (recipientId.equals(e.actorId())) {
            return;
        }
        Optional<AppUser> recipient = users.findById(recipientId)
                .filter(u -> u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null);
        if (recipient.isEmpty()) {
            return;
        }
        String link = linkForPmRole && recipient.get().getRole() == AppUser.Role.PM ? settingsLink(e.projectId()) : null;
        notifications.send(recipientId, type, title, message, link);
    }
}
