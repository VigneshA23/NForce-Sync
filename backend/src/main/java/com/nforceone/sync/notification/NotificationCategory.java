package com.nforceone.sync.notification;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Groups the free-text {@code notification.type} values into the categories the bell panel
 * filters by. One map drives both the DTO's {@code category} and the list filter, so a tab and the
 * rows under it can never disagree.
 *
 * <p>Any type not listed falls into {@link #ACCOUNT_SYSTEM}; the list filter for that category
 * is "type not in any other category", so a new type shows up there until it is mapped. The
 * frontend mirrors this map in {@code lib/notificationCategories.ts}.
 */
public enum NotificationCategory {
    EOD_STATUS("EOD status"),
    PROJECT_STATUS("Project status"),
    APPROVALS("Approvals"),
    REMINDERS("Reminders"),
    CLARIFICATIONS("Clarifications & blockers"),
    ACCOUNT_SYSTEM("Account & system");

    private final String label;

    NotificationCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    private static final Map<String, NotificationCategory> EXPLICIT = new HashMap<>();

    private static void map(NotificationCategory c, String... types) {
        for (String t : types) EXPLICIT.put(t, c);
    }

    static {
        map(EOD_STATUS, "EOD_SUBMITTED", "EOD_ENTRY", "PLAIN_LOG_SUBMITTED");
        map(APPROVALS, "EOD_APPROVED", "EOD_REJECTED", "EOD_PROJECT_APPROVAL",
                "PLAIN_LOG_APPROVED", "PLAIN_LOG_REJECTED",
                "STATUS_REPORT_APPROVED", "STATUS_REPORT_SENT_BACK",
                "STATUS_REPORT_ESCALATED", "ESCALATION_PM_NOTIFIED", "ESCALATION_LEAD_NOTIFIED");
        map(REMINDERS, "EOD_REMINDER", "STATUS_REPORT_WEEKLY_DUE", "STATUS_REPORT_WEEKLY_LAST_CALL",
                "STATUS_REPORT_DAILY_MISSING", "STATUS_REPORT_POC_NUDGE", "STATUS_REPORT_MISSING_REMINDER");
        map(CLARIFICATIONS, "EOD_CLARIFICATION_REQUESTED", "EOD_CLARIFICATION_REPLY",
                "EOD_CLARIFICATION_RESOLVED", "BLOCKER_REPLY", "BLOCKER_RESOLVED");
        map(PROJECT_STATUS, "STATUS_REPORT_SUBMITTED", "STATUS_REPORT_RESUBMITTED",
                "STATUS_REPORT_NO_PM", "STATUS_REPORT_WITHDRAWN", "STATUS_REPORT_POC_ASSIGNED", "STATUS_REPORT_POC_REMOVED",
                "STATUS_REPORT_POC_CHANGED", "STATUS_REPORT_POC_AUTO_CLEARED", "PROJECT_PM_ASSIGNED", "PROJECT_PM_REMOVED", "PROJECT_LEAD_ASSIGNED", "PROJECT_LEAD_REMOVED");
        // Anything else (ACCOUNT_CREATED, MANAGER_CHANGED, TEAM_MEMBER_*, PASSWORD_RESET, ...)
        // is ACCOUNT_SYSTEM by default.
    }

    public static NotificationCategory of(String type) {
        return type == null ? ACCOUNT_SYSTEM : EXPLICIT.getOrDefault(type, ACCOUNT_SYSTEM);
    }

    /** The explicitly mapped types of this category (empty for {@link #ACCOUNT_SYSTEM}). */
    public Set<String> types() {
        Set<String> out = new LinkedHashSet<>();
        EXPLICIT.forEach((t, c) -> { if (c == this) out.add(t); });
        return Collections.unmodifiableSet(out);
    }

    /** Every explicitly mapped type; the complement of {@link #ACCOUNT_SYSTEM}. */
    public static Set<String> allMappedTypes() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(EXPLICIT.keySet()));
    }

    /** Parses a query-param value ("approvals", "EOD_STATUS"); empty for blank or unknown. */
    public static Optional<NotificationCategory> parse(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String key = raw.trim().toUpperCase().replace('-', '_');
        return Arrays.stream(values()).filter(c -> c.name().equals(key)).findFirst();
    }
}
