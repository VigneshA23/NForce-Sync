package com.nforceone.sync.businessrules;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Status Report escalation time on the Business Rules page: how many hours a submitted report waits for its Team Lead before it
 * escalates to the PM. It is separate from the EOD escalation time, optional in the request (an older client leaves it untouched),
 * limited to 1 to 168 hours, and a change writes its own audit row.
 */
class BusinessRuleServiceStatusReportSlaTest {

    private final BusinessRuleConfigRepository configRepository = mock(BusinessRuleConfigRepository.class);
    private final AppUserRepository userRepository = mock(AppUserRepository.class);
    private final AuditLogRepository auditLogRepository = mock(AuditLogRepository.class);
    private final BusinessRuleService service = new BusinessRuleService(
            configRepository, mock(ShiftDefinitionRepository.class), mock(HolidayRepository.class),
            userRepository, auditLogRepository, new ObjectMapper());
    private final BusinessRuleConfig config = new BusinessRuleConfig();

    @BeforeEach
    void setUp() {
        config.setEscalationSlaHours(1);                    // EOD, as on the shared database today
        config.setStatusReportEscalationSlaHours(48);
        config.setLockoutAttemptThreshold(5);
        config.setLockoutDurationMinutes(15);
        config.setWeekendRule(BusinessRuleConfig.WeekendRule.SAT_SUN);
        when(configRepository.findById(1L)).thenReturn(Optional.of(config));
        when(userRepository.findByEmailAndDeletedAtIsNull("admin@example.test")).thenReturn(Optional.of(new AppUser()));
    }

    private List<AuditLog> auditRows(int expected) {
        ArgumentCaptor<AuditLog> saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository, times(expected)).save(saved.capture());
        return saved.getAllValues();
    }

    @Test
    void theStatusReportTimeIsSavedAndReturned_andTheEodTimeIsLeftAlone() {
        BusinessRuleConfigDto dto = service.updateNotifications(1, 72, 5, 15, "admin@example.test");
        assertEquals(72, config.getStatusReportEscalationSlaHours());
        assertEquals(72, dto.statusReportEscalationSlaHours());
        assertEquals(1, config.getEscalationSlaHours(), "the EOD escalation time is a different setting");
        assertEquals(1, dto.escalationSlaHours());
    }

    @Test
    void aChangeWritesItsOwnAuditRowWithBeforeAndAfter() {
        service.updateNotifications(1, 72, 5, 15, "admin@example.test");
        List<AuditLog> rows = auditRows(4);   // EOD SLA, Status Report SLA, lockout threshold, lockout duration
        AuditLog row = rows.stream().filter(r -> r.getAfterValue().contains("Status Report Escalation SLA")).findFirst().orElseThrow();
        assertEquals("BUSINESS_RULE", row.getEntityType());
        assertTrue(row.getBeforeValue().contains("48"), row.getBeforeValue());
        assertTrue(row.getAfterValue().contains("72"), row.getAfterValue());
    }

    @Test
    void savingTheSameValueAgainWritesNoStatusReportAuditRow() {
        service.updateNotifications(1, 48, 5, 15, "admin@example.test");
        List<AuditLog> rows = auditRows(3);   // only the three existing rows
        assertFalse(rows.stream().anyMatch(r -> r.getAfterValue().contains("Status Report Escalation SLA")));
        assertEquals(48, config.getStatusReportEscalationSlaHours());
    }

    @Test
    void aRequestWithoutItLeavesTheStoredValueAsItIs_soAnOlderFrontendDoesNotResetIt() {
        service.updateNotifications(24, 5, 15, "admin@example.test");            // the original three-field call
        assertEquals(48, config.getStatusReportEscalationSlaHours());
        assertEquals(24, config.getEscalationSlaHours());
        service.updateNotifications(24, null, 5, 15, "admin@example.test");
        assertEquals(48, config.getStatusReportEscalationSlaHours());
        assertFalse(auditRows(6).stream().anyMatch(r -> r.getAfterValue().contains("Status Report Escalation SLA")));
    }

    @Test
    void theRequestAcceptsOneToOneHundredSixtyEightHours_andRefusesAnythingElse() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        for (Integer ok : new Integer[]{null, 1, 48, 168}) {
            assertTrue(validator.validate(new UpdateNotificationsRequest(24, 5, 15, ok)).isEmpty(), String.valueOf(ok));
        }
        for (int bad : new int[]{0, -1, 169, 1000}) {
            Set<?> violations = validator.validate(new UpdateNotificationsRequest(24, 5, 15, bad));
            assertEquals(1, violations.size(), String.valueOf(bad));
        }
        // the original three-field form still works and has no Status Report value
        assertTrue(validator.validate(new UpdateNotificationsRequest(24, 5, 15)).isEmpty());
        assertEquals(null, new UpdateNotificationsRequest(24, 5, 15).statusReportEscalationSlaHours());
    }

    @Test
    void theDtoCarriesTheStatusReportTime() {
        config.setWorkingHoursPerDay(java.math.BigDecimal.valueOf(8));
        config.setUnderutilizedThresholdPct(java.math.BigDecimal.ZERO);
        config.setOverloadedThresholdPct(java.math.BigDecimal.ZERO);
        config.setAtRiskMissingPct(java.math.BigDecimal.ZERO);
        config.setBlockerAgeAlertHours(java.math.BigDecimal.ZERO);
        config.setMonthlyAdjustmentMinutes(0);
        assertEquals(48, BusinessRuleConfigDto.from(config).statusReportEscalationSlaHours());
    }
}
