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
 *   <li><b>SUBMITTED</b> (and a resubmit, with its version) goes ONLY to the approver fixed at submit time (the Team Lead, or the PM when
 *       there is no Team Lead or the POC is the Team Lead). A PM who is not the approver is told only when the report escalates to them.
 *       Admins and Super Admins only view, so they are not told. The actor is never told, and an
 *       inactive or deleted user never is. When nobody at all can decide it (no usable Team Lead and no active PM) every active Admin and Super Admin gets an INFORMATIONAL
 *       notice instead ({@link #TYPE_NO_PM}): "assign a PM", linking to Projects &amp; Allocation, with NO decide link. They are
 *       read-only on reports, so the report simply stays Pending.</li>
 *   <li><b>APPROVED</b> and <b>SENT_BACK</b> go to the report's original owner (with the reviewer's comment on a send-back),
 *       unless the owner is the actor or is not a live user.</li>
 * </ul>
 * The link is built here on the server: reviewers get {@code /report-review?report=ID}, the owner {@code /status-report?report=ID}.
 */
@Component
public class StatusReportNotifier {

    public static final String TYPE_SUBMITTED = "STATUS_REPORT_SUBMITTED";
    /** A Daily report that was sent back and is submitted again; the message carries its version (2 = the first resubmission). */
    public static final String TYPE_RESUBMITTED = "STATUS_REPORT_RESUBMITTED";
    /** Informational, to Admins / Super Admins only: a submitted report has nobody who can decide it. Never carries a decide link. */
    public static final String TYPE_NO_PM = "STATUS_REPORT_NO_PM";
    /** Where "assign a PM" happens (Admin menu: Projects and Allocation). */
    public static final String ASSIGN_PM_LINK = "/admin/projects";
    public static final String TYPE_APPROVED = "STATUS_REPORT_APPROVED";
    public static final String TYPE_SENT_BACK = "STATUS_REPORT_SENT_BACK";
    public static final String TYPE_ESCALATED = "STATUS_REPORT_ESCALATED";
    /** The POC took a submitted report back before it was decided; goes to its approver only, informational (no decide link). */
    public static final String TYPE_WITHDRAWN = "STATUS_REPORT_WITHDRAWN";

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
                Set<Long> deciders = submitRecipients(n);
                boolean again = !n.weekly() && n.submission() != null && n.submission() > 1;
                for (Long id : deciders) {
                    if (again) {
                        notifications.send(id, TYPE_RESUBMITTED, clip(what + " resubmitted (v" + n.submission() + "): " + n.title(), 200),
                                n.ownerName() + " resubmitted \"" + n.title() + "\" for approval (version " + n.submission() + ").", reviewLink(n));
                    } else {
                        notifications.send(id, TYPE_SUBMITTED, clip(what + " awaiting approval: " + n.title(), 200),
                                n.ownerName() + " submitted \"" + n.title() + "\" for approval.", reviewLink(n));
                    }
                }
                // The PM is not told about a submit, but a live PM (who is not the submitter) will get the report when it escalates, so
                // Admins are asked to "assign a PM" only when nobody at all can ever take it.
                AppUser pmLater = projects.findById(n.projectId()).map(Project::getPm).orElse(null);
                boolean pmWillGetIt = live(pmLater) && pmLater.getId() != n.actorId();
                if (deciders.isEmpty() && !pmWillGetIt) {
                    String projectName = projects.findById(n.projectId()).map(Project::getName).orElse("this project");
                    boolean pmSubmitted = projects.findById(n.projectId()).map(p -> p.getPm() != null && p.getPm().getId().equals(n.actorId())).orElse(false);
                    String why = pmSubmitted
                            ? "its PM submitted it, and nobody else can decide it"
                            : "project " + projectName + " has no active PM";
                    for (Long id : infoRecipients(n)) {
                        notifications.send(id, TYPE_NO_PM, clip(what + " cannot be decided: " + n.title(), 200),
                                "\"" + n.title() + "\" is Pending and cannot be decided: " + why + ". Assign a PM for " + projectName + ".", ASSIGN_PM_LINK);
                    }
                }
            }
            // A dated Daily report reads "Daily report for project X on DD-MM-YYYY is approved by A."; anything else names its title.
            case APPROVED -> toOwner(n, TYPE_APPROVED, what + " approved: " + n.title(),
                    dailyParts(n).map(p -> "Daily report for project " + p.project() + " on " + p.date() + " is approved by " + n.actorName() + ".")
                            .orElseGet(() -> n.actorName() + " approved \"" + n.title() + "\"."));
            // A rejection names the project and the day (from the dated title) and carries the reviewer's full comment.
            case SENT_BACK -> toOwner(n, TYPE_SENT_BACK, what + " rejected: " + n.title(),
                    dailyParts(n).map(p -> n.actorName() + " rejected the Daily report for project " + p.project() + " on " + p.date() + ". Reason: " + n.comment())
                            .orElseGet(() -> n.actorName() + " rejected \"" + n.title() + "\". Reason: " + n.comment()));
            case ESCALATED -> escalated(n);
            // Only the approver the report was waiting for (the same person a submit tells). The link opens the review list, where the
            // report is no longer queued; it comes back, as a resubmission, if the POC submits it again.
            case WITHDRAWN -> {
                for (Long id : submitRecipients(n)) {
                    notifications.send(id, TYPE_WITHDRAWN, clip(what + " withdrawn: " + n.title(), 200),
                            n.actorName() + " withdrew \"" + n.title() + "\" before it was decided. It is no longer waiting for you; you will be told if it is submitted again.",
                            "/report-review" + (n.weekly() ? "?type=weekly" : ""));
                }
            }
        }
    }

    /** The project and date of a dated Daily report's title; empty for a Weekly report or a title that does not parse. */
    private static java.util.Optional<DailyReportContent.TitleParts> dailyParts(StatusReportNotice n) {
        return n.weekly() ? java.util.Optional.empty() : DailyReportContent.parseTitle(n.title());
    }

    /** "for more than 48 hours", or just "too long" when the notice does not say. */
    private static String waited(StatusReportNotice n) {
        return n.hoursWaiting() == null ? "too long" : "for more than " + n.hoursWaiting() + " hours";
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
        if (live(pm)) {
            notifications.send(pm.getId(), TYPE_ESCALATED, clip("Report escalated to you: " + n.title(), 200),
                    "\"" + n.title() + "\" by " + n.ownerName() + " has waited " + waited(n) + " with no decision from the Team Lead, so it now needs your decision.",
                    reviewLink(n));
        }
        AppUser approver = n.approverId() == null ? null : users.findById(n.approverId()).orElse(null);
        if (live(approver) && (pm == null || approver.getId() != pm.getId())) {
            notifications.send(approver.getId(), TYPE_ESCALATED, clip("Report escalated to the PM: " + n.title(), 200),
                    "\"" + n.title() + "\" by " + n.ownerName() + " has waited " + waited(n) + " with no decision and has been escalated to the Project Manager. You can still decide it.",
                    reviewLink(n));
        }
    }

    /**
     * ONLY the approver fixed at submit time: the Team Lead, or the PM when the project has no Team Lead or the POC is the Team Lead.
     * A PM who is not the approver is NOT told about a submit or a resubmit: they hear about the report only when it escalates to them
     * (see {@link #escalated}). Admins and Super Admins only view, so they are not told. Never the actor, never a non-live user.
     */
    Set<Long> submitRecipients(StatusReportNotice n) {
        Set<Long> out = new LinkedHashSet<>();
        Project project = projects.findById(n.projectId()).orElse(null);
        AppUser approver = n.approverId() != null ? users.findById(n.approverId()).orElse(null)
                : project == null ? null : (!n.weekly() && project.getLead() != null ? project.getLead() : project.getPm());   // a Weekly report is decided by the PM only
        if (live(approver) && approver.getId() != n.actorId()) out.add(approver.getId());
        return out;
    }

    /** Every active Admin and Super Admin who is not the actor: told, informationally, that nobody can decide a report. */
    Set<Long> infoRecipients(StatusReportNotice n) {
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
