package com.nforceone.sync.statusreport.admin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Wire shapes of the Admin / Super Admin "Status Reports" page. Times are UTC instants; the page and the exports show IST. */
public final class AdminStatusReportDtos {

    private AdminStatusReportDtos() {}

    /** The states the page shows. PENDING = SUBMITTED, REJECTED = SENT_BACK. ESCALATED has no source yet (no TL step exists). */
    public static final List<String> STATES = List.of("PENDING", "ESCALATED", "APPROVED", "REJECTED");

    /** {@code periodStart} / {@code periodDate}: the same day for a Daily report; Monday / Friday of the week for a Weekly one. */
    public record Row(long id, long projectId, String projectName, String tlName, String pmName, long pocId, String pocName,
                      LocalDate periodStart, LocalDate periodDate, String state, String decidedByName, String decidedByRole, Instant decidedAt,
                      String rejectionComment) {}

    public record Option(Long id, String name) {}

    public record Options(List<Option> projects, List<Option> pocs, List<Option> tls, List<Option> pms) {}

    /** {@code counts} ignore the state filter itself; {@code ALL} is their sum. */
    public record ListResponse(String type, List<Row> rows, Map<String, Integer> counts, Options options, boolean escalatedEnabled,
                               boolean truncated, int exportLimit) {}

    /**
     * The list filters. {@code submittedToday}: only reports whose {@code submitted_at} is on today's date in the business zone; it
     * REPLACES the date range ({@code from} / {@code to} are ignored while it is on), exactly as the "Submitted today" summary tile does.
     * {@code todayStart} / {@code todayEnd} are never read from a request: the service fills them from BusinessClock.
     */
    @JsonIgnoreProperties(value = {"todayStart", "todayEnd"}, ignoreUnknown = true)
    public record Filters(Long project, Long poc, Long tl, Long pm, String state, String from, String to, String q,
                          Boolean submittedToday, Instant todayStart, Instant todayEnd) {

        /** The filters of the original page (no "submitted today"). */
        public Filters(Long project, Long poc, Long tl, Long pm, String state, String from, String to, String q) {
            this(project, poc, tl, pm, state, from, to, q, null, null, null);
        }

        public boolean isSubmittedToday() {
            return Boolean.TRUE.equals(submittedToday);
        }

        /** The same filters with the business-day bounds (or none) filled in by the service. */
        public Filters withToday(BusinessDayBounds bounds) {
            return new Filters(project, poc, tl, pm, state, from, to, q, submittedToday,
                    bounds == null ? null : bounds.start(), bounds == null ? null : bounds.end());
        }

        /** The same filters minus the "submitted today" switch (the state tiles count by date range, not by submission day). */
        public Filters withoutSubmittedToday() {
            return new Filters(project, poc, tl, pm, state, from, to, q, null, null, null);
        }

        /** Only "submitted today" and the filters the tile honours: the date range and the state are dropped. */
        public Filters forSubmittedToday(BusinessDayBounds bounds) {
            return new Filters(project, poc, tl, pm, null, null, null, q, true, bounds.start(), bounds.end());
        }
    }

    /** One project that owes today's Daily report and has none submitted, approved or sent back. */
    public record MissingProject(long projectId, String projectName, long pocId, String pocName, String tlName, String pmName) {}

    /** GET /missing-today: the projects behind the "Missing today" tile (a missing report has no row, so this is its list). */
    public record MissingToday(Instant asOf, String zone, boolean workingDay, List<MissingProject> projects) {}

    /**
     * GET /summary (Daily only). {@code submittedToday} ignores the date range; {@code pending} / {@code approved} / {@code rejected}
     * are the list's own counts for the same filters; {@code missingToday} is the size of the missing-today list. {@code escalated} and
     * {@code pendingWithTl} have no source yet (no TL review or escalation step exists) so they are 0; the page shows them only when
     * {@code escalatedEnabled}.
     */
    public record Summary(Instant asOf, String zone, boolean escalatedEnabled, boolean workingDay, int submittedToday, int pending,
                          int approved, int rejected, int escalated, int pendingWithTl, int missingToday) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExportRequest(String type, String format, String scope, List<Long> reportIds, Filters filters) {}
}
