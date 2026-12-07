package com.nforceone.sync.statusreport.daily;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * A Status Report request refused for a reason the caller can act on. 422 {@code VALIDATION} carries every {@code issues} entry;
 * 409 {@code RULES} carries every {@code rules} entry; 409 {@code STALE_VERSION}, {@code BAD_STATE}, {@code SUPERSEDED},
 * {@code DUPLICATE_CONTENT} carry just the message. The controller turns it into
 * {@code {"error": message, "reason": code, "issues": [...] | "rules": [...]}}.
 */
public class StatusReportRejection extends ResponseStatusException {

    private final String code;
    private final transient List<?> issues;
    private final transient List<?> rules;
    private final transient Long existingReportId;

    private StatusReportRejection(HttpStatus status, String code, String message, List<?> issues, List<?> rules, Long existingReportId) {
        super(status, message);
        this.code = code;
        this.issues = issues;
        this.rules = rules;
        this.existingReportId = existingReportId;
    }

    public static StatusReportRejection validation(List<DailyReportIssue> issues) {
        String first = issues.isEmpty() ? "The report has problems." : issues.get(0).message();
        return new StatusReportRejection(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", first, issues, null, null);
    }

    public static StatusReportRejection rules(List<DailyReportRules.RuleIssue> rules) {
        return new StatusReportRejection(HttpStatus.CONFLICT, "RULES", rules.get(0).message(), null, rules, rules.get(0).existingReportId());
    }

    public static StatusReportRejection conflict(String code, String message) {
        return new StatusReportRejection(HttpStatus.CONFLICT, code, message, null, null, null);
    }

    public static StatusReportRejection conflict(String code, String message, Long existingReportId) {
        return new StatusReportRejection(HttpStatus.CONFLICT, code, message, null, null, existingReportId);
    }

    public static StatusReportRejection unprocessable(String code, String message) {
        return new StatusReportRejection(HttpStatus.UNPROCESSABLE_ENTITY, code, message, null, null, null);
    }

    public String getCode() { return code; }
    public List<?> getIssues() { return issues; }
    public List<?> getRules() { return rules; }
    public Long getExistingReportId() { return existingReportId; }
}
