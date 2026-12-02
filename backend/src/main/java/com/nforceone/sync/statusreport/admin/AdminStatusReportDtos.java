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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Filters(Long project, Long poc, Long tl, Long pm, String state, String from, String to, String q) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExportRequest(String type, String format, String scope, List<Long> reportIds, Filters filters) {}
}
