package com.nforceone.sync.eod;

import com.nforceone.sync.approval.ApprovalAction;
import com.nforceone.sync.approval.ApprovalActionRepository;
import com.nforceone.sync.approval2.ApprovalPieceRouter;
import com.nforceone.sync.approval2.ApprovalPieceSpec;
import com.nforceone.sync.approval2.EodProjectApproval;
import com.nforceone.sync.approval2.EodProjectApprovalRepository;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.businessrules.BusinessRuleConfig;
import com.nforceone.sync.businessrules.BusinessRuleConfigRepository;
import com.nforceone.sync.businessrules.ShiftDefinition;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.businessrules.ShiftSchedule;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.eod.dto.TimeAdjustmentContextDto;
import com.nforceone.sync.eod.dto.BlockedTaskDto;
import com.nforceone.sync.eod.dto.EodDayDefaultsDto;
import com.nforceone.sync.eod.dto.EodEntryDto;
import com.nforceone.sync.eod.dto.SaveEodRequest;
import com.nforceone.sync.eod.dto.SaveEodTaskRequest;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.project.TaskCategory;
import com.nforceone.sync.project.TaskCategoryRepository;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Transactional
public class EodService {

    /** Renamed from "Leave / Holiday" in V35 — Holiday is a day type now, not a category. */
    private static final String LEAVE = "Leave";

    /** business_rule_config is a singleton row; same id BusinessRuleService uses as CONFIG_ID. */
    private static final long BUSINESS_RULE_CONFIG_ID = 1L;

    /** Only used if the config row is somehow absent — the seeded value is 8. */
    private static final BigDecimal FALLBACK_HOURS_PER_DAY = BigDecimal.valueOf(8);

    /**
     * Hard ceiling on hours logged for one day. Not the expected-hours reference — going over
     * THAT is overtime and permitted. This catches data-entry mistakes: a day contains only 24
     * hours. The floor for a WORKING_DAY/half-leave day is dailyHoursCap()/halfDayHoursCap() —
     * the Super Admin's configured Standard Working Hours — enforced in validateLoggedDay below.
     */
    private static final BigDecimal MAX_HOURS_PER_DAY = BigDecimal.valueOf(24);

    /**
     * A half-day leave still requires the worked half to be logged. The floor is half of the
     * Super Admin's configured Standard Working Hours — same source of truth as the full-day
     * reference below — so a change there is picked up here automatically, no code change needed.
     */
    private static final java.util.Set<EodEntry.DayType> HALF_LEAVE_TYPES = java.util.Set.of(
            EodEntry.DayType.FIRST_HALF_LEAVE, EodEntry.DayType.SECOND_HALF_LEAVE);

    /** Only used if the config row is somehow absent — fails closed rather than allowing
     *  unlimited adjustments, matching what getTimeAdjustmentContext already displays. */
    private static final int FALLBACK_ADJUSTMENT_ALLOWANCE = 0;

    /** Per-use duration rules for a time adjustment. Distinct from the monthly allowance. */
    private static final int ADJUSTMENT_STEP_MINUTES = 15;
    private static final int MAX_ADJUSTMENT_MINUTES = 120;

    private static final java.util.Set<EodEntry.Status> NEEDS_COMMENT = java.util.Set.of(
            EodEntry.Status.REJECTED);

    private final EodEntryRepository      entryRepository;
    private final EodTaskRepository       taskRepository;
    private final AppUserRepository       userRepository;
    private final ProjectRepository       projectRepository;
    private final TaskCategoryRepository  categoryRepository;
    private final ApprovalActionRepository actionRepository;
    private final BusinessRuleConfigRepository configRepository;
    private final ShiftDefinitionRepository shiftRepository;
    private final com.nforceone.sync.businessrules.HolidayRepository holidayRepository;
    private final EodAttachmentService attachmentService;
    private final com.nforceone.sync.notification.NotificationService notificationService;
    private final ApprovalPieceRouter approvalPieceRouter;
    private final EodProjectApprovalRepository projectApprovalRepository;
    private final EodAccessPolicy accessPolicy;
    private final LeadAccessService leadAccess;
    private final com.nforceone.sync.project.AllocationRepository allocationRepository;
    private final AuditLogRepository auditLogRepository;
    private final EodLogLineRepository logLineRepository;
    private final BenchModePolicy benchModePolicy;
    private final BusinessClock businessClock;

    /** Uses the default business zone. Kept so unit tests that build the service by hand need no clock. */
    public EodService(EodEntryRepository entryRepository,
                      EodTaskRepository taskRepository,
                      AppUserRepository userRepository,
                      ProjectRepository projectRepository,
                      TaskCategoryRepository categoryRepository,
                      ApprovalActionRepository actionRepository,
                      BusinessRuleConfigRepository configRepository,
                      ShiftDefinitionRepository shiftRepository,
                      com.nforceone.sync.businessrules.HolidayRepository holidayRepository,
                      EodAttachmentService attachmentService,
                      com.nforceone.sync.notification.NotificationService notificationService,
                      ApprovalPieceRouter approvalPieceRouter,
                      EodProjectApprovalRepository projectApprovalRepository,
                      EodAccessPolicy accessPolicy,
                      LeadAccessService leadAccess,
                      com.nforceone.sync.project.AllocationRepository allocationRepository,
                      AuditLogRepository auditLogRepository,
                      EodLogLineRepository logLineRepository,
                      BenchModePolicy benchModePolicy) {
        this(entryRepository, taskRepository, userRepository, projectRepository, categoryRepository,
                actionRepository, configRepository, shiftRepository, holidayRepository, attachmentService,
                notificationService, approvalPieceRouter, projectApprovalRepository, accessPolicy, leadAccess,
                allocationRepository, auditLogRepository, logLineRepository, benchModePolicy,
                new BusinessClock(BusinessClock.DEFAULT_ZONE));
    }

    @Autowired
    public EodService(EodEntryRepository entryRepository,
                      EodTaskRepository taskRepository,
                      AppUserRepository userRepository,
                      ProjectRepository projectRepository,
                      TaskCategoryRepository categoryRepository,
                      ApprovalActionRepository actionRepository,
                      BusinessRuleConfigRepository configRepository,
                      ShiftDefinitionRepository shiftRepository,
                      com.nforceone.sync.businessrules.HolidayRepository holidayRepository,
                      EodAttachmentService attachmentService,
                      com.nforceone.sync.notification.NotificationService notificationService,
                      ApprovalPieceRouter approvalPieceRouter,
                      EodProjectApprovalRepository projectApprovalRepository,
                      EodAccessPolicy accessPolicy,
                      LeadAccessService leadAccess,
                      com.nforceone.sync.project.AllocationRepository allocationRepository,
                      AuditLogRepository auditLogRepository,
                      EodLogLineRepository logLineRepository,
                      BenchModePolicy benchModePolicy,
                      BusinessClock businessClock) {
        this.businessClock     = businessClock;
        this.benchModePolicy   = benchModePolicy;
        this.entryRepository   = entryRepository;
        this.taskRepository    = taskRepository;
        this.userRepository    = userRepository;
        this.projectRepository = projectRepository;
        this.categoryRepository = categoryRepository;
        this.actionRepository  = actionRepository;
        this.configRepository  = configRepository;
        this.shiftRepository   = shiftRepository;
        this.holidayRepository = holidayRepository;
        this.attachmentService = attachmentService;
        this.notificationService = notificationService;
        this.approvalPieceRouter = approvalPieceRouter;
        this.projectApprovalRepository = projectApprovalRepository;
        this.accessPolicy = accessPolicy;
        this.leadAccess = leadAccess;
        this.allocationRepository = allocationRepository;
        this.auditLogRepository = auditLogRepository;
        this.logLineRepository = logLineRepository;
    }

    /** "Future" is judged against the business date, not the JVM's — a UTC host is a day behind IST until 05:30. */
    void requireNotFutureDate(LocalDate entryDate) {
        if (entryDate.isAfter(businessClock.today())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Cannot log an EOD entry for a future date");
        }
    }

    public EodEntryDto saveDraft(SaveEodRequest request, String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);

        requireNotFutureDate(request.entryDate());

        EodEntry entry = entryRepository
                .findByEmployeeIdAndEntryDate(employee.getId(), request.entryDate())
                .orElse(null);

        OffsetDateTime now = OffsetDateTime.now();

        if (entry == null) {
            entry = new EodEntry();
            entry.setEmployee(employee);
            entry.setEntryDate(request.entryDate());
            entry.setStatus(EodEntry.Status.DRAFT);
            entry.setCreatedAt(now);
            // entryForm is decided at draft creation and never changes.
            // Validate that the requested form matches what the server would assign.
            if (request.entryForm() != null) {
                validateFormAssignment(request.entryForm(), employee, request.entryDate());
                entry.setEntryForm(request.entryForm());
            } else if (employee.getRole() == AppUser.Role.EMPLOYEE) {
                // Older clients send no entryForm and get the PROJECT_GROUPED default. An EMPLOYEE on the
                // bench must not slip through that way, so the default is validated like an explicit one.
                validateFormAssignment(EodEntry.EntryForm.PROJECT_GROUPED, employee, request.entryDate());
            }
            // Frozen with entryForm: judged on the ENTRY DATE, never recomputed (see BenchModePolicy).
            entry.setBenchMode(benchModePolicy.isBenchMode(employee, request.entryDate()));
        } else {
            if (!entry.isEditable()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Entry in status " + entry.getStatus() + " cannot be edited");
            }
            // Re-open as DRAFT when coming from REJECTED
            entry.setStatus(EodEntry.Status.DRAFT);
        }

