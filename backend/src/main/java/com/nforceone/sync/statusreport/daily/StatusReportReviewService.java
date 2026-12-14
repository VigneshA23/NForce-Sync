package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.HistoryItem;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReviewRow;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.VersionDetail;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.VersionItem;
import com.nforceone.sync.statusreport.daily.StatusReportStore.StoredReport;
import com.nforceone.sync.statusreport.daily.StatusReportStore.VersionRecord;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The reviewers' side of the Daily Report (Phase 2): the queue, approve, send back.
 *
 * <p><b>Who</b> ({@link StatusReportPolicy}): the approver fixed at submit time (the project's Team Lead, or the PM when the POC is the
 * Team Lead) decides, and the project's PM too once the report has escalated. Admins and Super Admins see every report but decide
 * nothing; nobody ever decides their own report. A decision does not look at POC validity, so a report that is pending when the POC
 * changes is still approved or sent back normally.
 *
 * <p><b>State machine</b>: {@code SUBMITTED -> APPROVED} or {@code SUBMITTED -> SENT_BACK} only, one guarded UPDATE
 * (state, version, not superseded); anything else is 409. {@code expectedVersion} is required, so a reviewer decides the report they
 * looked at: if it changed in between, 409 {@code STALE_VERSION}. A rejection (stored as {@code SENT_BACK}) needs a comment of 5 to 1000
 * characters once trimmed.
 *
 * <p>Every decision writes an event row with its capacity ({@code tl} for the Team Lead, {@code pm} for the PM; older rows may say {@code admin_override}) and publishes a
 * {@link StatusReportNotice}, delivered to the owner only after commit.
 */
@Service
@Transactional
public class StatusReportReviewService {

    public static final int MIN_COMMENT = 5;
    public static final int MAX_COMMENT = 1000;

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final StatusReportStore store;
    private final StatusReportPolicy policy;
    private final LeadAccessService leads;
    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;

    private static final Logger log = LoggerFactory.getLogger(StatusReportReviewService.class);

    /** The label an earlier version carries: it was rejected and has since been replaced by a newer submission. */
    public static final String SUPERSEDED = "Superseded";

    public StatusReportReviewService(AppUserRepository users, ProjectRepository projects, StatusReportStore store, StatusReportPolicy policy,
                                     LeadAccessService leads, ApplicationEventPublisher events, ObjectMapper objectMapper) {
        this.users = users;
        this.projects = projects;
        this.store = store;
        this.policy = policy;
        this.leads = leads;
        this.events = events;
        this.objectMapper = objectMapper;
    }

    /* ----------------------------------------------------------------------------------------------- queue */

    @Transactional(readOnly = true)
    public List<ReviewRow> queue(String email, String state, Long projectId, String query) {
        return queue(email, "daily", state, projectId, query);
    }

    /** {@code type} is "daily" (the default) or "weekly"; anything else is a 422. Same scope and same rules for both. */
    @Transactional(readOnly = true)
    public List<ReviewRow> queue(String email, String type, String state, Long projectId, String query) {
        return queue(email, type, state, projectId, query, null, null);
    }

