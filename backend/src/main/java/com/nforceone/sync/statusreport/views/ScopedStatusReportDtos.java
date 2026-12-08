package com.nforceone.sync.statusreport.views;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Wire shapes of the Team Lead and PM "Status Reports" pages (Daily reports of the projects the caller leads or manages). Times are UTC instants; the page shows IST. */
public final class ScopedStatusReportDtos {

    private ScopedStatusReportDtos() {}

    /** The state filters the pages offer. PENDING = still waiting (with the TL, the PM or escalated). REJECTED = sent back. */
    public static final List<String> STATES = List.of("PENDING", "ESCALATED", "APPROVED", "REJECTED");

    /** The mutually exclusive buckets (their sum is every listed report). */
    public static final List<String> BUCKETS = List.of("PENDING_TL", "PENDING_PM", "ESCALATED", "APPROVED", "REJECTED");

    /**
     * One submitted-or-later Daily report. {@code decidedByRole} is "TL" or "PM" (the capacity the decision was made in). {@code canDecide}
     * is the server's answer for THIS viewer; the page shows its Review button only when it is true.
     */
    public record Row(long id, long projectId, String projectName, long pocId, String pocName, LocalDate reportDate, String state,
                      Instant submittedAt, String decidedByName, String decidedByRole, Instant decidedAt, String rejectionComment,
                      boolean canDecide) {}

    public record Option(Long id, String name) {}

    public record Options(List<Option> projects, List<Option> pocs) {}

    /** {@code counts} ignore the state filter itself. */
    public record ListResponse(String role, List<Row> rows, Map<String, Integer> counts, Options options, boolean truncated) {}

    /** The list filters; {@code from} / {@code to} are ISO dates (yyyy-MM-dd). */
    public record Filters(Long project, Long poc, String state, String from, String to) {}
}
