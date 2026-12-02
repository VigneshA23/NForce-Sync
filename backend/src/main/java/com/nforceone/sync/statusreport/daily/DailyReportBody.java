package com.nforceone.sync.statusreport.daily;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * What the Daily Report form sends and receives. Every scalar is a String on purpose: a half-typed or malformed value is then
 * reported by {@link DailyReportValidator} as a readable issue ("Planned must be a whole number of 0 or more") instead of a
 * Jackson 400, and a draft can be saved half-filled. Numbers sent as JSON numbers are coerced to text by Jackson.
 *
 * <p>All of it is PLAIN TEXT: the server never interprets it as markup and the page renders it as text.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DailyReportBody(
        Long projectId,
        String sprint,
        String sprintStart,
        String sprintEnd,
        String date,
        String preparedBy,
        String reviewedBy,
        String status,
        String summary,
        String scope,
        String devSummary,
        String qaSummary,
        List<TestRow> tests,
        Defects defects,
        List<BlockerRow> blockers,
        List<String> plan,
        /** Only for an edit: the version the caller read. A stale value is a 409. */
        Long expectedVersion) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TestRow(String module, String planned, String executed, String passed, String failed, String blocked, String remarks) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Defects(String raised, String closed, String open, String critHigh, String comments) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BlockerRow(String blocker, String owner, String raisedOn, String status, String notes) {}

    public List<TestRow> testsOrEmpty() { return tests == null ? List.of() : tests; }
    public List<BlockerRow> blockersOrEmpty() { return blockers == null ? List.of() : blockers; }
    public List<String> planOrEmpty() { return plan == null ? List.of() : plan; }
    public Defects defectsOrEmpty() { return defects == null ? new Defects(null, null, null, null, null) : defects; }

    /** A copy carrying the version the caller read (an edit sends it back). */
    public DailyReportBody withExpected(Long version) {
        return new DailyReportBody(projectId, sprint, sprintStart, sprintEnd, date, preparedBy, reviewedBy, status, summary,
                scope, devSummary, qaSummary, tests, defects, blockers, plan, version);
    }

    /** A copy with Prepared by and Reviewed by replaced: the server fills both, whatever the client sent. */
    public DailyReportBody withPeople(String newPreparedBy, String newReviewedBy) {
        return new DailyReportBody(projectId, sprint, sprintStart, sprintEnd, date, newPreparedBy, newReviewedBy, status, summary,
                scope, devSummary, qaSummary, tests, defects, blockers, plan, expectedVersion);
    }

    /** A copy with the date replaced (used by tests and by "Use as new"). */
    public DailyReportBody withDate(String newDate) {
        return new DailyReportBody(projectId, sprint, sprintStart, sprintEnd, newDate, preparedBy, reviewedBy, status, summary,
                scope, devSummary, qaSummary, tests, defects, blockers, plan, expectedVersion);
    }
}