    /** {@code from} / {@code to}: only reports whose day is in that range (either may be null); a range that ends before it starts is a 422. */
    @Transactional(readOnly = true)
    public List<ReviewRow> queue(String email, String type, String state, Long projectId, String query, LocalDate from, LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) {
            throw StatusReportRejection.unprocessable("BAD_DATE_RANGE", "The end date cannot be before the start date.");
        }
        String reportType = reportType(type);
        store.requireSchema();
        AppUser actor = actor(email);
        if (state != null && !Set.of("SUBMITTED", "APPROVED", "SENT_BACK").contains(state)) {
            throw StatusReportRejection.unprocessable("BAD_STATE_FILTER", "state must be SUBMITTED, APPROVED or SENT_BACK.");
        }
        Set<Long> scope = scope(actor); // null = every project
        // SYNC-773: plus the projects with a report still waiting on this person as the approver fixed at submit time (a Team Lead who was replaced)
        Set<Long> waiting = scope == null ? Set.of() : store.approverPendingProjectIds(actor.getId(), reportType);
        if (scope != null && scope.isEmpty() && waiting.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        if (projectId != null && scope != null && !scope.contains(projectId) && !waiting.contains(projectId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        }
        if (scope != null && !waiting.isEmpty()) {   // SYNC-843: a replaced Team Lead keeps the WHOLE project (read-only unless canDecide), not just their own rows
            scope = new java.util.LinkedHashSet<>(scope);
            scope.addAll(waiting);
        }
        Map<Long, Project> cache = new HashMap<>();
        Map<Long, String> approverNames = new HashMap<>();
        boolean weekly = "WEEKLY".equals(reportType);
        List<StatusReportStore.Row> found = store.reviewQueue(reportType, scope, waiting.isEmpty() ? null : actor.getId(), state, projectId, query, from, to);
        Map<Long, Integer> kept = store.versionCounts(found.stream().map(StatusReportStore.Row::id).toList());   // earlier versions kept at each rejection
        return found.stream().map(r -> {
            Project p = cache.computeIfAbsent(r.projectId(), id -> projects.findById(id).orElse(null));
            // only a report that is still waiting can be decided: a decided one never offers the actions, to either Team Lead
            boolean can = p != null && "SUBMITTED".equals(r.state())
                    && policy.canDecide(actor, p, r.ownerId(), r.approverId(), r.escalatedAt() != null, reportType);
            // a Weekly row's periodDate is its Friday; its Monday is four days earlier
            return new ReviewRow(r.id(), r.projectId(), r.projectName(), r.ownerId(), r.ownerName(), r.state(), r.periodDate(), r.title(), r.updatedAt(), can,
                    reportType, weekly && r.periodDate() != null ? r.periodDate().minusDays(4) : r.periodDate(),
                    r.submittedAt(), r.escalatedAt() != null, r.decidedByName(), r.decidedAt(),
                    // the Team Lead the report was waiting on: only worth showing while it is escalated and still pending
                    r.escalatedAt() != null && "SUBMITTED".equals(r.state()) && r.approverId() != null
                            ? approverNames.computeIfAbsent(r.approverId(), uid -> users.findById(uid).map(AppUser::getFullName).orElse(null)) : null,
                    1 + kept.getOrDefault(r.id(), 0));
        }).toList();
    }

    /**
     * The audit trail of one report (submit, escalation, approve, reject with its full comment). Read rules are the report's own:
     * a project you may not see is 403, and a draft is 404 to everyone but its owner and the filing POC.
     */
    @Transactional(readOnly = true)
    public List<HistoryItem> history(String email, long id) {
        readable(email, id);
        return store.history(id).stream().map(e -> new HistoryItem(e.action(), e.actorName(), e.capacity(), e.detail(), e.at())).toList();
    }

    /**
     * The earlier versions of a report (kept when it was rejected), oldest first, each marked Superseded with its rejection comment.
     * Same read rules as the report itself, so the owner, the project's POC, Team Lead and PM, and Admins (read-only) can see them.
     */
    @Transactional(readOnly = true)
    public List<VersionItem> versions(String email, long id) {
        readable(email, id);
        return store.versions(id).stream().map(StatusReportReviewService::versionItem).toList();
    }

    /** One earlier version in full (its content as it was rejected), read-only; 404 when the report has no such version. */
    @Transactional(readOnly = true)
    public VersionDetail version(String email, long id, int no) {
        StoredReport r = readable(email, id);
        VersionRecord v = store.version(id, no).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Version not found"));
        DailyReportBody body;
        try {
            body = objectMapper.readValue(v.bodyJson(), DailyReportBody.class);
        } catch (RuntimeException e) {
            log.error("Could not read version {} of status report {}: {}", no, id, e.toString());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "This version could not be read.");
        }
        return new VersionDetail(v.versionNo(), SUPERSEDED, r.projectId(), r.projectName(), v.title(), v.submittedAt(), v.decidedAt(),
                v.decidedByName(), v.comment(), body);
    }

    private static VersionItem versionItem(VersionRecord v) {
        return new VersionItem(v.versionNo(), SUPERSEDED, v.submittedAt(), v.decidedAt(), v.decidedByName(), v.comment());
    }

    /** The report, for someone who may read it: 403 for a project the person may not see, 404 for a draft that is not theirs. */
    private StoredReport readable(String email, long id) {
        store.requireSchema();
        AppUser actor = actor(email);
        StoredReport r = store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found"));
        Project project = projects.findById(r.projectId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE));
        boolean former = store.wasApproverIn(actor.getId(), r.projectId());   // SYNC-843: a replaced Team Lead reads the whole project
        policy.requireCanRead(actor, project, r.ownerId(), r.approverId(), former);   // SYNC-773: the stored approver keeps reading what was routed to them
        if (!policy.canRead(actor, project, r.ownerId(), r.state(), r.approverId(), former)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
        return r;
    }

