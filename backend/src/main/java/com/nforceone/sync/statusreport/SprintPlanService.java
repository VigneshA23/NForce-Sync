package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.statusreport.daily.DailyReportDtos;
import com.nforceone.sync.statusreport.daily.DailyReportRules;
import com.nforceone.sync.statusreport.daily.DailyReportValidator;
import com.nforceone.sync.statusreport.dto.SprintPlanDto;
import com.nforceone.sync.statusreport.dto.SprintRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A project's sprint plan, set up by its Project Manager (the same person who sets the project's Status Report POC, on the same
 * settings page). The dates the plan holds fill in on a Status Report when the POC types a planned sprint number.
 *
 * <p><b>Who</b>: only the project's own PM ({@link StatusReportPocPolicy#requireManagerOf}: ACTIVE, role PM, {@code project.pm_id} is
 * them); everybody else, an Admin and a Super Admin included, gets the same 403 as for an unknown project. Checked FIRST, before the
 * body is looked at.
 *
 * <p><b>Order of answers on a save</b>: 403 (not the PM), 400 (no body), 422 closed project, 422 a rule below, then the write.
 * <b>Rules</b> (the messages follow the NForce status-app's plan, plus the overlap rule): the number is a whole number 1 to 999; both
 * dates are real dates; the end is not before the start; at most {@link DailyReportValidator#MAX_SPRINT_DAYS} days (both days counted);
 * the start is not before the project's start; no other sprint of the project overlaps these dates. Saving a number that already
 * exists changes that sprint (last write wins); removing a number the plan does not have is a 404. Every change writes an audit row.
 * A closed project's plan is read-only.
 */
@Service
@Transactional
public class SprintPlanService {

    public static final String BAD_NUMBER = "SPRINT_NUMBER_INVALID";
    public static final String BAD_DATES = "SPRINT_DATES_INVALID";
    public static final String END_BEFORE_START = "SPRINT_END_BEFORE_START";
    public static final String TOO_LONG = "SPRINT_TOO_LONG";
    public static final String BEFORE_PROJECT = "SPRINT_BEFORE_PROJECT";
    public static final String OVERLAP = "SPRINT_OVERLAP";

    public static final String AUDIT_ENTITY = "PROJECT";
    public static final String AUDIT_SET = "PROJECT_SPRINT_SET";
    public static final String AUDIT_REMOVED = "PROJECT_SPRINT_REMOVED";

    private final StatusReportPocPolicy policy;
    private final SprintPlanStore store;
    private final AuditLogRepository auditLogRepository;
    private final BusinessClock clock;
    private final ObjectMapper objectMapper;

    public SprintPlanService(StatusReportPocPolicy policy, SprintPlanStore store, AuditLogRepository auditLogRepository,
                             BusinessClock clock, ObjectMapper objectMapper) {
        this.policy = policy;
        this.store = store;
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public SprintPlanDto get(String actorEmail, Long projectId) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);
        store.requireSchema();
        return dto(project);
    }

    public SprintPlanDto save(String actorEmail, Long projectId, Integer number, SprintRequest request) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);      // 403 first: nothing below says anything to a non-PM
        store.requireSchema();
        if (request == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A request body with the sprint start and end is required");
        requireOpen(project);

        if (number == null || number < 1 || number > 999) {
            throw PocRejection.unprocessable(BAD_NUMBER, "Sprint number must be a whole number from 1 to 999");
        }
        LocalDate start = DailyReportValidator.parseDate(request.startDate());
        LocalDate end = DailyReportValidator.parseDate(request.endDate());
        if (start == null || end == null) {
            throw PocRejection.unprocessable(BAD_DATES, "Sprint start and end must be valid dates");
        }
        if (end.isBefore(start)) {
            throw PocRejection.unprocessable(END_BEFORE_START, "Sprint end cannot be before the sprint start");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > DailyReportValidator.MAX_SPRINT_DAYS) {
            throw PocRejection.unprocessable(TOO_LONG, "A sprint cannot be longer than " + DailyReportValidator.MAX_SPRINT_DAYS + " days");
        }
        if (project.getStartDate() != null && start.isBefore(project.getStartDate())) {
            throw PocRejection.unprocessable(BEFORE_PROJECT,
                    "Sprint " + number + " cannot start (" + DailyReportRules.dmy(start) + ") before the project starts (" + DailyReportRules.dmy(project.getStartDate()) + ").");
        }

        List<DailyReportDtos.Sprint> before = store.list(projectId);
        for (DailyReportDtos.Sprint other : before) {
            if (other.number() != number && !start.isAfter(other.endDate()) && !other.startDate().isAfter(end)) {
                throw PocRejection.unprocessable(OVERLAP, "Sprint " + number + " (" + DailyReportRules.dmy(start) + " to " + DailyReportRules.dmy(end) + ") overlaps sprint " + other.number()
                        + " (" + DailyReportRules.dmy(other.startDate()) + " to " + DailyReportRules.dmy(other.endDate()) + "). Change the dates, or remove that sprint first.");
            }
        }

        DailyReportDtos.Sprint existing = before.stream().filter(s -> s.number() == number).findFirst().orElse(null);
        store.upsert(projectId, number, start, end, actor.getId());
        writeAudit(projectId, actor, AUDIT_SET, existing, new DailyReportDtos.Sprint(number, start, end));
        return dto(project);
    }

    public SprintPlanDto remove(String actorEmail, Long projectId, Integer number) {
        AppUser actor = policy.requireActor(actorEmail);
        Project project = policy.requireManagerOf(actor, projectId);
        store.requireSchema();
        requireOpen(project);
        DailyReportDtos.Sprint existing = number == null ? null : store.list(projectId).stream().filter(s -> s.number() == number).findFirst().orElse(null);
        if (existing == null || !store.remove(projectId, number)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sprint not found");
        }
        writeAudit(projectId, actor, AUDIT_REMOVED, existing, null);
        return dto(project);
    }

    /* ------------------------------------------------------------------------------------------------------ helpers */

    private SprintPlanDto dto(Project project) {
        return new SprintPlanDto(project.getId(), project.getCode(), project.getName(), project.getStatus() == null ? null : project.getStatus().name(),
                isClosed(project), project.getStartDate(), store.list(project.getId()));
    }

    private static boolean isClosed(Project project) {
        return project.getStatus() == Project.Status.COMPLETED || project.getStatus() == Project.Status.INACTIVE;
    }

    private static void requireOpen(Project project) {
        if (isClosed(project)) {
            throw PocRejection.unprocessable(PocRejection.PROJECT_CLOSED, "This project is closed; its sprint plan can no longer be changed");
        }
    }

    private void writeAudit(Long projectId, AppUser actor, String action, DailyReportDtos.Sprint before, DailyReportDtos.Sprint after) {
        AuditLog log = new AuditLog();
        log.setEntityType(AUDIT_ENTITY);
        log.setEntityId(projectId);
        log.setAction(action);
        log.setActor(actor);
        log.setBeforeValue(before == null ? null : objectMapper.writeValueAsString(snapshot(before)));
        log.setAfterValue(after == null ? null : objectMapper.writeValueAsString(snapshot(after)));
        log.setOccurredAt(OffsetDateTime.ofInstant(clock.instant(), clock.zone()));
        auditLogRepository.save(log);
    }

    private static Map<String, Object> snapshot(DailyReportDtos.Sprint s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sprintNumber", s.number());
        m.put("startDate", s.startDate().toString());
        m.put("endDate", s.endDate().toString());
        return m;
    }
}
