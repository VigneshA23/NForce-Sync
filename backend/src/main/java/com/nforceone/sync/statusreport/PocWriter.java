package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.dto.StatusReportPocDto;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The ONE writer of a project's Status Report POC. Every change — the Project Manager's own, and (Story 3) the automatic
 * clears — goes through {@link #change}, so the version is always bumped by the same single compare-and-increment UPDATE and
 * every change leaves exactly one audit row, written in the same transaction (an audit failure rolls the change back).
 *
 * <p>{@code newPocId} may be null (clear): the Project Manager's Clear button (Story 2) and, later, the automatic clears
 * (Story 3). A real change also publishes a {@link PocChanged} event inside the transaction; PocNotifier sends the in-app
 * notices after the commit.
 */
@Component
public class PocWriter {

    public static final String AUDIT_ENTITY = "PROJECT";
    public static final String AUDIT_ACTION = "STATUS_REPORT_POC_CHANGED";

    private final ProjectRepository projectRepository;
    private final AppUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final BusinessClock clock;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;

    public PocWriter(ProjectRepository projectRepository,
                     AppUserRepository userRepository,
                     AuditLogRepository auditLogRepository,
                     BusinessClock clock,
                     ObjectMapper objectMapper,
                     ApplicationEventPublisher events) {
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.events = events;
    }

    /** The project's current POC as the API shows it. */
    @Transactional(readOnly = true)
    public StatusReportPocDto stateOf(Project project) {
        Long pocId = project.getStatusReportPocId();
        Integer version = project.getStatusReportPocVersion();
        return new StatusReportPocDto(pocId, nameOf(pocId), version == null ? 0 : version, project.getStatus().name(),
                project.getCode(), project.getName());
    }

    /**
     * Sets (or clears, when {@code newPocId} is null) the POC, but only if the project's POC version is still
     * {@code expectedVersion}. Returns the resulting state.
     * <ul>
     *   <li>Same POC as now: a no-op — nothing written, no audit row, no version bump — even if the version is stale.</li>
     *   <li>Version no longer current: {@link PocRejection#conflict} (409) carrying the current POC; nothing written.</li>
     *   <li>Otherwise: one UPDATE (set + version+1) and one audit row, atomically.</li>
     * </ul>
     *
     * @param actor  who did it; null means the system (an automatic clear)
     * @param reason why; MANUAL for the Project Manager's own change
     */
    @Transactional
    public StatusReportPocDto change(Long projectId, int expectedVersion, Long newPocId, AppUser actor, PocChangeReason reason) {
        Project before = loadProject(projectId);
        Long oldPocId = before.getStatusReportPocId();
        if (Objects.equals(oldPocId, newPocId)) {
            return stateOf(before);
        }
        String oldName = nameOf(oldPocId);
        String newName = nameOf(newPocId);
        // Everything the notice needs is read BEFORE the update: the UPDATE clears the persistence context, which leaves
        // `before` detached.
        String code = before.getCode();
        String projectName = before.getName();
        Long pmId = pmIdOf(before);

        int updated = newPocId == null
                ? projectRepository.compareAndClearStatusReportPoc(projectId, expectedVersion)
                : projectRepository.compareAndSetStatusReportPoc(projectId, newPocId, expectedVersion);
        if (updated == 0) {
            throw PocRejection.conflict(stateOf(loadProject(projectId)));
        }

        recordChange(projectId, code, projectName, pmId, oldPocId, oldName, newPocId, newName, expectedVersion, actor, reason);
        return stateOf(loadProject(projectId));
    }

    /**
     * Story 3's automatic clear: removes {@code expectedPocId} from the project, but only if they are STILL its POC, using
     * the same compare-and-increment UPDATE as every other change. Joins the caller's transaction (it is called from the very
     * transaction that made the POC invalid, so the clear, its audit row and the notices stand or fall with that change).
     *
     * <p>Returns true only when THIS call cleared it. False means there was nothing for it to do — the POC is already someone
     * else or already empty — or it lost a race with another writer (the version moved between the read and the UPDATE). In
     * both cases nothing was written: no audit row, no event, so a lost race never produces a duplicate audit entry. The
     * caller re-reads and decides again.
     *
     * @param actor who triggered it (the Admin who removed an allocation); null = the system
     */
    @Transactional
    public boolean clearIfStillPoc(Long projectId, Long expectedPocId, AppUser actor, PocChangeReason reason) {
        Project before = loadProject(projectId);
        Long oldPocId = before.getStatusReportPocId();
        if (oldPocId == null || !oldPocId.equals(expectedPocId)) {
            return false;
        }
        Integer versionOrNull = before.getStatusReportPocVersion();
        int version = versionOrNull == null ? 0 : versionOrNull;
        String oldName = nameOf(oldPocId);
        String code = before.getCode();
        String projectName = before.getName();
        Long pmId = pmIdOf(before);

        if (projectRepository.compareAndClearStatusReportPoc(projectId, version) == 0) {
            return false;
        }
        recordChange(projectId, code, projectName, pmId, oldPocId, oldName, null, null, version, actor, reason);
        return true;
    }

    /** The audit row and the event for a change whose UPDATE has just matched: both or (on any failure) neither. */
    private void recordChange(Long projectId, String code, String projectName, Long pmId,
                              Long oldPocId, String oldName, Long newPocId, String newName,
                              int versionBefore, AppUser actor, PocChangeReason reason) {
        writeAudit(projectId, actor,
                snapshot(oldPocId, oldName, versionBefore, null),
                snapshot(newPocId, newName, versionBefore + 1, reason));
        // Only now: the update matched and the audit row is written. Delivered after the commit (PocNotifier), so a
        // rollback of anything above, or of the caller's transaction, sends nothing.
        events.publishEvent(new PocChanged(projectId, code, projectName, oldPocId, newPocId,
                actor == null ? null : actor.getId(), actor == null ? null : actor.getFullName(),
                reason, pmId, oldName));
    }

    private static Long pmIdOf(Project project) {
        return project.getPm() == null ? null : project.getPm().getId();
    }

    private Project loadProject(Long projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
    }

    private String nameOf(Long userId) {
        return userId == null ? null : userRepository.findById(userId).map(AppUser::getFullName).orElse(null);
    }

    /** before_value / after_value shape: the POC id and name at that moment, the version, and (after only) why. */
    private Map<String, Object> snapshot(Long pocId, String pocName, int version, PocChangeReason reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("statusReportPocId", pocId);
        m.put("statusReportPocName", pocName);
        m.put("version", version);
        if (reason != null) {
            m.put("reason", reason.name());
        }
        return m;
    }

    private void writeAudit(Long projectId, AppUser actor, Map<String, Object> before, Map<String, Object> after) {
        AuditLog log = new AuditLog();
        log.setEntityType(AUDIT_ENTITY);
        log.setEntityId(projectId);
        log.setAction(AUDIT_ACTION);
        log.setActor(actor);
        log.setBeforeValue(objectMapper.writeValueAsString(before));
        log.setAfterValue(objectMapper.writeValueAsString(after));
        log.setOccurredAt(OffsetDateTime.ofInstant(clock.instant(), clock.zone()));
        auditLogRepository.save(log);
    }
}
