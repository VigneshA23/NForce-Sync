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
import java.util.List;
import java.util.Set;

/**
 * Tells people about a report in the app only (NotificationService, no email), AFTER the change has committed
 * ({@code AFTER_COMMIT}, no fallback: no transaction or a rolled-back one sends nothing). The rows are written in their own new
 * transaction and every failure is caught and logged: a notification problem never turns a saved change into an error.
 *
 * <ul>
 *   <li><b>SUBMITTED</b> goes to the project's PM when that person is an ACTIVE, non-deleted user with the PM role who is not the
 *       actor (the people who can decide it); otherwise to every active Admin and Super Admin. The actor is never told, and an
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
        }
    }

    private static String reviewLink(StatusReportNotice n) {
        return "/report-review?report=" + n.reportId() + (n.weekly() ? "&type=weekly" : "");
    }

    private static String ownerLink(StatusReportNotice n) {
        return n.weekly() ? "/status-report/weekly/" + n.reportId() : "/status-report?report=" + n.reportId();
    }

    /** The project's PM when they can actually decide it, else the Admin and Super Admin pool; never the actor, never a non-live user. */
    Set<Long> submitRecipients(StatusReportNotice n) {
        Project project = projects.findById(n.projectId()).orElse(null);
        AppUser pm = project == null ? null : project.getPm();
        if (pm != null && live(pm) && pm.getRole() == AppUser.Role.PM && pm.getId() != n.actorId()) {
            return Set.of(pm.getId());
        }
        Set<Long> out = new LinkedHashSet<>();
        List<AppUser> pool = users.findByRoleInAndStatusAndDeletedAtIsNullOrderByFullNameAsc(
                List.of(AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN), AppUser.Status.ACTIVE);
        for (AppUser a : pool) if (live(a) && a.getId() != n.actorId()) out.add(a.getId());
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
