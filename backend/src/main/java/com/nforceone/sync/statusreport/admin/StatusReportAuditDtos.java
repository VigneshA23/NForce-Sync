package com.nforceone.sync.statusreport.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Wire shapes of the Admin / Super Admin "Status Report Audit" page. Times are UTC instants; the page shows IST. */
public final class StatusReportAuditDtos {

    private StatusReportAuditDtos() {}

    /**
     * The actions the page shows (what a person did, not the stored word): POC_ASSIGNED, CREATE (a new daily or weekly report was started), CLONE (a new report started as a copy of another), SUBMIT, RESUBMIT (a second or later submit of
     * the same report), APPROVE, REJECT (stored as SEND_BACK), ESCALATE, WITHDRAW (the POC took a submitted report back before it was decided) and OTHER
     * (delete, takeover, excuse, supersede, a skipped escalation).
     */
    public static final List<String> ACTIONS = List.of("POC_ASSIGNED", "CREATE", "CLONE", "SUBMIT", "RESUBMIT", "APPROVE", "REJECT", "ESCALATE", "WITHDRAW", "OTHER");

    /**
     * One audit line. {@code reportType} / {@code periodStart} / {@code periodDate} are null for entries that are not about one report
     * (a POC assignment, an excuse). {@code actorName} is "System" for the automatic escalation. {@code rawAction} is the stored word.
     */
    public record Entry(String id, Instant at, String action, String rawAction, long projectId, String projectName, Long reportId,
                        String reportType, LocalDate periodStart, LocalDate periodDate, Long actorId, String actorName, String actorRole,
                        String details) {}

    /** The page's tile counts for the same filters: they add up to {@code total}. */
    public record Summary(int total, int pocAssigned, int created, int cloned, int submitted, int withdrawn, int approved, int rejected, int escalated, int other) {}

    public record Option(Long id, String name) {}

    public record Page(List<Entry> content, int totalElements, int totalPages, int number, int size, List<Option> projects) {}

    /** The filters. {@code from} / {@code to} are instants; {@code actorName} is a case-insensitive "contains". */
    public record Filters(Long project, String action, String actorName, Instant from, Instant to) {}
}
