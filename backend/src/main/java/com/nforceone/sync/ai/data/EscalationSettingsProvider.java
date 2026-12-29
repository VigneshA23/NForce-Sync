package com.nforceone.sync.ai.data;

import com.nforceone.sync.ai.contract.AssistantRequestContext;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.businessrules.BusinessRuleConfigDto;
import com.nforceone.sync.businessrules.BusinessRuleService;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;

/**
 * SYNC-934: the escalation times an Admin has configured in Business Rules (EOD, and Status Reports separately). The knowledge text can only
 * say "48 hours is the default"; the figure in force comes from here, so the assistant stops quoting the default after an Admin changed it.
 *
 * <p>This is an organisation-wide setting every signed-in user is already told about (it drives the escalation notices they receive), so it
 * is not scoped to the caller; it takes no identity and reads only {@link BusinessRuleService#getConfig()}, a cached read of the one
 * config row. It exposes the two hour counts and nothing else from that row.
 */
@Component
final class EscalationSettingsProvider implements AssistantDataProvider {

    private final BusinessRuleService businessRuleService;

    EscalationSettingsProvider(BusinessRuleService businessRuleService) {
        this.businessRuleService = businessRuleService;
    }

    @Override public String id() { return "escalation.settings"; }
    @Override public String title() { return "Configured escalation times"; }
    @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.values()); }
    @Override public Set<String> modules() { return Set.of("approvals", "eod", "status-report"); }

    /** Pinned: otherwise the eod / clarification / approvals families can fill the 3 slots and the assistant quotes the 48-hour default. */
    @Override public boolean pinned() { return true; }

    @Override
    public Optional<String> fetch(AssistantRequestContext context) {
        BusinessRuleConfigDto c = businessRuleService.getConfig();
        return Optional.of(text(c.escalationSlaHours(), c.statusReportEscalationSlaHours()));
    }

    static String text(Integer eodHours, Integer statusReportHours) {
        return "These are the escalation times configured right now in Business Rules; use these figures, not any default quoted elsewhere. "
                + "EOD: " + describe(eodHours, "a Team Lead's pending EOD approval") + " "
                + "Status Reports: " + describe(statusReportHours, "a submitted Status Report");
    }

    private static String describe(Integer hours, String what) {
        if (hours == null || hours <= 0) return "escalation is switched off, so " + what + " is never escalated to the PM.";
        return what + " escalates to the PM after " + hours + (hours == 1 ? " hour" : " hours") + " without a decision.";
    }
}
