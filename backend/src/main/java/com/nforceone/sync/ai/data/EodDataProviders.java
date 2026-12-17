package com.nforceone.sync.ai.data;

import com.nforceone.sync.ai.contract.AssistantRequestContext;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.eod.EodClarificationService;
import com.nforceone.sync.eod.EodService;
import com.nforceone.sync.eod.dto.EodEntryDto;
import com.nforceone.sync.eod.dto.EodInboxItemDto;
import com.nforceone.sync.eod.dto.TimeAdjustmentContextDto;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * EOD-related live-data providers. Every {@code fetch} calls exactly one existing Sync service
 * method with only the caller's own email/id from {@code context} — never a parameter that could
 * name someone else (see {@code DataProviderSafetyTest}).
 */
final class EodDataProviders {

    private EodDataProviders() {
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    @Component
    static class EodTodayProvider implements AssistantDataProvider {
        private final EodService eodService;
        private final BusinessClock clock;

        EodTodayProvider(EodService eodService, BusinessClock clock) {
            this.eodService = eodService;
            this.clock = clock;
        }

        @Override public String id() { return "eod.today"; }
        @Override public String title() { return "Today's EOD status"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.EMPLOYEE); }
        @Override public Set<String> modules() { return Set.of("eod"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            LocalDate today = clock.today();
            List<EodEntryDto> entries = eodService.listEntries(null, today, today, false, context.email());
            if (entries.isEmpty()) {
                return Optional.of("Checked today's record (" + today.format(DATE) + "): no EOD entry has been logged for today yet.");
            }
            EodEntryDto entry = entries.get(0);
            return Optional.of("Checked today's record (" + today.format(DATE) + "): the EOD entry status is " + entry.status() + ".");
        }
    }

    @Component
    static class EodRecentProvider implements AssistantDataProvider {
        private final EodService eodService;
        private final BusinessClock clock;

        EodRecentProvider(EodService eodService, BusinessClock clock) {
            this.eodService = eodService;
            this.clock = clock;
        }

        @Override public String id() { return "eod.recent"; }
        @Override public String title() { return "Recent EOD activity (last 14 days)"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.EMPLOYEE); }
        @Override public Set<String> modules() { return Set.of("eod"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            LocalDate to = clock.today();
            LocalDate from = to.minusDays(14);
            List<EodEntryDto> entries = eodService.listEntries(null, from, to, true, context.email());
            if (entries.isEmpty()) {
                return Optional.empty();
            }
            var byStatus = entries.stream().collect(Collectors.groupingBy(EodEntryDto::status, Collectors.counting()));
            String counts = byStatus.entrySet().stream()
                    .map(e -> e.getValue() + " " + e.getKey())
                    .collect(Collectors.joining(", "));
            return Optional.of("History only, not today's status. In the last 14 days (" + from.format(DATE) + " to " + to.format(DATE) + "): " + counts + ". Never infer today's EOD status from this; use the \"Today's EOD status\" section.");
        }
    }

    @Component
    static class EodTimeAdjustmentProvider implements AssistantDataProvider {
        private final EodService eodService;
        private final BusinessClock clock;

        EodTimeAdjustmentProvider(EodService eodService, BusinessClock clock) {
            this.eodService = eodService;
            this.clock = clock;
        }

        @Override public String id() { return "eod.time-adjustment"; }
        @Override public String title() { return "Time adjustment budget"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.EMPLOYEE); }
        @Override public Set<String> modules() { return Set.of("eod"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            TimeAdjustmentContextDto ctx = eodService.getTimeAdjustmentContext(clock.today(), context.email());
            if (!ctx.shiftAssigned()) {
                return Optional.of("No shift is assigned, so time adjustments are not available.");
            }
            long remaining = Math.max(0, ctx.monthlyAdjustmentMinutes() - ctx.adjustmentMinutesUsed());
            return Optional.of("Shift: " + ctx.shiftName() + ". Monthly time-adjustment budget: "
                    + ctx.adjustmentMinutesUsed() + " of " + ctx.monthlyAdjustmentMinutes()
                    + " minutes used this month (" + remaining + " remaining).");
        }
    }

    @Component
    static class ClarificationMineProvider implements AssistantDataProvider {
        private final EodClarificationService clarificationService;

        ClarificationMineProvider(EodClarificationService clarificationService) {
            this.clarificationService = clarificationService;
        }

        @Override public String id() { return "clarification.mine"; }
        @Override public String title() { return "My open EOD clarifications"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.EMPLOYEE); }
        @Override public Set<String> modules() { return Set.of("eod"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<EodInboxItemDto> open = clarificationService.listForEmployee(context.email(), true);
            if (open.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(open.size() + " open EOD clarification(s) waiting on a reply, for entry date(s): "
                    + open.stream().limit(5).map(i -> i.entryDate().format(DATE)).collect(Collectors.joining(", ")) + ".");
        }
    }

    @Component
    static class ClarificationLeadProvider implements AssistantDataProvider {
        private final EodClarificationService clarificationService;

        ClarificationLeadProvider(EodClarificationService clarificationService) {
            this.clarificationService = clarificationService;
        }

        @Override public String id() { return "clarification.lead"; }
        @Override public String title() { return "Open EOD clarifications on my team"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(); }
        @Override public Set<String> audienceCapabilities() { return Set.of(CAPABILITY_LEADS_PROJECT); }
        @Override public Set<String> modules() { return Set.of("eod", "approvals"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<EodInboxItemDto> open = clarificationService.listForLead(context.email(), true);
            if (open.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(open.size() + " open EOD clarification(s) on your team, awaiting a reply.");
        }
    }

    @Component
    static class ClarificationPmProvider implements AssistantDataProvider {
        private final EodClarificationService clarificationService;

        ClarificationPmProvider(EodClarificationService clarificationService) {
            this.clarificationService = clarificationService;
        }

        @Override public String id() { return "clarification.pm"; }
        @Override public String title() { return "Open EOD clarifications on my projects"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.PM); }
        @Override public Set<String> modules() { return Set.of("eod", "approvals"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<EodInboxItemDto> open = clarificationService.listForPm(context.email(), true);
            if (open.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(open.size() + " open EOD clarification(s) on your projects, awaiting a reply.");
        }
    }
}
