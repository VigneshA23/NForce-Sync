package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.MyPocProjectDto;
import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import com.nforceone.sync.statusreport.dto.StatusReportPocDto;
import com.nforceone.sync.statusreport.dto.UpdateStatusReportPocRequest;
import com.nforceone.sync.config.BusinessClock;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The three Status Report POC operations a Project Manager can do from the project settings page: read the current POC,
 * search who could be the POC, and change it. Each runs in one transaction and starts with the same authorization, so
 * the policy is applied identically to the candidate search and to the save.
 */
@Service
public class StatusReportPocService {

    /** Longest accepted search text. Anything longer is a 400, not silently cut: a truncated search could match more. */
    public static final int MAX_QUERY_LENGTH = 100;
    /** At most this many candidates are returned. */
    public static final int MAX_CANDIDATES = 20;
    /** The escape character used in the LIKE pattern (see {@link #likePattern}). */
    private static final char ESCAPE = '!';

    private final StatusReportPocPolicy policy;
    private final PocWriter writer;
    private final AllocationRepository allocationRepository;
    private final ProjectRepository projectRepository;
    private final AppUserRepository userRepository;
    private final BusinessClock clock;

    public StatusReportPocService(StatusReportPocPolicy policy, PocWriter writer,
                                  AllocationRepository allocationRepository, ProjectRepository projectRepository,
                                  AppUserRepository userRepository, BusinessClock clock) {
        this.policy = policy;
        this.writer = writer;
        this.allocationRepository = allocationRepository;
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    /**
     * The signed-in Project Manager's own projects with their current POC, for the sidebar "Status Report POC" page: every
     * project whose pm_id is the actor, in ANY status (ON_HOLD and closed ones too, so the PM can see them; the settings page
     * says what can still be changed), ordered by name by the existing query. Nothing but the six listed fields leaves here.
     */
    @Transactional(readOnly = true)
    public List<MyPocProjectDto> myProjects(String actorEmail) {
        AppUser actor = policy.requireActor(actorEmail);
        policy.requireActivePm(actor);
        List<Project> mine = projectRepository.findByPmIdOrderByNameAsc(actor.getId());
        Set<Long> pocIds = mine.stream().map(Project::getStatusReportPocId).filter(id -> id != null).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!pocIds.isEmpty()) {
            userRepository.findAllById(pocIds).forEach(u -> names.put(u.getId(), u.getFullName()));
        }
        return mine.stream()
                .map(p -> new MyPocProjectDto(p.getId(), p.getCode(), p.getName(), p.getStatus().name(),
                        p.getStatusReportPocId(),
                        p.getStatusReportPocId() == null ? null : names.get(p.getStatusReportPocId())))
                .toList();
    }

    /** The current POC. Open to the project's Project Manager in any project status (a closed project is shown, read-only). */
    @Transactional(readOnly = true)
    public StatusReportPocDto get(String actorEmail, Long projectId) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);
        return writer.stateOf(project);
    }

    /** ACTIVE users allocated to the project today whose name contains {@code q}; id + name only, at most 20. */
    @Transactional(readOnly = true)
    public List<PocCandidateDto> candidates(String actorEmail, Long projectId, String q) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);
        if (q != null && q.length() > MAX_QUERY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Search text is too long (at most " + MAX_QUERY_LENGTH + " characters)");
        }
        return allocationRepository.findPocCandidates(
                project.getId(), clock.today(), likePattern(q), PageRequest.of(0, MAX_CANDIDATES));
    }

    /**
     * Sets, replaces or clears the POC. The order of the checks is part of the contract and is tested:
     * authorize (403), body present (400: the {@code userId} KEY must be there; an explicit null means clear, a missing key
     * is an error, never "no change"), project not closed (422), target eligible (422; a clear has no target, so that step is
     * skipped), then the compare-and-increment (409 on a stale version). Setting the same POC, or clearing an already-empty
     * one, is a no-op: nothing written, no audit row, no notification.
     */
    @Transactional
    public StatusReportPocDto change(String actorEmail, Long projectId, UpdateStatusReportPocRequest request) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);                    // 1. 403
        if (request == null || !request.userIdPresent()
                || request.expectedVersion() == null || request.expectedVersion() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "userId (a user id, or null to clear) and expectedVersion are required"); // 2. 400
        }
        policy.requireChangeable(project);                                               // 3. 422 PROJECT_CLOSED
        if (!request.isClear()) {
            policy.requireEligible(project, request.userId());                           // 4. 422 (a clear has no target)
        }
        return writer.change(projectId, request.expectedVersion(), request.userId(),     // 5. no-op / 6. 409
                actor, PocChangeReason.MANUAL);
    }

    /**
     * A case-insensitive "contains" LIKE pattern from what the user typed. {@code % _} and the escape character itself are
     * escaped so they match literally (typing "%" must not list everyone). Blank input means "no filter".
     */
    static String likePattern(String q) {
        String text = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder("%");
        for (char c : text.toCharArray()) {
            if (c == '%' || c == '_' || c == ESCAPE) {
                sb.append(ESCAPE);
            }
            sb.append(c);
        }
        return sb.append('%').toString();
    }
}
