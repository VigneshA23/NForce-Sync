package com.nforceone.sync.ai.data;

import com.nforceone.sync.ai.contract.AssistantRequestContext;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.businessrules.BusinessRuleConfigDto;
import com.nforceone.sync.businessrules.BusinessRuleService;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** SYNC-934: the assistant quotes the configured escalation times, not the 48-hour default. */
class EscalationSettingsProviderTest {

    private static final AssistantRequestContext CTX =
            new AssistantRequestContext(42L, "employee@example.test", AppUser.Role.EMPLOYEE, "Employee", null, null, Set.of());

    private static BusinessRuleConfigDto config(Integer eod, Integer statusReport) {
        return new BusinessRuleConfigDto(null, "OFF", eod, statusReport, 5, 15, null, null, null, null, 60);
    }

    @Test
    void reportsBothConfiguredValues_andOnlyReadsTheConfig() {
        BusinessRuleService service = mock(BusinessRuleService.class);
        when(service.getConfig()).thenReturn(config(1, 6));
        String text = new EscalationSettingsProvider(service).fetch(CTX).orElseThrow();
        assertTrue(text.contains("EOD: a Team Lead's pending EOD approval escalates to the PM after 1 hour "), text);
        assertTrue(text.contains("Status Reports: a submitted Status Report escalates to the PM after 6 hours "), text);
        assertFalse(text.contains("48"), text);
        verify(service).getConfig();
        verifyNoMoreInteractions(service);
    }

    @Test
    void anEmptyOrZeroValueIsSaidToBeOff() {
        assertTrue(EscalationSettingsProvider.text(null, 0).contains("escalation is switched off"));
    }

    @Test
    void isOfferedToEveryRole() {
        assertEquals(Set.of(AppUser.Role.values()), new EscalationSettingsProvider(mock(BusinessRuleService.class)).audienceRoles());
    }
}
