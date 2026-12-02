package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Tells people about a report in the app only (NotificationService, no email), AFTER the change has committed
 * ({@code AFTER_COMMIT}, no fallback: no transaction or a rolled-back one sends nothing). The rows are written in their own new
 * transaction and every failure is caught and logged: a notification problem never turns a saved change into an error.
 *
 * <ul>
 *   <li><b>SUBMITTED</b> goes to the approver fixed at submit time (the Team Lead, or the PM when the POC is the Team Lead) and to the
 *       project's PM for information. Admins and Super Admins only view, so they are not told. The actor is never told, and an
 *       inactive or deleted user never is.</li>
 *   <li><b>APPROVED</b> and <b>SENT_BACK</b> go to the report's original owner (with the reviewer's comment on a send-back),
 *       unless the owner is the actor or is not a live user.</li>
 * </ul>
 * The link is built here on the server: reviewers get {@code /report-review?report=ID}, the owner {@code /status-report?report=ID}.
 */
@Component
public class StatusReportNotifier {

    public static final String TYPE_SUBMITTED = "STATUS_REPORT_SUBMITTED";
    public static final String TYPE_APPROVED = "STATUS_REPORT_APPROVED";
    public static final String TYPE_SENT_BACK = "STATUS_REPORT_SENT_BACK";
    public static final String TYPE_ESCALATED = "STATUS_REPORT_ESCALATED";

    private static final Logger log = LoggerFactory.getLogger(StatusReportNotifier.class);

    private final NotificationService notifications;
    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final TransactionTemplate newTransaction;

    public StatusReportNotifier(NotificationService notifications, AppUserRepository users, ProjectRepository projects,
                                PlatformTransactionManager transactionManager) {
        this.notifications = notifications;
        this.users = users;
        this.projects = projects;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotice(StatusReportNotice n) {
        try {
            newTransaction.executeWithoutResult(status -> deliver(n));
        } catch (Exception e) {
            log.error("Could not notify about status report {} ({}): {}", n.reportId(), n.kind(), e.toString(), e);
        }
    }

    void deliver(StatusReportNotice n) {
        // A Weekly report says so ("Weekly report ..."; its title already names the week) and links to the weekly pages.
        String what = n.weekly() ? "Weekly report" : "Report";
        switch (n.kind()) {
            case SUBMITTED -> {
                for (Long id : submitRecipients(n)) {
                    notifications.send(id, TYPE_SUBMITTED, clip(what + " awaiting approval: " + n.title(), 200),
                            n.ownerName() + " submitted \"" + n.title() + "\" for approval.", reviewLink(n));
                }
            }
            case APPROVED -> toOwner(n, TYPE_APPROVED, what + " approved: " + n.title(),
                    n.actorName() + " approved \"" + n.title() + "\".");
            case SENT_BACK -> toOwner(n, TYPE_SENT_BACK, what + " sent back: " + n.title(),
                    n.actorName() + " sent \"" + n.title() + "\" back: " + n.comment());
            case ESCALATED -> escalated(n);
        }
    }

    private static String reviewLink(StatusReportNotice n) {
        return "/report-review?report=" + n.reportId() + (n.weekly() ? "&type=weekly" : "");
    }

    private static String ownerLink(StatusReportNotice n) {
        return n.weekly() ? "/status-report/weekly/" + n.reportId() : "/status-report?report=" + n.reportId();
    }

    /** The PM (who may now decide) is asked to act; the Team Lead who did not decide in time is told it moved. Never the owner or an Admin. */
    private void escalated(StatusReportNotice n) {
        Project project = projects.findById(n.projectId()).orElse(null);
        AppUser pm = project == null ? null : project.getPm();
        if (live(pm) && pm.getRole() == AppUser.Role.PM) {
            notifications.send(pm.getId(), TYPE_ESCALATED, clip("Report escalated to you: " + n.title(), 200),
                    "\"" + n.title() + "\" by " + n.ownerName() + " has had no decision from the Team Lead, so it now needs your decision.",
                    reviewLink(n));
        }
        AppUser approver = n.approverId() == null ? null : users.findById(n.approverId()).orElse(null);
        if (live(approver) && (pm == null || approver.getId() != pm.getId())) {
            notifications.send(approver.getId(), TYPE_ESCALATED, clip("Report escalated to the PM: " + n.title(), 200),
                    "\"" + n.title() + "\" by " + n.ownerName() + " had no decision in time and has been escalated to the Project Manager. You can still decide it.",
                    reviewLink(n));
        }
    }

    /**
     * The approver fixed at submit time (the Team Lead, or the PM when the POC is the Team Lead), plus the project's PM so they can
     * see what is coming (they can decide only after it escalates). Admins and Super Admins only view, so they are not told.
     * Never the actor, never a non-live user.
     */
    Set<Long> submitRecipients(StatusReportNotice n) {
        Set<Long> out = new LinkedHashSet<>();
        Project project = projects.findById(n.projectId()).orElse(null);
        AppUser approver = n.approverId() != null ? users.findById(n.approverId()).orElse(null)
                : project == null ? null : (project.getLead() != null ? project.getLead() : project.getPm());
        if (live(approver) && approver.getId() != n.actorId()) out.add(approver.getId());
        AppUser pm = project == null ? null : project.getPm();
        if (pm != null && live(pm) && pm.getRole() == AppUser.Role.PM && pm.getId() != n.actorId()) out.add(pm.getId());
        return out;
    }

    private void toOwner(StatusReportNotice n, String type, String title, String message) {
        if (n.ownerId() == n.actorId()) return;
        AppUser owner = users.findById(n.ownerId()).orElse(null);
        if (!live(owner)) return;
        notifications.send(owner.getId(), type, clip(title, 200), message, ownerLink(n));
    }

    private static boolean live(AppUser u) {
        return u != null && u.getStatus() == AppUser.Status.ACTIVE && u.getDeletedAt() == null;
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
