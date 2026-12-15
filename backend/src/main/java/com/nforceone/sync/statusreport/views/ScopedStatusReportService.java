package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.StatusReportPolicy;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.ListResponse;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Row;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Team Lead and PM "Status Reports" list: the Daily reports of the projects the caller LEADS ({@code role=tl}) or MANAGES ({@code role=pm}).
 *
 * <p>The scope is the caller's own project ids, applied in SQL: a project of somebody else is a 403 (never an empty list, never a hint
 * that it exists), a caller who leads or manages nothing is a 403 too, and a draft is never listed (the repository's base excludes it).
 * Team Lead and PM are per-project roles, so the scope comes from {@code project.lead_id} / {@code project.pm_id}, not the system role.
 * {@code canDecide} on each row is the SAME {@link StatusReportPolicy} answer the review screen uses.
 */
@Service
@Transactional(readOnly = true)
public class ScopedStatusReportService {

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final LeadAccessService leads;
    private final StatusReportStore store;
    private final StatusReportPolicy policy;
    private final ScopedStatusReportRepository repo;

    public ScopedStatusReportService(AppUserRepository users, ProjectRepository projects, LeadAccessService leads, StatusReportStore store,
                                     StatusReportPolicy policy, ScopedStatusReportRepository repo) {
        this.users = users;
        this.projects = projects;
        this.leads = leads;
        this.store = store;
        this.policy = policy;
        this.repo = repo;
    }

    public ListResponse list(String email, String role, Filters f) {
        String r = role(role);
        store.requireSchema();
        AppUser actor = actor(email);
        Set<Long> scope = scope(actor, r);
        // SYNC-773: a report still waiting on this person as the approver fixed at submit time stays theirs after the project's Team Lead / PM changed
        Set<Long> waiting = store.approverPendingProjectIds(actor.getId(), "DAILY");
        Long approverId = waiting.isEmpty() ? null : actor.getId();
        if (scope.isEmpty() && waiting.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        if (f != null && f.project() != null && !scope.contains(f.project()) && !waiting.contains(f.project())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        }
        validate(f);
        // SYNC-886: a replaced Team Lead keeps ONLY the reports routed to them (approverId below), never the rest of the project: a report submitted or
        // resubmitted after the change is routed to the new Team Lead and is not theirs. (SYNC-843 once gave them the whole project.)

        Map<Long, Project> cache = new HashMap<>();
        List<ScopedStatusReportRepository.Stored> stored = repo.list(scope, approverId, f, ScopedStatusReportRepository.LIST_LIMIT);
        List<Row> rows = stored.stream().map(s -> {
            Project p = cache.computeIfAbsent(s.projectId(), id -> projects.findById(id).orElse(null));
            boolean can = p != null && policy.canDecide(actor, p, s.pocId(), s.approverId(), s.escalated(), "DAILY") && "SUBMITTED".equals(rawState(s.state()));
            return new Row(s.id(), s.projectId(), s.projectName(), s.pocId(), s.pocName(), s.reportDate(), s.state(), s.submittedAt(), s.decidedByName(),
                    s.decidedByRole(), s.decidedAt(), s.rejectionComment(), can);
        }).toList();
        return new ListResponse(r, rows, repo.counts(scope, approverId, f), repo.options(scope, approverId), stored.size() >= ScopedStatusReportRepository.LIST_LIMIT);
    }

    /** The list's bucket back to "is it still waiting for a decision": only a SUBMITTED report can be decided. */
    private static String rawState(String bucket) {
        return switch (bucket) {
            case "PENDING_TL", "PENDING_PM", "ESCALATED" -> "SUBMITTED";
            default -> bucket;
        };
    }

    /** The projects the caller leads (tl) or manages (pm). Never null, may be empty. */
    Set<Long> scope(AppUser actor, String role) {
        Set<Long> ids = new LinkedHashSet<>();
        if ("pm".equals(role)) {
            projects.findByPmIdOrderByNameAsc(actor.getId()).forEach(p -> ids.add(p.getId()));
        } else {
            Set<Long> led = leads.ledProjectIds(actor.getId());
            if (led != null) ids.addAll(led);
        }
        return ids;
    }

    static String role(String role) {
        if (role != null && (role.equalsIgnoreCase("tl") || role.equalsIgnoreCase("pm"))) return role.toLowerCase();
        throw StatusReportRejection.unprocessable("BAD_ROLE", "role must be tl or pm.");
    }

    private static void validate(Filters f) {
        if (f == null) return;
        if (f.state() != null && !f.state().isBlank() && !ScopedStatusReportDtos.STATES.contains(f.state())) {
            throw StatusReportRejection.unprocessable("BAD_STATE_FILTER", "state must be PENDING, ESCALATED, APPROVED or REJECTED.");
        }
        LocalDate from = date(f.from(), "from");
        LocalDate to = date(f.to(), "to");
        if (from != null && to != null && to.isBefore(from)) throw StatusReportRejection.unprocessable("BAD_RANGE", "To cannot be before From.");
    }

    private static LocalDate date(String s, String name) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw StatusReportRejection.unprocessable("BAD_DATE", name + " must be a date (yyyy-MM-dd).");
        }
    }

    private AppUser actor(String email) {
        AppUser u = users.findByEmailAndDeletedAtIsNull(email).orElse(null);
        if (!StatusReportPolicy.isActive(u)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        return u;
    }
}