        // PLAIN_LOG draft: persist log lines (V110+) or legacy summary/hours, skip task processing.
        if (entry.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG) {
            EodEntry.DayType plainDayType = resolveDayType(request.dayType(), request.entryDate());
            // Same rule as the task form: a time adjustment is a shift on a full Working day, so switching day
            // type must not leave a stale one behind. Validated (type, 15-minute steps up to 2 h, shift, monthly pool) on submit.
            boolean plainAdjustmentAllowed = plainDayType == EodEntry.DayType.WORKING_DAY;
            if (plainAdjustmentAllowed) rejectOffStepAdjustment(entry, request.timeAdjustmentType(), request.timeAdjustmentMinutes());
            entry.setTimeAdjustmentType(plainAdjustmentAllowed ? request.timeAdjustmentType() : null);
            entry.setTimeAdjustmentMinutes(plainAdjustmentAllowed ? request.timeAdjustmentMinutes() : null);
            boolean plainIsWeekend = plainDayType == EodEntry.DayType.WEEKEND;
            boolean plainContentSent = request.logLines() != null
                    ? !request.logLines().isEmpty()
                    : request.logTotalHours() != null && request.logTotalHours().signum() > 0;
            // Null (older client) is inferred from whether any content was sent.
            boolean weekendWorked = plainIsWeekend
                    && (request.weekendWorked() != null ? request.weekendWorked() : plainContentSent);
            // A no-work weekend carries no log lines at all, whatever the client sent.
            List<com.nforceone.sync.eod.dto.SaveEodLogLineRequest> plainLines =
                    (plainIsWeekend && !weekendWorked) ? List.of() : request.logLines();
            entry.setWeekendWorked(weekendWorked);
            boolean hasLines = plainLines != null;
            if (hasLines) {
                // V110+ path: server computes logTotalHours from line sum.
                BigDecimal total = plainLines.stream()
                        .map(l -> l.hours() != null ? l.hours() : BigDecimal.ZERO)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                entry.setLogTotalHours(total);
                entry.setLogSummary(null);
            } else {
                // Legacy path: client supplies logSummary + logTotalHours.
                if (request.logSummary() != null) entry.setLogSummary(request.logSummary());
                if (request.logTotalHours() != null) entry.setLogTotalHours(request.logTotalHours());
            }
            if (request.logNotes() != null) entry.setLogNotes(request.logNotes());

            // Store dayType, workLocation, nextDayPlan, remarks for PLAIN_LOG (same columns as
            // the employee form — saveDraft previously left them null; now they are carried through).
            entry.setDayType(plainDayType);
            boolean plainNonWork = plainDayType == EodEntry.DayType.LEAVE
                    || plainDayType == EodEntry.DayType.FIRST_HALF_LEAVE
                    || plainDayType == EodEntry.DayType.SECOND_HALF_LEAVE
                    || plainDayType == EodEntry.DayType.HOLIDAY;
            entry.setWorkLocation((plainNonWork || plainIsWeekend) ? null : request.workLocation());
            entry.setNextDayPlan(request.nextDayPlan());
            entry.setRemarks(request.remarks());

            entry.setUpdatedAt(now);

            EodEntry savedPlain;
            try {
                savedPlain = entryRepository.save(entry);
            } catch (DataIntegrityViolationException ex) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "An entry for this date was just created — reload and try again");
            }

            // V110+: save the lines. A line the client sends back WITH its id is updated in place — the same row, so a
            // blocker thread, read state and Acknowledge/Resolve markers on it survive a rejected entry being saved
            // again (the old delete-and-recreate would have orphaned or blocked on them). A row with no id is new;
            // a saved row that is not sent back is removed — unless someone has already replied on its blocker.
            if (hasLines) {
                List<EodLogLine> existingLines = logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(savedPlain.getId());
                java.util.Map<Long, EodLogLine> existingById = new java.util.HashMap<>();
                existingLines.forEach(l -> existingById.put(l.getId(), l));
                java.util.Set<Long> keptIds = new java.util.HashSet<>();
                int order = 0;
                for (com.nforceone.sync.eod.dto.SaveEodLogLineRequest lineReq : plainLines) {
                    Long requestedId = lineReq.id();
                    EodLogLine line = requestedId != null && existingById.containsKey(requestedId) && !keptIds.contains(requestedId)
                            ? existingById.get(requestedId) : new EodLogLine();
                    if (line.getId() != null) keptIds.add(line.getId());
                    line.setEntry(savedPlain);
                    com.nforceone.sync.project.TaskCategory category = categoryRepository.findById(lineReq.categoryId())
                            .orElseThrow(() -> new ResponseStatusException(
                                    HttpStatus.NOT_FOUND, "Task category not found: " + lineReq.categoryId()));
                    // BENCH for a bench-mode entry (frozen at creation), MANAGEMENT for everyone else.
                    String scopeError = BenchModePolicy.scopeMismatch(category, Boolean.TRUE.equals(savedPlain.getBenchMode()));
                    if (scopeError != null) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, scopeError);
                    }
                    if (!Boolean.TRUE.equals(category.getActive())) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "Category \"" + category.getName() + "\" is inactive");
                    }
                    line.setCategory(category);
                    line.setHours(lineReq.hours());
                    // A draft may have no description yet (null/blank is stored as ""); submit rejects it.
                    line.setDescription(lineReq.description() == null ? "" : lineReq.description().strip());
                    line.setSortOrder(lineReq.sortOrder() != null ? lineReq.sortOrder() : order);
                    // Status and blocker reason. A draft may leave the status empty (submit requires it). The reason
                    // is kept only while the line is Blocked. A line that BECOMES Blocked is a fresh blocker, so any
                    // Acknowledge/Resolve left from an earlier round is cleared; its replies stay.
                    EodTask.TaskStatus previousStatus = line.getTaskStatus();
                    EodTask.TaskStatus newStatus = lineReq.taskStatus();
                    boolean blocked = newStatus == EodTask.TaskStatus.BLOCKED;
                    line.setTaskStatus(newStatus);
                    String reason = lineReq.blockerReason() == null ? "" : lineReq.blockerReason().strip();
                    line.setBlockerReason(blocked && !reason.isEmpty() ? reason : null);
                    if (blocked && previousStatus != EodTask.TaskStatus.BLOCKED) {
                        line.setAcknowledgedAt(null);
                        line.setAcknowledgedBy(null);
                        line.setResolvedAt(null);
                        line.setResolvedBy(null);
                    }
                    logLineRepository.save(line);
                    order++;
                }
                for (EodLogLine old : existingLines) {
                    if (keptIds.contains(old.getId())) continue;
                    if (logLineRepository.hasBlockerReplies(old.getId())) {
                        throw new BlockerLineLockedException(old.getId(), old.getSortOrder() + 1);
                    }
                    logLineRepository.delete(old);
                }
            }

            List<com.nforceone.sync.eod.dto.EodLogLineDto> logLines =
                    logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(savedPlain.getId())
                            .stream().map(com.nforceone.sync.eod.dto.EodLogLineDto::from).toList();
            EodAttachmentService.AttachmentsByScope attachments =
                    attachmentService.loadForEntries(List.of(savedPlain.getId()));
            return EodEntryDto.from(savedPlain, null, null,
                    attachments.entryLevelByEntryId().getOrDefault(savedPlain.getId(), List.of()),
                    java.util.Map.of(), logLines);
        }

        EodEntry.DayType dayType = resolveDayType(request.dayType(), request.entryDate());
        entry.setDayType(dayType);

        boolean isHoliday = dayType == EodEntry.DayType.HOLIDAY;
        boolean isWeekend = dayType == EodEntry.DayType.WEEKEND;
        // Weekend only: did the employee work? Null (older client) is inferred from whether any
        // task was sent. A no-work weekend never stores task rows, whatever the client sent.
        boolean weekendWorked = isWeekend
                && (request.weekendWorked() != null
                        ? request.weekendWorked()
                        : request.tasks() != null && !request.tasks().isEmpty());
        entry.setWeekendWorked(weekendWorked);

        // A holiday has nothing to log, so it carries no work location and no task rows. A
        // weekend carries no work location either — any tasks on it are optional overtime, not a
        // normal shift with a location to record — but unlike a holiday it may still carry task
        // rows (below). Forced here rather than trusted from the request: this is the only path
        // rows reach the database, so a direct API call cannot smuggle them in.
        entry.setWorkLocation((isHoliday || isWeekend) ? null : request.workLocation());
        entry.setNextDayPlan(request.nextDayPlan());
        entry.setRemarks(request.remarks());
        entry.setUpdatedAt(now);

        // A time adjustment is a shift on a working day, so switching day type must not leave a
        // stale one behind. Cleared unconditionally for LEAVE and HOLIDAY.
        boolean adjustmentAllowed = dayType == EodEntry.DayType.WORKING_DAY;
        if (adjustmentAllowed) rejectOffStepAdjustment(entry, request.timeAdjustmentType(), request.timeAdjustmentMinutes());
        entry.setTimeAdjustmentType(adjustmentAllowed ? request.timeAdjustmentType() : null);
        entry.setTimeAdjustmentMinutes(adjustmentAllowed ? request.timeAdjustmentMinutes() : null);

        // Replace tasks. Every existing eod_task row is destroyed and recreated here
        // (orphanRemoval), so a task-level attachment cannot keep pointing at an eod_task.id
        // across saves — reassignForSave below re-points it right after save().
        entry.getTasks().clear();
        if (!isHoliday && !(isWeekend && !weekendWorked) && request.tasks() != null) {
            for (SaveEodTaskRequest taskReq : request.tasks()) {
                entry.getTasks().add(buildTask(taskReq, entry));
            }
        }

        EodEntry saved;
        try {
            saved = entryRepository.save(entry);
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent saves for a brand-new day can both see entry == null above and
            // both try to insert; the DB's (employee_id, entry_date) unique constraint catches
            // the loser here rather than letting it surface as a raw 500.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "An entry for this date was just created — reload and try again");
        }

        // IMPORTANT: re-read the tasks from `saved`, NOT from the pre-save objects built above.
        // entry already had an id (an existing DRAFT/REJECTED entry being edited), so
        // JpaRepository.save() takes the merge() path, not persist() — merge() copies state onto
        // a separately managed entity graph and returns THAT, leaving the original `entry`/task
        // objects transient. Handing those transient objects to EodAttachment.setTask() below
        // would throw TransientPropertyValueException ("references an unsaved transient
        // instance"). saved.getTasks() (ordered by id ASC, matching insertion order, which
        // matches request.tasks() order) is the actual managed, id-populated graph.
        List<EodTask> newTasks = saved.getTasks();
        List<List<Long>> perTaskAttachmentIds = request.tasks() == null ? List.of()
                : request.tasks().stream().map(SaveEodTaskRequest::attachmentIds).toList();
        attachmentService.reassignForSave(saved.getId(), request.attachmentIds(), perTaskAttachmentIds, newTasks);

        EodAttachmentService.AttachmentsByScope attachments =
                attachmentService.loadForEntries(List.of(saved.getId()));
        return EodEntryDto.from(saved, null, null,
                attachments.entryLevelByEntryId().getOrDefault(saved.getId(), List.of()),
                attachments.byTaskId());
    }

    /**
     * Records the day as a holiday without Save Draft or Submit. The entry is written straight to
     * APPROVED with no approval pieces, no submittedAt and no manager snapshot, so it never reaches an
     * approver's inbox, never raises a notification and is never "owed" by the reminder or Missing EOD
     * logic. Hours stay zero, so it can never count as productive time.
     *
     * <p>Idempotent: an entry already recorded as a holiday is returned untouched. An editable draft /
     * rejected entry for the date is converted (its rows, log lines and attachments are removed — a
     * holiday carries none). An entry that is already in the approval workflow is left alone (409).
     */
    public EodEntryDto markHoliday(com.nforceone.sync.eod.dto.MarkHolidayRequest request, String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);
        LocalDate date = request.entryDate();
        requireNotFutureDate(date);
        // Rejects HOLIDAY on a locked weekend date, the same rule saveDraft applies.
        resolveDayType(EodEntry.DayType.HOLIDAY, date);

        EodEntry entry = entryRepository.findByEmployeeIdAndEntryDate(employee.getId(), date).orElse(null);
        OffsetDateTime now = OffsetDateTime.now();

        if (entry != null) {
            if (isAutoHoliday(entry)) return holidayDto(entry);
            if (!entry.isEditable()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Entry in status " + entry.getStatus() + " cannot be changed to a holiday");
            }
            for (EodLogLine line : logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(entry.getId())) {
                if (logLineRepository.hasBlockerReplies(line.getId())) {
                    throw new BlockerLineLockedException(line.getId(), line.getSortOrder() + 1);
                }
            }
            logLineRepository.deleteByEntryId(entry.getId());
            attachmentService.deleteAllForEntry(entry.getId());
            entry.getTasks().clear();
            // A rejected cycle's pieces are history, not a live approval.
            List<EodProjectApproval> stale = projectApprovalRepository.findByEodEntryId(entry.getId());
            stale.forEach(p -> p.setSupersededAt(now));
            projectApprovalRepository.saveAll(stale);
        } else {
            entry = new EodEntry();
            entry.setEmployee(employee);
            entry.setEntryDate(date);
            entry.setCreatedAt(now);
            EodEntry.EntryForm requestedForm = request.entryForm();
            if (requestedForm != null) {
                validateFormAssignment(requestedForm, employee, date);
                entry.setEntryForm(requestedForm);
            } else if (employee.getRole() == AppUser.Role.EMPLOYEE) {
                validateFormAssignment(EodEntry.EntryForm.PROJECT_GROUPED, employee, date);
            }
            entry.setBenchMode(benchModePolicy.isBenchMode(employee, date));
        }

        entry.setDayType(EodEntry.DayType.HOLIDAY);
        entry.setStatus(EodEntry.Status.APPROVED);
        entry.setWorkLocation(null);
        entry.setNextDayPlan(null);
        entry.setRemarks(null);
        entry.setTimeAdjustmentType(null);
        entry.setTimeAdjustmentMinutes(null);
        entry.setWeekendWorked(Boolean.FALSE);
        entry.setIsOvertime(Boolean.FALSE);
        entry.setOvertimeHours(null);
        entry.setLogSummary(null);
        entry.setLogTotalHours(null);
        entry.setLogNotes(null);
        entry.setSubmittedAt(null);
        entry.setManagerId(null);
        entry.setUpdatedAt(now);

        EodEntry saved;
        try {
            saved = entryRepository.saveAndFlush(entry);
        } catch (DataIntegrityViolationException ex) {
            // A concurrent first visit created it between our read and insert — that is the result we wanted.
            EodEntry existing = entryRepository.findByEmployeeIdAndEntryDate(employee.getId(), date)
                    .filter(this::isAutoHoliday)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "An entry for this date was just created — reload and try again"));
            return holidayDto(existing);
        }
        writeAuditLog("EOD_ENTRY", saved.getId(), "HOLIDAY_AUTO_RECORDED", employee,
                "{\"date\":\"" + date + "\"}");
        return holidayDto(saved);
    }

    /**
     * Undoes {@link #markHoliday}: the user switched the Day Type away from Holiday. The row is removed
     * outright so nothing holiday-shaped is left behind and the normal flow starts from a clean slate.
     * No entry, or one that is not a holiday, is a no-op; a holiday that already went through the
     * approval workflow (filed before this feature) stays locked, as it always was.
     */
    public void clearHoliday(LocalDate date, String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);
        EodEntry entry = entryRepository.findByEmployeeIdAndEntryDate(employee.getId(), date).orElse(null);
        if (entry == null || entry.getDayType() != EodEntry.DayType.HOLIDAY) return;
        if (!isAutoHoliday(entry)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Entry in status " + entry.getStatus() + " cannot be changed");
        }
        Long id = entry.getId();
        entryRepository.delete(entry);
        entryRepository.flush();
        writeAuditLog("EOD_ENTRY", id, "HOLIDAY_AUTO_CLEARED", employee, "{\"date\":\"" + date + "\"}");
    }

    /** A holiday recorded by {@link #markHoliday}: APPROVED, Holiday, never submitted (so no approval pieces). */
    private boolean isAutoHoliday(EodEntry e) {
        return e.getDayType() == EodEntry.DayType.HOLIDAY
                && e.getStatus() == EodEntry.Status.APPROVED
                && e.getSubmittedAt() == null
                && projectApprovalRepository.findByEodEntryId(e.getId()).isEmpty();
    }

    private EodEntryDto holidayDto(EodEntry e) {
        return e.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG
                ? EodEntryDto.from(e, null, null, List.of(), java.util.Map.of(), List.of())
                : EodEntryDto.from(e, null, null, List.of(), java.util.Map.of());
    }

    public EodEntryDto submit(Long entryId, String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);
        EodEntry entry = requireEntryById(entryId);

        if (!entry.getEmployee().getId().equals(employee.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Cannot submit another employee's EOD entry");
        }
        if (!entry.isEditable()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Entry in status " + entry.getStatus() + " cannot be submitted");
        }
        requireChangedSinceRejection(entry);
        if (entry.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG) {
            // Type, duration, shift length and the shared monthly pool — the same check the task form runs, and
            // first, so the bench target below is computed from an adjustment already known to be sane. The
            // balance deduction needs nothing more: the used-minutes query counts any submitted entry with an
            // adjustment, whatever its form. No overtime for the Daily Log (weekend aside, below).
            validateTimeAdjustment(entry, employee);
            validatePlainLog(entry);
            applyPlainWeekendOvertime(entry);
        } else {
            // A holiday has nothing to log, so every task-level and hours check is skipped
            // outright — not satisfied with empty rows or 0 hours, simply not run.
            if (entry.getDayType() != EodEntry.DayType.HOLIDAY) {
                validateLoggedDay(entry);
            }
            validateTimeAdjustment(entry, employee);
            applyOvertime(entry, employee);
        }

        OffsetDateTime now = OffsetDateTime.now();
        boolean resubmission = entry.getSubmittedAt() != null;      // SYNC-931: a first submit has never been stamped
        entry.setStatus(EodEntry.Status.SUBMITTED);
        entry.setSubmittedAt(now);
        entry.setUpdatedAt(now);
        // Snapshot who manages the employee right now — this locks in who the entry stays
        // visible/actionable to even if the employee is reassigned to a different manager
        // afterward. Set once, on first submission, and never touched again: a resubmit after
        // rejection must stay with whoever owned the original cycle, not re-snapshot to
        // whoever currently manages the employee.
        if (entry.getManagerId() == null) {
            entry.setManagerId(employee.getManager() != null ? employee.getManager().getId() : null);
        }

        EodEntry saved = entryRepository.save(entry);

        // Audit log: EOD submitted. SYNC-931: the project form is audited too (the per-piece ApprovalAction record is the approval
        // history, not the Admin Audit Log), and a submit after a rejection is told apart from a first one.
        if (saved.getEntryForm() != EodEntry.EntryForm.PLAIN_LOG) {
            writeAuditLog(EodContent.AUDIT_ENTITY, saved.getId(), resubmission ? EodAuditPayload.RESUBMITTED : EodAuditPayload.SUBMITTED,
                    employee, EodAuditPayload.of(saved, null, null, null));
        }
        if (saved.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG) {
            writeAuditLog("EOD_ENTRY", saved.getId(), "PLAIN_LOG_SUBMITTED", employee,
                    "{\"date\":\"" + saved.getEntryDate() + "\",\"logTotalHours\":"
                            + saved.getLogTotalHours() + "}");
        }

        // Route and persist per-project approval pieces (Phase 2).
        // On resubmission after rejection, stamp the current-cycle pieces with superseded_at
        // rather than deleting them. Their action records (who acted, when, rejection comment)
        // are preserved as a full audit trail for every past submission cycle.
        // findByEodEntryId returns current-cycle pieces only (superseded_at IS NULL).
        List<EodProjectApproval> existingPieces = projectApprovalRepository.findByEodEntryId(saved.getId());
        // Carry forward any project-level approvals from the previous cycle so that the employee
        // only needs re-approval on the project(s) the reviewer rejected, not all of them.
        Set<Long> preApprovedProjectIds = existingPieces.stream()
                .filter(p -> p.getStatus() == EodProjectApproval.Status.APPROVED && p.getProject() != null)
                .map(p -> p.getProject().getId())
                .collect(Collectors.toSet());
        if (!existingPieces.isEmpty()) {
            OffsetDateTime supersededAt = saved.getSubmittedAt();
            for (EodProjectApproval piece : existingPieces) {
                piece.setSupersededAt(supersededAt);
            }
            projectApprovalRepository.saveAll(existingPieces);
        }
        BusinessRuleConfig config = configRepository.findById(BUSINESS_RULE_CONFIG_ID)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Business rule config missing"));
        List<ApprovalPieceSpec> specs = approvalPieceRouter.route(saved, config);
        OffsetDateTime frozenAt = saved.getSubmittedAt();
        for (ApprovalPieceSpec spec : specs) {
            EodProjectApproval piece = new EodProjectApproval();
            piece.setEodEntry(saved);
            piece.setProject(spec.project());
            piece.setApprover(spec.approver());
            piece.setApproverType(spec.approverType());
            // Reinstate approval for projects the reviewer already signed off on in a prior cycle.
            boolean wasPreApproved = spec.project() != null
                    && preApprovedProjectIds.contains(spec.project().getId());
            EodProjectApproval.Status pieceStatus = wasPreApproved
                    ? EodProjectApproval.Status.APPROVED : spec.status();
            piece.setStatus(pieceStatus);
            piece.setFrozenAt(frozenAt);
            if (pieceStatus == EodProjectApproval.Status.APPROVED) {
                piece.setActedAt(frozenAt);
            }
            piece.setCreatedAt(frozenAt);
            projectApprovalRepository.save(piece);
        }
        // Recalculate entry status — if some pieces carried over as APPROVED and others remain
        // PENDING, the entry should reflect PARTIALLY_APPROVED rather than staying SUBMITTED.
        if (!preApprovedProjectIds.isEmpty()) {
            List<EodProjectApproval> newPieces = projectApprovalRepository.findByEodEntryId(saved.getId());
            boolean allApproved = newPieces.stream().allMatch(p -> p.getStatus() == EodProjectApproval.Status.APPROVED);
            boolean anyApproved = newPieces.stream().anyMatch(p -> p.getStatus() == EodProjectApproval.Status.APPROVED);
            boolean anyPending  = newPieces.stream().anyMatch(p -> p.getStatus() == EodProjectApproval.Status.PENDING);
            if (allApproved) {
                saved.setStatus(EodEntry.Status.APPROVED);
            } else if (anyApproved && anyPending) {
                saved.setStatus(EodEntry.Status.PARTIALLY_APPROVED);
            }
            entryRepository.save(saved);
        }

        // PLAIN_LOG leave: all pieces carry AUTO_APPROVED status immediately — promote entry now.
        // This path is distinct from the preApprovedProjectIds path (that handles resubmissions
        // where project approvals carry over); here it's a brand-new leave submission.
        boolean isPlainLogLeave = false;
        if (saved.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG) {
            List<EodProjectApproval> plainPieces = projectApprovalRepository.findByEodEntryId(saved.getId());
            boolean allApproved = plainPieces.stream()
                    .allMatch(p -> p.getStatus() == EodProjectApproval.Status.APPROVED);
            if (allApproved) {
                isPlainLogLeave = true;
                saved.setStatus(EodEntry.Status.APPROVED);
                entryRepository.save(saved);
            }
        }

        // A no-work weekend (PROJECT_GROUPED; the PLAIN_LOG one is covered above) routes to a single
        // AUTO_APPROVED piece, so promote the entry now — otherwise it would sit SUBMITTED with no
        // approver forever.
        boolean weekendNoWork = saved.getEntryForm() != EodEntry.EntryForm.PLAIN_LOG
                && saved.getDayType() == EodEntry.DayType.WEEKEND
                && saved.getTasks().isEmpty();
        if (weekendNoWork) {
            saved.setStatus(EodEntry.Status.APPROVED);
            entryRepository.save(saved);
            writeAuditLog("EOD_ENTRY", saved.getId(), "WEEKEND_NO_WORK_AUTO_APPROVED", employee,
                    "{\"date\":\"" + saved.getEntryDate() + "\"}");
        }

        // Leave days are already auto-approved — skip all approver notifications.
        // PLAIN_LOG: single notify to frozen RM. PROJECT_GROUPED: one notify per distinct approver.
        if (!isPlainLogLeave && !weekendNoWork) {
            if (saved.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG) {
                if (saved.getManagerId() != null) {
                    notificationService.send(saved.getManagerId(), "EOD_SUBMITTED",
                            "New EOD submission",
                            employee.getFullName() + " submitted their EOD entry for "
                                    + com.nforceone.sync.notification.NotificationDates.format(saved.getEntryDate()) + ".",
                            "/team/approvals?highlight=" + saved.getId());
                }
            } else {
                notifySubmitApprovers(specs, employee, saved);
            }
        }

        EodAttachmentService.AttachmentsByScope attachments =
                attachmentService.loadForEntries(List.of(saved.getId()));
        List<com.nforceone.sync.eod.dto.EodLogLineDto> logLines = saved.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG
                ? logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(saved.getId())
                        .stream().map(com.nforceone.sync.eod.dto.EodLogLineDto::from).toList()
                : List.of();
        return EodEntryDto.from(saved, null, null,
                attachments.entryLevelByEntryId().getOrDefault(saved.getId(), List.of()),
                attachments.byTaskId(), logLines);
    }

    private void notifySubmitApprovers(List<ApprovalPieceSpec> specs, AppUser employee, EodEntry saved) {
        String dateLabel = com.nforceone.sync.notification.NotificationDates.format(saved.getEntryDate());
        specs.stream()
            .filter(s -> s.approverType() != EodProjectApproval.ApproverType.AUTO_APPROVED && s.approver() != null)
            .collect(Collectors.groupingBy(
                s -> s.approver().getId(),
                Collectors.mapping(s -> s.project() != null ? s.project().getName() : null, Collectors.toList())
            ))
            .forEach((approverId, names) -> {
                List<String> distinct = names.stream().filter(n -> n != null).distinct().sorted().toList();
                String suffix = distinct.isEmpty() ? "" : " — " + String.join(", ", distinct);
                notificationService.send(approverId, "EOD_SUBMITTED",
                        "New EOD submission",
                        employee.getFullName() + " submitted their EOD entry for " + dateLabel + suffix + ".",
                        "/team/approvals?highlight=" + saved.getId());
            });
    }

    @Transactional(readOnly = true)
    public List<EodEntryDto> listEntries(Long employeeId, LocalDate from, LocalDate to,
                                          String actingEmail) {
        return listEntries(employeeId, from, to, false, actingEmail);
    }

    /**
     * @param includeMissing also return a synthetic MISSED row for each overdue working day with no
     *                       entry. Opt-in because a missing day has no {@code eod_entry} row at all
     *                       — nothing writes {@code Status.MISSED} — so these rows carry a null id
     *                       and would confuse callers that expect real records (SubmitEOD loads a
     *                       single day through here to populate its form).
     */
    @Transactional(readOnly = true)
    public List<EodEntryDto> listEntries(Long employeeId, LocalDate from, LocalDate to,
                                          boolean includeMissing, String actingEmail) {
        AppUser actor = requireUserByEmail(actingEmail);
        Long targetId = resolveTargetEmployee(actor, employeeId);

        List<EodEntry> entries;
        if (from != null && to != null) {
            entries = entryRepository.findByEmployeeIdAndEntryDateBetweenOrderByEntryDateDesc(targetId, from, to);
        } else if (from != null) {
            entries = entryRepository.findByEmployeeIdAndEntryDateGreaterThanEqualOrderByEntryDateDesc(targetId, from);
        } else if (to != null) {
            entries = entryRepository.findByEmployeeIdAndEntryDateLessThanEqualOrderByEntryDateDesc(targetId, to);
        } else {
            entries = entryRepository.findByEmployeeIdOrderByEntryDateDesc(targetId);
        }

        // A lead reading another employee's list sees only the entries he may read, scoped to his projects.
        java.util.Set<Long> leadScopedIds = new java.util.HashSet<>();
        if (!targetId.equals(actor.getId())) {
            List<EodEntry> readable = new java.util.ArrayList<>();
            for (EodEntry e : entries) {
                EodAccessPolicy.AccessLevel level = accessPolicy.accessLevel(actor, e);
                if (level == EodAccessPolicy.AccessLevel.NONE) continue;
                if (level == EodAccessPolicy.AccessLevel.LEAD_SCOPED) leadScopedIds.add(e.getId());
                readable.add(e);
            }
            entries = readable;
        }

        List<EodEntryDto> dtos = mapWithBatchedComments(entries);
        if (!leadScopedIds.isEmpty()) {
            java.util.Set<Long> led = leadAccess.ledProjectIds(actor.getId());
            dtos = dtos.stream()
                    .map(d -> d.id() != null && leadScopedIds.contains(d.id()) ? d.scopedToProjects(led) : d)
                    .toList();
        }
        if (!includeMissing) return dtos;

        AppUser employee = requireUserById(targetId);
        List<EodEntryDto> merged = new java.util.ArrayList<>(dtos);
        merged.addAll(buildMissingDays(employee, entries, from, to));
        merged.addAll(buildHolidayDays(employee, entries, from, to));
        // Newest first, matching the repository ordering the real rows already arrive in.
        merged.sort(java.util.Comparator.comparing(EodEntryDto::entryDate).reversed());
        return merged;
    }

    /** How far back missing days are generated when the caller gives no explicit range. */
    private static final int MISSING_LOOKBACK_DAYS = 180;

    /**
     * A synthetic MISSED row per overdue working day with no entry.
     *
     * <p>Same rule the Missing EOD reports apply: skip weekends and holidays, and only count a day
     * once its deadline (shift end + cutoff hours) has passed — so today is never reported as a gap
     * before the employee has had their chance to file it.
     *
     * <p>Window: the caller's range when given, otherwise from the employee's joining date (or
     * their earliest entry, whichever is later) capped at {@link #MISSING_LOOKBACK_DAYS}, so an old
     * account cannot generate an unbounded list.
     */
    List<EodEntryDto> buildMissingDays(AppUser employee, List<EodEntry> entries,
                                       LocalDate from, LocalDate to) {
        LocalDateTime now = businessClock.now();
        LocalDate today = now.toLocalDate();

        LocalDate windowEnd = to != null ? to : today;
        if (windowEnd.isAfter(today)) windowEnd = today;

        LocalDate windowStart;
        if (from != null) {
            windowStart = from;
        } else {
            LocalDate earliestEntry = entries.stream()
                    .map(EodEntry::getEntryDate)
                    .min(LocalDate::compareTo)
                    .orElse(today);
            LocalDate joined = employee.getJoiningDate();
            windowStart = joined != null && joined.isAfter(earliestEntry) ? joined : earliestEntry;
            LocalDate floor = windowEnd.minusDays(MISSING_LOOKBACK_DAYS);
            if (windowStart.isBefore(floor)) windowStart = floor;
        }
        if (windowStart.isAfter(windowEnd)) return List.of();

        Set<LocalDate> filled = entries.stream().map(EodEntry::getEntryDate)
                .collect(java.util.stream.Collectors.toSet());
        Set<LocalDate> holidays = holidayRepository
                .findByHolidayDateBetween(windowStart, windowEnd).stream()
                .map(com.nforceone.sync.businessrules.Holiday::getHolidayDate)
                .collect(java.util.stream.Collectors.toSet());
        ShiftDefinition shift = employee.getShiftId() == null ? null
                : shiftRepository.findById(employee.getShiftId()).orElse(null);

        List<EodEntryDto> missing = new java.util.ArrayList<>();
        for (LocalDate d = windowStart; !d.isAfter(windowEnd); d = d.plusDays(1)) {
            if (filled.contains(d)) continue;
            if (isWeekend(d) || holidays.contains(d)) continue;
            if (!isPastDue(d, shift, now)) continue;
            missing.add(missingDayDto(employee, d));
        }
        return missing;
    }

    /**
     * Honors the Super Admin's configured Weekend Rule (SAT_SUN vs SUN_ONLY, same as
     * EmployeeDashboardService.isWeekend) — Sunday is always off; Saturday only counts under
     * SAT_SUN. Deliberately NOT the same as UtilizationService/the Missing EOD reports, which
     * still hardcode Sat+Sun regardless of this setting — that's a separate, pre-existing
     * inconsistency out of scope here; only Submit EOD's day-type default and missing-EOD scan
     * (both driven by this method) need to honor the configured rule for this feature.
     */
    /**
     * The weekend lock: a weekend date that is not also a company holiday. A holiday wins over the
     * weekend (same priority as getDayDefaults), so on a Saturday holiday the day type stays free.
     */
    private boolean isWeekendLocked(LocalDate d) {
        return isWeekend(d) && !holidayRepository.existsByHolidayDate(d);
    }

    /**
     * Resolves the day type to persist for a save and enforces the weekend lock server-side, so a
     * direct API call cannot bypass the form. A locked weekend only accepts WEEKEND (null — an
     * older client — resolves to it); WEEKEND is only accepted on a weekend date at all.
     */
    private EodEntry.DayType resolveDayType(EodEntry.DayType requested, LocalDate date) {
        if (isWeekendLocked(date)) {
            if (requested != null && requested != EodEntry.DayType.WEEKEND) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Day type must be WEEKEND on a weekend date.");
            }
            return EodEntry.DayType.WEEKEND;
        }
        EodEntry.DayType resolved = requested != null ? requested : EodEntry.DayType.WORKING_DAY;
        if (resolved == EodEntry.DayType.WEEKEND && !isWeekend(date)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Day type WEEKEND is only valid on a weekend date.");
        }
        return resolved;
    }

    private boolean isWeekend(LocalDate d) {
        java.time.DayOfWeek dow = d.getDayOfWeek();
        if (dow == java.time.DayOfWeek.SUNDAY) return true;
        if (dow != java.time.DayOfWeek.SATURDAY) return false;
        BusinessRuleConfig config = configRepository.findById(BUSINESS_RULE_CONFIG_ID).orElse(null);
        BusinessRuleConfig.WeekendRule rule = config != null && config.getWeekendRule() != null
                ? config.getWeekendRule() : BusinessRuleConfig.WeekendRule.SAT_SUN;
        return rule == BusinessRuleConfig.WeekendRule.SAT_SUN;
    }

    /** Identical to the helper in the Missing EOD report services — see the note there. */
    private boolean isPastDue(LocalDate date, ShiftDefinition shift, LocalDateTime now) {
        return ShiftSchedule.isPastDue(date, shift, now);
    }

    /**
     * SYNC-919: a synthetic HOLIDAY row per configured holiday in the window that has no entry, so My EOD History lists the day
     * (as "Holiday") whether or not the employee ever opened it. Same date window as the Missing rows, so a holiday that is still in
     * the future is not listed. Like a Missing row it has a null id.
     */
    List<EodEntryDto> buildHolidayDays(AppUser employee, List<EodEntry> entries, LocalDate from, LocalDate to) {
        LocalDate today = businessClock.now().toLocalDate();
        LocalDate windowEnd = to != null && to.isBefore(today) ? to : today;
        LocalDate windowStart = from != null ? from
                : entries.stream().map(EodEntry::getEntryDate).min(LocalDate::compareTo).orElse(today);
        LocalDate floor = windowEnd.minusDays(MISSING_LOOKBACK_DAYS);
        if (from == null && windowStart.isBefore(floor)) windowStart = floor;
        if (windowStart.isAfter(windowEnd)) return List.of();

        Set<LocalDate> filled = entries.stream().map(EodEntry::getEntryDate)
                .collect(java.util.stream.Collectors.toSet());
        return holidayRepository.findByHolidayDateBetween(windowStart, windowEnd).stream()
                .map(com.nforceone.sync.businessrules.Holiday::getHolidayDate)
                .filter(d -> !filled.contains(d))
                .map(d -> holidayDayDto(employee, d))
                .toList();
    }

    /** A configured holiday the employee never opened, shaped like the recorded one: Holiday, Approved, no work, null id. */
    private EodEntryDto holidayDayDto(AppUser employee, LocalDate date) {
        return new EodEntryDto(
                null, employee.getId(), employee.getFullName(), employee.getEmployeeCode(),
                date, EodEntry.Status.APPROVED.name(), EodEntry.DayType.HOLIDAY.name(),
                null, null, false, null, null, null, null,
                null, null, null, List.of(), List.of(),
                null, null, null, null, null, null, null, null, null, null,
                EodEntry.EntryForm.PROJECT_GROUPED.name(), null, null, null, null, null, List.of(), false, null, null, false);
    }

    /** Placeholder row: a null id marks it as synthetic — there is nothing to open or edit. */
    private EodEntryDto missingDayDto(AppUser employee, LocalDate date) {
        return new EodEntryDto(
                null, employee.getId(), employee.getFullName(), employee.getEmployeeCode(),
                date, EodEntry.Status.MISSED.name(), EodEntry.DayType.WORKING_DAY.name(),
                null, null, false, null, null, null, null,
                null, null, null, List.of(), List.of(),
                null, null, null, null, null, null, null, null, null, null,
                // PLAIN_LOG fields — synthetic rows are always PROJECT_GROUPED context
                EodEntry.EntryForm.PROJECT_GROUPED.name(), null, null, null, null, null, List.of(), false, null, null, false);
    }

    @Transactional(readOnly = true)
    public EodEntryDto getEntry(Long entryId, String actingEmail) {
        AppUser actor = requireUserByEmail(actingEmail);
        EodEntry entry = requireEntryById(entryId);

        EodAccessPolicy.AccessLevel level = accessPolicy.accessLevel(actor, entry);
        if (level == EodAccessPolicy.AccessLevel.NONE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Access denied to this EOD entry");
        }
        EodEntryDto dto = toDetailDto(entry);
        // A Team Lead sees only the tasks on his own projects plus one aggregate for the rest.
        return level == EodAccessPolicy.AccessLevel.LEAD_SCOPED
                ? dto.scopedToProjects(leadAccess.ledProjectIds(actor.getId()))
                : dto;
    }

    /**
     * Full DTO for an entry the caller has ALREADY been authorised to read. No access check here —
     * callers outside this package (My Reports' reporting-scope check) must do their own.
     */
    /** The ids among these lines whose blocker already has a reply — one query for the whole list. */
    private java.util.Set<Long> linesWithBlockerThread(List<EodLogLine> lines) {
        if (lines.isEmpty()) return java.util.Set.of();
        return new java.util.HashSet<>(logLineRepository.findLineIdsWithReplies(
                lines.stream().map(EodLogLine::getId).toList()));
    }

    /** Line DTOs with the "has a blocker conversation" flag set, so the form can lock Remove on those lines. */
    private List<com.nforceone.sync.eod.dto.EodLogLineDto> lineDtosWithThreadFlag(List<EodLogLine> lines) {
        java.util.Set<Long> withThread = linesWithBlockerThread(lines);
        return lines.stream()
                .map(l -> com.nforceone.sync.eod.dto.EodLogLineDto.from(l).withBlockerThread(withThread.contains(l.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public EodEntryDto toDetailDto(EodEntry entry) {
        EodAttachmentService.AttachmentsByScope attachments =
                attachmentService.loadForEntries(List.of(entry.getId()));
        List<com.nforceone.sync.eod.dto.EodLogLineDto> logLines = entry.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG
                ? lineDtosWithThreadFlag(logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(entry.getId()))
                : List.of();
        return EodEntryDto.from(entry, latestReviewerComment(entry), null,
                attachments.entryLevelByEntryId().getOrDefault(entry.getId(), List.of()),
                attachments.byTaskId(), logLines);
    }

    @Transactional(readOnly = true)
    public List<BlockedTaskDto> getBlockedTasks(Long managerId, String actingEmail) {
        AppUser actor = requireUserByEmail(actingEmail);
        if (actor.getRole() != AppUser.Role.SUPERADMIN && !actor.getId().equals(managerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
        return taskRepository.findBlockedByManagerId(managerId)
                .stream()
                .map(BlockedTaskDto::from)
                .toList();
    }

    // ── private helpers ─────────────────────────────────────────────

    /** True for a leave row. Category name is the only marker; see LEAVE. */
    private boolean isLeaveRow(EodTask task) {
        return task.getTaskCategory() != null
                && LEAVE.equals(task.getTaskCategory().getName());
    }

    /**
     * Daily hours cap, read from the admin-managed business_rule_config singleton rather
     * than hardcoded, so changing Working Hours Per Day takes effect here too.
     */
    private BigDecimal dailyHoursCap() {
        return configRepository.findById(BUSINESS_RULE_CONFIG_ID)
                .map(BusinessRuleConfig::getWorkingHoursPerDay)
                .orElse(FALLBACK_HOURS_PER_DAY);
    }

    /** Half of {@link #dailyHoursCap()} — the minimum/OT reference for a half-day leave. */
    private BigDecimal halfDayHoursCap() {
        return dailyHoursCap().divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
    }

    private static String dayTypeLabel(EodEntry.DayType dayType) {
        return dayType == EodEntry.DayType.FIRST_HALF_LEAVE ? "First Half Leave" : "Second Half Leave";
    }

    /**
     * Task and hours validation for WORKING_DAY and LEAVE (never called for HOLIDAY). Task rows
     * are mandatory only for WORKING_DAY; LEAVE may submit with none.
     */
    private void validateLoggedDay(EodEntry entry) {
        // A weekend is either a no-work day (nothing to validate — no tasks, no hours, no plan)
        // or, when the employee worked, a day that must carry at least one task. A weekend that
        // already has tasks but predates weekend_worked falls through to the normal checks below.
        if (entry.getDayType() == EodEntry.DayType.WEEKEND && entry.getTasks().isEmpty()) {
            if (Boolean.TRUE.equals(entry.getWeekendWorked())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "At least one task is required when you worked on a weekend.");
            }
            return;
        }

        // A full-day leave has nothing to log by definition — the UI hides the Tasks section
        // and submits an empty list — so only a WORKING_DAY is required to carry a task row.
        if (entry.getDayType() == EodEntry.DayType.WORKING_DAY && entry.getTasks().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "At least one task row is required for a working day.");
        }

        // Work location is required whenever the day actually involves work. A full-day leave has
        // none by definition (saveDraft leaves it null and the UI disables the field), so it is
        // only demanded when at least one row is real work. A WEEKEND task row is optional
        // overtime, not a normal shift, so it never demands one either. HOLIDAY never reaches here.
        boolean hasWorkRow = entry.getTasks().stream().anyMatch(t -> !isLeaveRow(t));
        if (hasWorkRow && entry.getDayType() != EodEntry.DayType.WEEKEND
                && (entry.getWorkLocation() == null || entry.getWorkLocation().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Work location is required.");
        }

        // Optional on a Weekend — an optional OT task logged there doesn't turn it into a normal
        // working day, so there is still no "tomorrow" this day is obligated to plan for.
        if (entry.getDayType() != EodEntry.DayType.WEEKEND
                && (entry.getNextDayPlan() == null || entry.getNextDayPlan().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Next-day plan is required.");
        }

        BigDecimal total = BigDecimal.ZERO;
        int rowNumber = 0;

        for (EodTask task : entry.getTasks()) {
            rowNumber++;
            if (task.getTaskCategory() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "All tasks must have a category assigned");
            }
            requireCategoryActive(task.getTaskCategory());

            boolean leaveRow = isLeaveRow(task);

            // Leave is not project work, so a project is required only on real work rows.
            if (!leaveRow && task.getProject() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "All tasks must have a project assigned");
            }
            // A draft may leave this unset (V75 — task_status is nullable), but submission may not.
            if (task.getTaskStatus() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "All tasks must have a status assigned");
            }
            // Defence in depth: buildTask already strips these, so reaching here means a row
            // was written by some other path.
            if (leaveRow && (task.getProject() != null
                    || task.getTaskStatus() != EodTask.TaskStatus.COMPLETED)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Row #" + rowNumber + ": Leave rows cannot have a project set.");
            }
            if (task.getHours() == null || task.getHours().compareTo(BigDecimal.ZERO) < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "All tasks must have a non-negative hours value");
            }
            if (task.getTaskStatus() == EodTask.TaskStatus.BLOCKED
                    && (task.getBlockerReason() == null || task.getBlockerReason().isBlank())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Blocked tasks must include a blocker reason");
            }
            total = total.add(task.getHours());
        }

        // An approved time adjustment (late arrival/early leave/intervening) credits its minutes
        // toward the hours-logged side of the min/max checks below, exactly like SubmitEOD.tsx's
        // effectiveLoggedHours — otherwise an employee who correctly logs "shift hours minus the
        // approved adjustment" (which the frontend tells them satisfies the day) gets rejected
        // here, since raw task hours alone fall short of the full-day floor by design.
        BigDecimal effectiveTotal = total;
        Integer adjMinutes = entry.getTimeAdjustmentMinutes();
        if (entry.getTimeAdjustmentType() != null && adjMinutes != null) {
            effectiveTotal = effectiveTotal.add(
                    BigDecimal.valueOf(adjMinutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
        }

        // Exceeding the day's EXPECTED hours is overtime, flagged in applyOvertime, never a
        // rejection. These two are different: they bound what is physically plausible/required for
        // a day. The minimum applies to WORKING_DAY (the full Standard Working Hours — dailyHoursCap())
        // and to the two half-leave types (half of it — halfDayHoursCap(); OT, if any, is computed
        // on top of this in applyOvertime and never lowers it). On a full LEAVE day the hours are
        // optional — the absence is the record, so a leave row left at 0 is legitimate. A WEEKEND
        // has no baseline at all — any hours logged are pure overtime (applyOvertime), so there is
        // nothing to floor against either. The maximum still applies to every day type, since no
        // amount of leave (or weekend overtime) makes a day longer than 24 hours.
        if (entry.getDayType() != EodEntry.DayType.LEAVE && entry.getDayType() != EodEntry.DayType.WEEKEND) {
            boolean halfLeave = HALF_LEAVE_TYPES.contains(entry.getDayType());
            BigDecimal minimum = halfLeave ? halfDayHoursCap() : dailyHoursCap();
            if (effectiveTotal.compareTo(minimum) < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Minimum " + minimum.stripTrailingZeros().toPlainString() + " hours required for "
                                + (halfLeave ? dayTypeLabel(entry.getDayType()) : "a working day")
                                + " — you've logged " + effectiveTotal.stripTrailingZeros().toPlainString() + " hours.");
            }
        }
        if (effectiveTotal.compareTo(MAX_HOURS_PER_DAY) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Total hours (" + effectiveTotal.stripTrailingZeros().toPlainString()
                            + ") cannot exceed 24 for a single day.");
        }
    }

    /**
     * Verifies that the form the caller requested matches what the server would assign.
     * <ul>
     *   <li>EMPLOYEE on the bench on the ENTRY DATE (see {@link BenchModePolicy}) must use PLAIN_LOG.
     *   <li>EMPLOYEE with an active project allocation on the entry date must use PROJECT_GROUPED.
     *   <li>Non-EMPLOYEE with no active allocation today must use PLAIN_LOG.
     *   <li>Non-EMPLOYEE with an active allocation may use PROJECT_GROUPED.
     * </ul>
     * Called only at draft-creation time (entryForm is immutable after that).
     */
    private void validateFormAssignment(EodEntry.EntryForm requested, AppUser employee, LocalDate entryDate) {
        if (employee.getRole() == AppUser.Role.EMPLOYEE) {
            boolean bench = benchModePolicy.isBenchMode(employee, entryDate);
            String date = entryDate.format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"));
            if (bench && requested == EodEntry.EntryForm.PROJECT_GROUPED) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "This date (" + date + ") falls in a period when you were on the bench "
                                + "(no active project allocation). Use the Daily Log form for this date.");
            }
            // Not on the bench but allocated to no ACTIVE project on the date (a Team Lead / Reporting Manager between projects): the Daily Log,
            // the same form the login capability offers them; the entry is not bench mode, so it keeps the management categories.
            boolean allocated = allocationRepository.existsActiveProjectAllocationOn(employee.getId(), entryDate);
            if (!bench && !allocated && requested == EodEntry.EntryForm.PROJECT_GROUPED) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "You have no active project allocation on " + date + ". Use the Daily Log form for this date.");
            }
            if (!bench && allocated && requested == EodEntry.EntryForm.PLAIN_LOG) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "This date (" + date + ") falls in a period when you were on a project. "
                                + "Use the Submit EOD form for this date.");
            }
            return;
        }
        // For non-EMPLOYEE roles check whether an ACTIVE-project allocation exists today (same test as
        // AuthController.computeEodForm and BenchModePolicy, so the form the UI shows and the one accepted agree).
        boolean hasAllocation = allocationRepository
                .existsActiveProjectAllocationOn(employee.getId(), businessClock.today());
        if (!hasAllocation && employee.getManager() != null
                && requested == EodEntry.EntryForm.PROJECT_GROUPED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "You have no active project allocation — use the daily log form instead");
        }
    }

    /**
     * Validation for PLAIN_LOG submissions.
     *
     * V110+: validates line items when present (logLines loaded from DB).
     * Legacy: validates logTotalHours + logSummary when no line items exist.
     */
    private void validatePlainLog(EodEntry entry) {
        List<EodLogLine> lines = logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(entry.getId());
        // Same scope rule as saveDraft, re-checked here so it cannot be bypassed by submitting lines that
        // were saved under another mode. SYNC-933: a category an Admin deactivated since the save (this session may predate it) blocks too.
        for (EodLogLine line : lines) {
            requireCategoryActive(line.getCategory());
            String scopeError = BenchModePolicy.scopeMismatch(line.getCategory(), Boolean.TRUE.equals(entry.getBenchMode()));
            if (scopeError != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, scopeError);
            }
        }
        String error;
        if (!lines.isEmpty()) {
            // V110+ path: convert persisted lines to SaveEodLogLineRequest for stateless validation.
            List<com.nforceone.sync.eod.dto.SaveEodLogLineRequest> lineReqs = lines.stream()
                    .map(l -> new com.nforceone.sync.eod.dto.SaveEodLogLineRequest(
                            l.getCategory().getId(), l.getHours(), l.getDescription(), l.getSortOrder(),
                            l.getId(), l.getTaskStatus(), l.getBlockerReason()))
                    .toList();
            error = PlainLogValidation.validate(lineReqs, entry.getLogNotes());
            // Every line needs a Status on submit (a draft may leave it empty), and a Blocked one a reason.
            if (error == null) error = PlainLogValidation.validateStatus(lineReqs);
        } else {
            // Legacy path: no log lines — use logTotalHours + logSummary.
            error = PlainLogValidation.validateLegacy(
                    entry.getLogTotalHours(), entry.getLogSummary(), entry.getLogNotes());
        }
        if (error != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, error);
        }

        // A Blocked line is a blocker routed to the user's reporting manager, so there must be one to receive it.
        // Checked at submit only (a draft may exist without), and only for a Blocked line — others submit as usual.
        if (lines.stream().anyMatch(l -> l.getTaskStatus() == EodTask.TaskStatus.BLOCKED)
                && entry.getEmployee().getManager() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "You have no reporting manager assigned to receive this blocker. Contact your administrator.");
        }

        // Validate dayType-dependent fields — same rules as the employee form (validateLoggedDay),
        // applied to PLAIN_LOG's day-type metadata added in Part B of the daily-log redesign.
        EodEntry.DayType plainDayType = entry.getDayType() != null
                ? entry.getDayType() : EodEntry.DayType.WORKING_DAY;
        boolean plainNonWork = plainDayType == EodEntry.DayType.LEAVE
                || plainDayType == EodEntry.DayType.FIRST_HALF_LEAVE
                || plainDayType == EodEntry.DayType.SECOND_HALF_LEAVE
                || plainDayType == EodEntry.DayType.HOLIDAY;
        boolean plainIsWeekend = plainDayType == EodEntry.DayType.WEEKEND;

        // Weekend: a no-work day has nothing to validate; "I worked" must carry at least one line.
        if (plainIsWeekend && Boolean.TRUE.equals(entry.getWeekendWorked()) && !plainHasContent(entry, lines)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "At least one line item is required when you worked on a weekend.");
        }

        // A bench Working day must total exactly 8.0 hrs. Only submit is judged (drafts may be partial);
        // Leave, half-leave, Holiday and Weekend are excluded, and so is every non-bench Daily Log (PM/Admin).
        BigDecimal plainTotal = !lines.isEmpty()
                ? lines.stream().map(l -> l.getHours() != null ? l.getHours() : BigDecimal.ZERO)
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                : entry.getLogTotalHours();
        boolean plainHasHours = plainTotal != null && plainTotal.signum() > 0;
        boolean plainHasAdjustment = entry.getTimeAdjustmentType() != null && entry.getTimeAdjustmentMinutes() != null;
        // An adjustment shifts a day that has hours in it; on a zero-hours entry ("Mark as leave day") it means nothing.
        if (plainHasAdjustment && !plainHasHours) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A time adjustment needs hours logged — remove it, or add your time breakdown.");
        }
        if (Boolean.TRUE.equals(entry.getBenchMode()) && plainDayType == EodEntry.DayType.WORKING_DAY
                && plainHasHours) {
            // Zero hours is the form's "Mark as leave day" (empty lines, auto-approved) — not a short log.
            String hoursError = BenchModePolicy.workingDayHoursError(plainTotal,
                    plainHasAdjustment ? entry.getTimeAdjustmentMinutes() : null);
            if (hoursError != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, hoursError);
            }
        }

        if (!plainNonWork && !plainIsWeekend) {
            boolean hasContent = !lines.isEmpty()
                    || (entry.getLogTotalHours() != null
                            && entry.getLogTotalHours().compareTo(BigDecimal.ZERO) > 0);
            if (hasContent && (entry.getWorkLocation() == null || entry.getWorkLocation().isBlank())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Work location is required.");
            }
            if (entry.getNextDayPlan() == null || entry.getNextDayPlan().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Next-day plan is required.");
            }
        }
    }

    private static boolean plainHasContent(EodEntry entry, List<EodLogLine> lines) {
        return !lines.isEmpty()
                || (entry.getLogTotalHours() != null && entry.getLogTotalHours().signum() > 0);
    }

    /**
     * PLAIN_LOG counterpart of applyOvertime for a weekend: there is no baseline, so every logged
     * hour is overtime — the same rule applyOvertime applies to a PROJECT_GROUPED weekend. Other
     * PLAIN_LOG day types keep their existing behaviour (never flagged).
     */
    private void applyPlainWeekendOvertime(EodEntry entry) {
        if (entry.getDayType() != EodEntry.DayType.WEEKEND) return;
        BigDecimal hours = entry.getLogTotalHours() != null ? entry.getLogTotalHours() : BigDecimal.ZERO;
        boolean overtime = hours.signum() > 0;
        entry.setIsOvertime(overtime);
        entry.setOvertimeHours(overtime ? hours.setScale(2, RoundingMode.HALF_UP) : null);
    }

    private BigDecimal totalHours(EodEntry entry) {
        return entry.getTasks().stream()
                .map(t -> t.getHours() != null ? t.getHours() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The employee's shift, or null when none is assigned. */
    private ShiftDefinition shiftFor(AppUser employee) {
        return employee.getShiftId() == null
                ? null
                : shiftRepository.findById(employee.getShiftId()).orElse(null);
    }

    /** Renders a minute count the way the form does, so messages read "1h 30m" not "90". */
    private static String durationLabel(long minutes) {
        if (minutes < 60) return minutes + "m";
        long h = minutes / 60;
        long m = minutes % 60;
        return m == 0 ? h + "h" : h + "h " + m + "m";
    }

    private static String label(EodEntry.TimeAdjustmentType type) {
        return switch (type) {
            case LATE_ARRIVAL -> "Late arrival";
            case EARLY_LEAVE  -> "Leaving early";
            case INTERVENING  -> "Intervening time-off";
        };
    }

    /**
     * Adjustment minutes already spent this month across ALL types, excluding the entry being
     * submitted and any entry still with the employee to edit (DRAFT or REJECTED) — neither is
     * a granted use. The calendar-month window is derived from the entry date, so the budget
     * resets on its own with no reset job.
     */
    private long minutesUsedThisMonth(Long employeeId, LocalDate anyDateInMonth, Long excludeEntryId) {
        LocalDate from = anyDateInMonth.withDayOfMonth(1);
        LocalDate to   = anyDateInMonth.withDayOfMonth(anyDateInMonth.lengthOfMonth());
        return entryRepository.sumAdjustmentMinutesInPeriod(employeeId, from, to, excludeEntryId);
    }

    /**
     * A new or changed adjustment must be a positive multiple of ADJUSTMENT_STEP_MINUTES. An entry that already
     * carries an off-step legacy value may keep it (same type, same minutes) so editing the rest of the entry is
     * never blocked. Runs where the value is saved, because that is the only place it can be told apart from the
     * stored one — submit only sees what was saved.
     */
    private void rejectOffStepAdjustment(EodEntry entry, EodEntry.TimeAdjustmentType newType, Integer newMinutes) {
        if (newMinutes == null || newMinutes <= 0 || newMinutes % ADJUSTMENT_STEP_MINUTES == 0) return;
        boolean unchanged = newType != null && newType == entry.getTimeAdjustmentType()
                && newMinutes.equals(entry.getTimeAdjustmentMinutes());
        if (!unchanged) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    (newType != null ? label(newType) : "Time adjustment") + " must be a multiple of "
                            + ADJUSTMENT_STEP_MINUTES + " minutes (got " + newMinutes + " minutes).");
        }
    }

    /** No-op when the entry carries no adjustment. */
    private void validateTimeAdjustment(EodEntry entry, AppUser employee) {
        EodEntry.TimeAdjustmentType type = entry.getTimeAdjustmentType();
        Integer minutes = entry.getTimeAdjustmentMinutes();

        // Minutes without a type means the form was submitted with the box ticked but nothing
        // chosen — worth an explicit message rather than silently dropping the request.
        if (type == null) {
            if (minutes != null && minutes > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Select a time adjustment type (Late arrival, Intervening time-off, or Leaving early).");
            }
            return;
        }

        if (minutes == null || minutes <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Enter a valid duration for this time adjustment.");
        }
        // Applies to ALL three types, not just late arrival. Re-checked here because the UI
        // constraint is a convenience, not a guarantee. There is no minimum: whatever is left in the
        // shared pool can be used, in whole 15-minute steps (the step is enforced when the value is
        // saved — see rejectOffStepAdjustment — so a legacy off-step value can still be resubmitted).
        if (minutes > MAX_ADJUSTMENT_MINUTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    label(type) + " cannot be longer than 2 hours (got " + minutes + " minutes).");
        }

        ShiftDefinition shift = shiftFor(employee);
        if (shift == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A time adjustment needs an assigned shift. Contact your administrator.");
        }
        int shiftMinutes = ShiftSchedule.durationMinutes(shift);
        if (minutes > shiftMinutes) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Time adjustment minutes (" + minutes + ") cannot exceed the shift length ("
                            + shiftMinutes + " minutes).");
        }

        BusinessRuleConfig config = configRepository.findById(BUSINESS_RULE_CONFIG_ID).orElse(null);
        int budget = config != null ? config.getMonthlyAdjustmentMinutes() : FALLBACK_ADJUSTMENT_ALLOWANCE;
        long used = minutesUsedThisMonth(employee.getId(), entry.getEntryDate(), entry.getId());
        // One shared pool across all three types, so the check is against what this request would
        // bring the month's total to — not against a per-type count.
        if (used + minutes > budget) {
            long remaining = Math.max(0, budget - used);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    label(type) + " of " + durationLabel(minutes) + " exceeds your monthly time adjustment"
                            + " budget — " + durationLabel(remaining) + " of "
                            + durationLabel(budget) + " left this month.");
        }
    }

    /**
     * Flags hours beyond the day's reference as overtime. Applies to EVERY day. Never rejects —
     * employees may log additional hours independently of any adjustment.
     *
     * A time adjustment (late arrival, early leave, or time away mid-shift) ADDS to the
     * reference, not subtracts: those minutes are time the employee was away, so they are
     * expected to make that time up on top of the standard day rather than getting a shortened
     * day out of it — the reference is what the employee owes counting the adjustment, not what
     * remains of the shift.
     *
     * The reference starts from the PAID WORKING DAY (standard_hours_per_day), not the shift
     * span. A shift spans longer than it pays: 15:30-00:30 is 540 minutes but 480 of those are
     * work, the other 60 being an unpaid break that shift_definition does not model. Adding the
     * adjustment to the 540 span would compound that break into the reference — a 2-hour early
     * leave should expect 10 hours (480+120), not 11 (540+120). The span is still used for the
     * banner and the "not longer than your shift" check, just not as the hours basis.
     */
    private void applyOvertime(EodEntry entry, AppUser employee) {
        // A no-work weekend has no tasks, so it is zero hours and never overtime.
        boolean noWorkWeekend = entry.getDayType() == EodEntry.DayType.WEEKEND && entry.getTasks().isEmpty();
        if (entry.getDayType() == EodEntry.DayType.HOLIDAY || noWorkWeekend) {
            entry.setIsOvertime(Boolean.FALSE);
            entry.setOvertimeHours(null);
            return;
        }

        // A half-day leave is only expected to cover half the standard day, so hours beyond
        // THAT half (not the full day) are what count as overtime — matching the "half + OT"
        // framing of the minimum-hours rule in validateLoggedDay. A WEEKEND has no baseline
        // hours at all — the reference is zero, so any task logged there is entirely overtime,
        // never blended into a regular-hours bucket.
        BigDecimal reference = entry.getDayType() == EodEntry.DayType.WEEKEND
                ? BigDecimal.ZERO
                : HALF_LEAVE_TYPES.contains(entry.getDayType())
                        ? halfDayHoursCap()
                        : dailyHoursCap();

        Integer minutes = entry.getTimeAdjustmentMinutes();
        if (entry.getTimeAdjustmentType() != null && minutes != null) {
            BigDecimal adjustmentHours = BigDecimal.valueOf(minutes)
                    .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
            reference = reference.add(adjustmentHours);
        }

        BigDecimal excess = totalHours(entry).subtract(reference);
        boolean overtime = excess.compareTo(BigDecimal.ZERO) > 0;
        entry.setIsOvertime(overtime);
        entry.setOvertimeHours(overtime ? excess.setScale(2, RoundingMode.HALF_UP) : null);
    }

    /** Shift timings, allowances and current-month usage for the Submit EOD form. */
    @Transactional(readOnly = true)
    public TimeAdjustmentContextDto getTimeAdjustmentContext(LocalDate date, String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);
        ShiftDefinition shift = shiftFor(employee);
        if (shift == null) return TimeAdjustmentContextDto.unassigned();

        BusinessRuleConfig config = configRepository.findById(BUSINESS_RULE_CONFIG_ID).orElse(null);
        LocalDate month = date != null ? date : businessClock.today();

        // Exclude the day being edited, mirroring what validateTimeAdjustment does on submit. Without
        // this the form would count an already-submitted adjustment against its own resubmission and
        // report less headroom than the server would actually allow.
        Long editedEntryId = entryRepository
                .findByEmployeeIdAndEntryDate(employee.getId(), month)
                .map(EodEntry::getId)
                .orElse(null);

        return new TimeAdjustmentContextDto(
                true,
                shift.getName(),
                shift.getStartTime(),
                shift.getEndTime(),
                ShiftSchedule.durationMinutes(shift),
                config != null ? config.getMonthlyAdjustmentMinutes() : FALLBACK_ADJUSTMENT_ALLOWANCE,
                minutesUsedThisMonth(employee.getId(), month, editedEntryId)
        );
    }

    /** Plain "working day in the office" default, used whenever nothing overrides it. */
    private static final String DEFAULT_WORK_LOCATION = "Office";

    /**
     * Day Type / Work Location defaults for the caller on a given date, for the Submit EOD form
     * to auto-populate when there is no saved entry for that date yet. Holiday calendar is the
     * only existing source of truth that can override the plain "working day in the office"
     * default — there is no Leave-records table (leave is self-reported on the entry, not a
     * pre-existing record to look up) and no per-date/location shift assignment to consult.
     *
     * Also carries workingHoursPerDay — read fresh from Business Rules on every call via
     * dailyHoursCap(), same as validateLoggedDay/applyOvertime use — so the form's "X / Y hrs"
     * target and its minimum-hours validation can never drift out of sync with each other, and a
     * Super Admin change to Standard Working Hours shows up here immediately with no redeploy.
     * Unlike dayType/workLocation this is returned regardless of whether a saved entry exists —
     * an employee re-opening an already-submitted day should still see today's configured value.
     */
    /**
     * The caller's current work date from their own shift (see {@link ShiftSchedule#currentWorkDate}), so a
     * night-shift employee keeps filing under the day the shift started until the next shift begins.
     * Read-only guidance for the Submit EOD form; it is not a server-side submission lock.
     */
    @Transactional(readOnly = true)
    public com.nforceone.sync.eod.dto.EodWorkDateDto getCurrentWorkDate(String actingEmail) {
        AppUser employee = requireUserByEmail(actingEmail);
        LocalDate workDate = ShiftSchedule.currentWorkDate(shiftFor(employee), businessClock.now());
        return new com.nforceone.sync.eod.dto.EodWorkDateDto(workDate, businessClock.zone().getId());
    }

    @Transactional(readOnly = true)
    public EodDayDefaultsDto getDayDefaults(LocalDate date, String actingEmail) {
        requireUserByEmail(actingEmail); // enforces authentication, mirrors other endpoints here
        LocalDate target = date != null ? date : businessClock.today();
        BigDecimal hoursPerDay = dailyHoursCap();

        boolean isHoliday = holidayRepository.existsByHolidayDate(target);
        if (isHoliday) {
            return new EodDayDefaultsDto(EodEntry.DayType.HOLIDAY.name(), null, hoursPerDay);
        }
        // A holiday takes priority over the weekend rule below when a date happens to be both
        // (e.g. a Saturday holiday) — Holiday's "nothing to log" framing wins over Weekend's
        // "optional overtime" one.
        if (isWeekend(target)) {
            return new EodDayDefaultsDto(EodEntry.DayType.WEEKEND.name(), null, hoursPerDay);
        }
        return new EodDayDefaultsDto(EodEntry.DayType.WORKING_DAY.name(), DEFAULT_WORK_LOCATION, hoursPerDay);
    }

    private EodTask buildTask(SaveEodTaskRequest req, EodEntry entry) {
        EodTask task = new EodTask();
        task.setEodEntry(entry);

        if (req.projectId() != null) {
            Project project = projectRepository.findById(req.projectId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Project not found: " + req.projectId()));
            task.setProject(project);
        }
        if (req.taskCategoryId() != null) {
            TaskCategory category = categoryRepository.findById(req.taskCategoryId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Task category not found: " + req.taskCategoryId()));
            task.setTaskCategory(category);
        }

        task.setDescription(req.description());
        task.setHours(req.hours());
        // No forced default (V75) — a draft may carry a task with no status yet, same as one with
        // no project/category/hours. validateLoggedDay requires a real value before submission.
        task.setTaskStatus(req.taskStatus());
        task.setBlockerReason(req.blockerReason());
        task.setSupportNeeded(req.supportNeeded());

        // A leave row is not work on a project: no project, always complete. Overridden after
        // assignment so the request body cannot set these regardless of what it contains — the UI
        // disables the fields, but this is what actually enforces it.
        if (isLeaveRow(task)) {
            task.setProject(null);
            task.setTaskStatus(EodTask.TaskStatus.COMPLETED);
        }

        return task;
    }

    private Long resolveTargetEmployee(AppUser actor, Long requestedId) {
        if (actor.getRole() == AppUser.Role.SUPERADMIN
                || actor.getRole() == AppUser.Role.ADMIN) {
            return requestedId != null ? requestedId : actor.getId();
        }
        if (requestedId != null && leadAccess.isInLeadTeam(requestedId, actor.getId())) {
            return requestedId;
        }
        return actor.getId();
    }

    private boolean canReadEntry(AppUser actor, EodEntry entry) {
        return accessPolicy.canRead(actor, entry);
    }

    // Single-entry path: still used by getEntry()
    private String latestReviewerComment(EodEntry entry) {
        if (!NEEDS_COMMENT.contains(entry.getStatus())) return null;
        return actionRepository.findByEodEntryIdOrderByActedAtDesc(entry.getId())
                .stream()
                .filter(a -> a.getAction() == ApprovalAction.Action.REJECT
                          || a.getAction() == ApprovalAction.Action.REQUEST_CHANGES)
                .findFirst()
                .map(ApprovalAction::getComment)
                .orElse(null);
    }

    // Batch path: replaces N per-entry queries with a single IN query
    private List<EodEntryDto> mapWithBatchedComments(List<EodEntry> entries) {
        List<Long> needsComment = entries.stream()
                .filter(e -> NEEDS_COMMENT.contains(e.getStatus()))
                .map(EodEntry::getId)
                .toList();

        // Explicit loop rather than Collectors.toMap: comment is nullable, and toMap throws NPE on
        // a null VALUE — one reject recorded without a comment would 500 the whole EOD list.
        // containsKey (not putIfAbsent, which treats a null value as absent) keeps the same
        // "first wins = most recent" semantics, since the query is ordered actedAt DESC per entry.
        Map<Long, String> commentMap = new HashMap<>();
        if (!needsComment.isEmpty()) {
            for (ApprovalAction action : actionRepository.findReviewerCommentsByEntryIds(needsComment)) {
                Long entryId = action.getEodEntry().getId();
                if (!commentMap.containsKey(entryId)) {
                    commentMap.put(entryId, action.getComment());
                }
            }
        }

        List<Long> entryIds = entries.stream().map(EodEntry::getId).toList();
        EodAttachmentService.AttachmentsByScope attachments = attachmentService.loadForEntries(entryIds);

        // Batch-load log lines for all PLAIN_LOG entries — single query for the whole list.
        List<Long> plainLogIds = entries.stream()
                .filter(e -> e.getEntryForm() == EodEntry.EntryForm.PLAIN_LOG)
                .map(EodEntry::getId)
                .toList();
        Map<Long, List<com.nforceone.sync.eod.dto.EodLogLineDto>> logLinesByEntryId = new HashMap<>();
        if (!plainLogIds.isEmpty()) {
            List<EodLogLine> allLines = logLineRepository.findByEntryIdInOrderBySortOrderAscIdAsc(plainLogIds);
            java.util.Set<Long> withThread = linesWithBlockerThread(allLines);
            for (EodLogLine line : allLines) {
                logLinesByEntryId
                        .computeIfAbsent(line.getEntry().getId(), k -> new java.util.ArrayList<>())
                        .add(com.nforceone.sync.eod.dto.EodLogLineDto.from(line).withBlockerThread(withThread.contains(line.getId())));
            }
        }

        return entries.stream()
                .map(e -> EodEntryDto.from(e, commentMap.get(e.getId()), null,
                        attachments.entryLevelByEntryId().getOrDefault(e.getId(), List.of()),
                        attachments.byTaskId(),
                        logLinesByEntryId.getOrDefault(e.getId(), List.of())))
                .toList();
    }

    /**
     * SYNC-923: an entry a manager rejected must be edited before it is submitted again. Judged only while a rejected approval piece of
     * the current cycle exists (a resubmit supersedes them), against the fingerprint stored when it was rejected; an entry rejected before
     * the fingerprint existed has none and is let through.
     */
    private void requireChangedSinceRejection(EodEntry entry) {
        if (projectApprovalRepository == null || auditLogRepository == null) return;      // hand-built services in unit tests
        boolean rejected = projectApprovalRepository.findByEodEntryId(entry.getId()).stream()
                .anyMatch(p -> p.getStatus() == com.nforceone.sync.approval2.EodProjectApproval.Status.REJECTED);
        if (!rejected) return;
        String before = auditLogRepository.findTopByEntityTypeAndEntityIdAndActionOrderByOccurredAtDescIdDesc(
                EodContent.AUDIT_ENTITY, entry.getId(), EodContent.AUDIT_ACTION).map(a -> EodContent.fromAudit(a.getAfterValue())).orElse(null);
        if (before == null) return;
        String now = EodContent.fingerprint(entry, logLineRepository.findByEntryIdOrderBySortOrderAscIdAsc(entry.getId()));
        if (before.equals(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, EodContent.MESSAGE);
        }
    }

    /** SYNC-933: submit re-reads the category, so one deactivated after the form was opened or the draft saved is refused, not silently accepted. */
    private static void requireCategoryActive(com.nforceone.sync.project.TaskCategory category) {
        if (category != null && Boolean.FALSE.equals(category.getActive())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Category \"" + category.getName() + "\" is inactive. Choose another category before submitting.");
        }
    }

    private void writeAuditLog(String entityType, Long entityId, String action,
                                AppUser actor, String afterValue) {
        if (auditLogRepository == null) return;      // hand-built services in unit tests
        AuditLog al = new AuditLog();
        al.setEntityType(entityType);
        al.setEntityId(entityId);
        al.setAction(action);
        al.setActor(actor);
        al.setAfterValue(afterValue);
        al.setOccurredAt(OffsetDateTime.now());
        auditLogRepository.save(al);
    }

    private AppUser requireUserByEmail(String email) {
        return userRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));
    }

    /** Used when synthesizing missing days, which need the target's shift and joining date. */
    private AppUser requireUserById(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Employee not found"));
    }

    private EodEntry requireEntryById(Long id) {
        return entryRepository.findWithDetailsById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "EOD entry not found"));
    }
}
