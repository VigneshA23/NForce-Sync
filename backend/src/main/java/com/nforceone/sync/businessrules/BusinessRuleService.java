package com.nforceone.sync.businessrules;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import tools.jackson.databind.ObjectMapper;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Business Rules are forward-only: saving a new value here only ever changes
 * what this row (or, for shifts/holidays, this row's flag) reads as of now.
 * Nothing in this service touches historical EOD/utilization/approval records —
 * consumers that read these values apply whatever is current at read time.
 */
@Service
@Transactional
public class BusinessRuleService {

    private static final long CONFIG_ID = 1L;

    private final BusinessRuleConfigRepository configRepository;
    private final ShiftDefinitionRepository shiftRepository;
    private final HolidayRepository holidayRepository;
    private final AppUserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public BusinessRuleService(BusinessRuleConfigRepository configRepository,
                               ShiftDefinitionRepository shiftRepository,
                               HolidayRepository holidayRepository,
                               AppUserRepository userRepository,
                               AuditLogRepository auditLogRepository,
                               ObjectMapper objectMapper) {
        this.configRepository = configRepository;
        this.shiftRepository = shiftRepository;
        this.holidayRepository = holidayRepository;
        this.userRepository = userRepository;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    // ── Config (singleton row) ─────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public BusinessRuleConfigDto getConfig() {
        return BusinessRuleConfigDto.from(requireConfig());
    }

    /**
     * Both Time &amp; Attendance fields, saved as one rule with one audit row.
     *
     * <p>Every update here writes the whole singleton row from its own snapshot, so one request per
     * field meant a card with two edits raced itself: the last transaction to commit reverted the
     * other field, and the change looked like it had not saved. One card, one request.
     */
    // beforeInvocation=true: evicts BEFORE requireConfig() runs below, so this write always
    // fetches (and mutates) a fresh entity from the DB rather than a cached one that other
    // concurrent readers might also be holding — see CacheConfig.
    @CacheEvict(value = "businessRuleConfig", allEntries = true, beforeInvocation = true)
    public BusinessRuleConfigDto updateTimeAttendance(BigDecimal hoursPerDay,
                                                      BusinessRuleConfig.WeekendRule rule,
                                                      String actingEmail) {
        BusinessRuleConfig config = requireConfig();
        AppUser actor = requireActorByEmail(actingEmail);
        Object hoursBefore = config.getWorkingHoursPerDay();
        Object weekendBefore = config.getWeekendRule();
        config.setWorkingHoursPerDay(hoursPerDay);
        config.setWeekendRule(rule);
        touch(config, actor);
        // One row per field, each shaped like ruleSnapshot(), so the "Last updated" caption on the
        // Business Rules page can filter by a single rule name instead of a fixed multi-field shape.
        writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Working Hours Per Day", hoursBefore), ruleSnapshot("Working Hours Per Day", config.getWorkingHoursPerDay()), actor);
        writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Weekend Rule", weekendBefore), ruleSnapshot("Weekend Rule", config.getWeekendRule()), actor);
        return BusinessRuleConfigDto.from(config);
    }

    /**
     * Every Notifications &amp; Escalation field — escalation SLA and the Account Lockout policy —
     * saved as one rule with one audit row. See {@link #updateTimeAttendance} for why this is not
     * one endpoint per field.
     *
     * <p>Reminder lead time used to be edited here too. It was removed once it became clear nothing
     * read it: it meant "remind N minutes before the global EOD cutoff", and that cutoff moved onto
     * the shift in V58, so EodReminderScheduler fires off {@code ShiftSchedule.cutoffAt} instead.
     * The column stays on the row (unread) so the audit history that names it still resolves.
     */
    public BusinessRuleConfigDto updateNotifications(Integer escalationSlaHours,
                                                     Integer lockoutAttemptThreshold,
                                                     Integer lockoutDurationMinutes,
                                                     String actingEmail) {
        return updateNotifications(escalationSlaHours, null, lockoutAttemptThreshold, lockoutDurationMinutes, actingEmail);
    }

    /**
     * Same as above, plus the Status Report escalation time: how many hours a submitted Status Report waits for its Team Lead before it
     * is escalated to the PM. {@code null} leaves the stored value untouched (an older client that does not send it); a change writes its
     * own audit row, named "Status Report Escalation SLA", and none is written when the value did not change.
     */
    @CacheEvict(value = "businessRuleConfig", allEntries = true, beforeInvocation = true)
    public BusinessRuleConfigDto updateNotifications(Integer escalationSlaHours,
                                                     Integer statusReportEscalationSlaHours,
                                                     Integer lockoutAttemptThreshold,
                                                     Integer lockoutDurationMinutes,
                                                     String actingEmail) {
        BusinessRuleConfig config = requireConfig();
        AppUser actor = requireActorByEmail(actingEmail);
        Object statusReportSlaBefore = config.getStatusReportEscalationSlaHours();
        Object slaBefore = config.getEscalationSlaHours();
        Object lockoutThresholdBefore = config.getLockoutAttemptThreshold();
        Object lockoutDurationBefore = config.getLockoutDurationMinutes();
        config.setEscalationSlaHours(escalationSlaHours);
        if (statusReportEscalationSlaHours != null) config.setStatusReportEscalationSlaHours(statusReportEscalationSlaHours);
        config.setLockoutAttemptThreshold(lockoutAttemptThreshold);
        config.setLockoutDurationMinutes(lockoutDurationMinutes);
        touch(config, actor);
        // One row per field — see updateTimeAttendance for why.
        writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Escalation SLA", slaBefore), ruleSnapshot("Escalation SLA", config.getEscalationSlaHours()), actor);
        if (statusReportEscalationSlaHours != null && !statusReportEscalationSlaHours.equals(statusReportSlaBefore)) {
            writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Status Report Escalation SLA", statusReportSlaBefore),
                    ruleSnapshot("Status Report Escalation SLA", config.getStatusReportEscalationSlaHours()), actor);
        }
        writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Lockout Attempt Threshold", lockoutThresholdBefore), ruleSnapshot("Lockout Attempt Threshold", config.getLockoutAttemptThreshold()), actor);
        writeAudit(CONFIG_ID, "UPDATE", ruleSnapshot("Lockout Duration Minutes", lockoutDurationBefore), ruleSnapshot("Lockout Duration Minutes", config.getLockoutDurationMinutes()), actor);
        return BusinessRuleConfigDto.from(config);
    }

    // updateEodCutoff removed — the EOD deadline moved onto the shift as an hours-after-end offset
    // (see ShiftSchedule). createShift/updateShift below carry it now.

    /** The shared monthly time-adjustment budget, in minutes (V62). */
    @CacheEvict(value = "businessRuleConfig", allEntries = true, beforeInvocation = true)
    public BusinessRuleConfigDto updateAllowances(Integer monthlyAdjustmentMinutes, String actingEmail) {
        BusinessRuleConfig config = requireConfig();
        AppUser actor = requireActorByEmail(actingEmail);
        Object before = config.getMonthlyAdjustmentMinutes();
        config.setMonthlyAdjustmentMinutes(monthlyAdjustmentMinutes);
        touch(config, actor);
        writeAudit(CONFIG_ID, "UPDATE",
                ruleSnapshot("Monthly Time Adjustment Budget (minutes)", before),
                ruleSnapshot("Monthly Time Adjustment Budget (minutes)", config.getMonthlyAdjustmentMinutes()),
                actor);
        return BusinessRuleConfigDto.from(config);
    }

    private void touch(BusinessRuleConfig config, AppUser actor) {
        config.setUpdatedAt(OffsetDateTime.now());
        config.setUpdatedBy(actor);
        configRepository.save(config);
    }

    private BusinessRuleConfig requireConfig() {
        return configRepository.findById(CONFIG_ID)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Business rule config row missing"));
    }

    // ── Shift timings ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ShiftDefinitionDto> listShifts(boolean activeOnly) {
        // The Shift Timings page needs every shift to manage; the Add/Edit User picker passes activeOnly.
        List<ShiftDefinition> rows = activeOnly
                ? shiftRepository.findAllByActiveTrueOrderByStartTimeAsc()
                : shiftRepository.findAllByOrderByStartTimeAsc();
        return rows.stream()
                .map(s -> ShiftDefinitionDto.from(s, shiftRepository.countEmployeesAssigned(s.getName())))
                .toList();
    }

    public ShiftDefinitionDto createShift(CreateShiftRequest req, String actingEmail) {
        // Stored trimmed (the form trims too), so the duplicate check and the unique column see the same text.
        String name = req.name().trim();
        if (shiftRepository.existsByName(name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A shift with this name already exists");
        }
        validateShiftTimes(req.startTime(), req.endTime());
        AppUser actor = requireActorByEmail(actingEmail);
        ShiftDefinition shift = ShiftDefinition.builder()
                .name(name)
                .startTime(req.startTime())
                .endTime(req.endTime())
                .eodCutoffHours(req.eodCutoffHours())
                .active(true)
                .build();
        shift = shiftRepository.save(shift);
        writeAudit(shift.getId(), "CREATE", null, shiftSnapshot(shift), actor);
        return ShiftDefinitionDto.from(shift);
    }

    public ShiftDefinitionDto updateShift(Long id, UpdateShiftRequest req, String actingEmail) {
        ShiftDefinition shift = requireShift(id);
        String name = req.name().trim();
        if (!shift.getName().equals(name) && shiftRepository.existsByName(name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A shift with this name already exists");
        }
        validateShiftTimes(req.startTime(), req.endTime());
        AppUser actor = requireActorByEmail(actingEmail);
        Map<String, Object> before = shiftSnapshot(shift);
        shift.setName(name);
        shift.setStartTime(req.startTime());
        shift.setEndTime(req.endTime());
        shift.setEodCutoffHours(req.eodCutoffHours());
        shift = shiftRepository.save(shift);
        Map<String, Object> after = shiftSnapshot(shift);
        writeAudit(shift.getId(), "UPDATE", before, after, actor);
        return ShiftDefinitionDto.from(shift);
    }

    public ShiftDefinitionDto toggleShift(Long id, String actingEmail) {
        ShiftDefinition shift = requireShift(id);
        AppUser actor = requireActorByEmail(actingEmail);
        Map<String, Object> before = ruleSnapshot(shift.getName(), shift.isActive());
        shift.setActive(!shift.isActive());
        shift = shiftRepository.save(shift);
        Map<String, Object> after = ruleSnapshot(shift.getName(), shift.isActive());
        writeAudit(shift.getId(), "STATUS_CHANGE", before, after, actor);
        return ShiftDefinitionDto.from(shift);
    }

    public void deleteShift(Long id, String actingEmail) {
        ShiftDefinition shift = requireShift(id);
        AppUser actor = requireActorByEmail(actingEmail);
        Map<String, Object> before = shiftSnapshot(shift);
        shiftRepository.deleteById(id);
        writeAudit(id, "DELETE", before, null, actor);
    }

    /**
     * Audit value for a shift: times plus the EOD cutoff, so changing the deadline is visible in
     * the trail rather than looking like an unchanged row.
     */
    private Map<String, Object> shiftSnapshot(ShiftDefinition shift) {
        String cutoff = shift.getEodCutoffHours() != null
                ? "+" + shift.getEodCutoffHours().stripTrailingZeros().toPlainString() + "h"
                : "none";
        return ruleSnapshot(shift.getName(),
                shift.getStartTime() + "-" + shift.getEndTime() + " (EOD cutoff " + cutoff + ")");
    }

    private void validateShiftTimes(java.time.LocalTime start, java.time.LocalTime end) {
        if (start.equals(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Start and end time cannot be the same");
        }
    }

    private ShiftDefinition requireShift(Long id) {
        return shiftRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
    }

    // ── Holiday calendar ────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<HolidayDto> listHolidays() {
        return holidayRepository.findAllByOrderByHolidayDateAsc().stream().map(HolidayDto::from).toList();
    }

    public HolidayDto createHoliday(CreateHolidayRequest req, String actingEmail) {
        if (holidayRepository.existsByHolidayDate(req.holidayDate())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A holiday is already defined on this date");
        }
        AppUser actor = requireActorByEmail(actingEmail);
        Holiday holiday = Holiday.builder()
                .name(req.name().trim())
                .holidayDate(req.holidayDate())
                .build();
        holiday = holidayRepository.save(holiday);
        writeAudit(holiday.getId(), "CREATE", null, ruleSnapshot(holiday.getName(), holiday.getHolidayDate()), actor);
        return HolidayDto.from(holiday);
    }

    public HolidayDto updateHoliday(Long id, UpdateHolidayRequest req, String actingEmail) {
        Holiday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Holiday not found"));
        if (!holiday.getHolidayDate().equals(req.holidayDate()) && holidayRepository.existsByHolidayDate(req.holidayDate())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A holiday is already defined on this date");
        }
        AppUser actor = requireActorByEmail(actingEmail);
        Map<String, Object> before = ruleSnapshot(holiday.getName(), holiday.getHolidayDate());
        java.time.LocalDate previousDate = holiday.getHolidayDate();
        holiday.setName(req.name().trim());
        holiday.setHolidayDate(req.holidayDate());
        holiday = holidayRepository.save(holiday);
        // SYNC-920: moving the holiday frees its old date; clear the placeholders recorded there
        if (!previousDate.equals(req.holidayDate())) holidayRepository.deleteAutoRecordedHolidayEntries(previousDate);
        writeAudit(holiday.getId(), "UPDATE", before, ruleSnapshot(holiday.getName(), holiday.getHolidayDate()), actor);
        return HolidayDto.from(holiday);
    }

    public void deleteHoliday(Long id, String actingEmail) {
        Holiday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Holiday not found"));
        AppUser actor = requireActorByEmail(actingEmail);
        Map<String, Object> before = ruleSnapshot(holiday.getName(), holiday.getHolidayDate());
        holidayRepository.deleteById(id);
        // SYNC-920: the date is a working day again, so the "Holiday" placeholders already recorded for it must go
        holidayRepository.deleteAutoRecordedHolidayEntries(holiday.getHolidayDate());
        writeAudit(id, "DELETE", before, null, actor);
    }

    // ── shared helpers ──────────────────────────────────────────────────────────

    private Map<String, Object> ruleSnapshot(String name, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("value", value);
        return map;
    }

    private AppUser requireActorByEmail(String email) {
        // Deleted-aware: see the note on AppUserRepository. A reused email matches multiple
        // rows and would throw IncorrectResultSizeDataAccessException here.
        return userRepository.findByEmailAndDeletedAtIsNull(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Authenticated user record missing"));
    }

    private void writeAudit(Long entityId, String action, Map<String, Object> before, Map<String, Object> after, AppUser actor) {
        AuditLog log = new AuditLog();
        log.setEntityType("BUSINESS_RULE");
        log.setEntityId(entityId);
        log.setAction(action);
        log.setActor(actor);
        log.setBeforeValue(before == null ? null : toJson(before));
        log.setAfterValue(after == null ? null : toJson(after));
        log.setOccurredAt(OffsetDateTime.now());
        auditLogRepository.save(log);
    }

    private String toJson(Object obj) {
        // JacksonException is RuntimeException in Jackson 3 — no checked catch needed
        return objectMapper.writeValueAsString(obj);
    }
}