    /** Keeps the content that was just rejected as the report's next earlier version. A problem here is logged, never allowed to undo the rejection. */
    private void keepRejectedVersion(StoredReport r) {
        try {
            store.saveVersion(r.id(), objectMapper.writeValueAsString(r.body()));
        } catch (RuntimeException e) {
            log.error("Could not keep the rejected version of status report {}: {}", r.id(), e.toString());
        }
    }

    private static String reportType(String type) {
        if (type == null || type.isBlank() || type.equalsIgnoreCase("daily")) return "DAILY";
        if (type.equalsIgnoreCase("weekly")) return "WEEKLY";
        throw StatusReportRejection.unprocessable("BAD_TYPE", "type must be daily or weekly.");
    }

    /** The projects whose reports this person may see in the queue: null = all (Admin / Super Admin); a PM's managed projects plus a Team Lead's led ones. */
    private Set<Long> scope(AppUser actor) {
        if (StatusReportPolicy.isAdminGroup(actor)) return null;
        Set<Long> ids = new HashSet<>();
        projects.findByPmIdOrderByNameAsc(actor.getId()).forEach(p -> ids.add(p.getId())); // the PM is per project, not the PM system role
        Set<Long> led = leads.ledProjectIds(actor.getId());
        if (led != null) ids.addAll(led);
        return ids;
    }

    /* ----------------------------------------------------------------------------------------------- decide */

    public void approve(String email, long id, Long expectedVersion) {
        decide(email, id, expectedVersion, "APPROVED", null);
    }

    public void sendBack(String email, long id, Long expectedVersion, String comment) {
        decide(email, id, expectedVersion, "SENT_BACK", comment);
    }

    private void decide(String email, long id, Long expectedVersion, String newState, String comment) {
        store.requireSchema();
        AppUser actor = actor(email);
        StoredReport r = store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found"));
        Project project = projects.findById(r.projectId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_DECIDE));
        policy.requireCanDecide(actor, project, r.ownerId(), r.approverId(), r.escalatedAt() != null, r.reportType());   // 403 first: nothing below says anything to a non-reviewer

        // A draft is the POC's private working copy: a reviewer is told it does not exist, not that it is the wrong state.
        if ("DRAFT".equals(r.state())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
        if (expectedVersion == null) throw StatusReportRejection.unprocessable("VERSION_REQUIRED", "expectedVersion is required.");
        String text = comment == null ? null : comment.trim();
        if ("SENT_BACK".equals(newState)) {
            if (text == null || text.isEmpty()) throw StatusReportRejection.unprocessable("COMMENT_REQUIRED", "Say what needs to change: a comment is required to reject a report.");
            if (text.length() < MIN_COMMENT) throw StatusReportRejection.unprocessable("COMMENT_TOO_SHORT", "The comment must be at least " + MIN_COMMENT + " characters.");
            if (text.length() > MAX_COMMENT) throw StatusReportRejection.unprocessable("COMMENT_TOO_LONG", "The comment is too long (max " + MAX_COMMENT + " characters).");
            if (text.indexOf('\u0000') >= 0) throw StatusReportRejection.unprocessable("COMMENT_INVALID", "The comment contains an invalid character.");
        }
        if (r.superseded()) throw StatusReportRejection.conflict("SUPERSEDED", "This report was replaced by a newer report for the same day and cannot be decided.");
        if (!"SUBMITTED".equals(r.state())) {
            throw StatusReportRejection.conflict("BAD_STATE", "Only a report that is waiting for approval can be approved or rejected.");
        }
        if (!store.decide(id, expectedVersion.intValue(), newState, actor.getId(), text)) {
            throw StatusReportRejection.conflict("STALE_VERSION", "This report was changed since you opened it. Reload it.");
        }
        if ("SENT_BACK".equals(newState)) keepRejectedVersion(r);   // r is still the content that was decided: nothing could be edited while it was pending
        store.addEvent(project.getId(), id, actor.getId(), "APPROVED".equals(newState) ? "APPROVE" : "SEND_BACK", policy.capacity(actor, project), "APPROVED".equals(newState) ? r.title() : text);
        events.publishEvent(new StatusReportNotice("APPROVED".equals(newState) ? StatusReportNotice.Kind.APPROVED : StatusReportNotice.Kind.SENT_BACK,
                id, project.getId(), actor.getId(), actor.getFullName(), r.ownerId(), r.ownerName(), r.title(), text, "WEEKLY".equals(r.reportType())));
    }

    private AppUser actor(String email) {
        AppUser u = users.findByEmailAndDeletedAtIsNull(email).orElse(null);
        if (!StatusReportPolicy.isActive(u)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_DECIDE);
        return u;
    }
}
