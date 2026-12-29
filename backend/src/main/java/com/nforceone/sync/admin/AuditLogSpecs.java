package com.nforceone.sync.admin;

import com.nforceone.sync.auth.AuditLog;
import jakarta.persistence.criteria.JoinType;
import org.springframework.data.jpa.domain.Specification;

import java.time.OffsetDateTime;
import java.util.List;

public final class AuditLogSpecs {

    private AuditLogSpecs() {}

    public static Specification<AuditLog> entityTypeIs(String entityType) {
        return (root, query, cb) ->
                entityType == null ? null : cb.equal(root.get("entityType"), entityType);
    }

    /** One stored action, or several separated by commas (SYNC-931: "Approve" is EOD_APPROVED for the project form and PLAIN_LOG_APPROVED for the Daily Log). */
    public static Specification<AuditLog> actionIs(String action) {
        return (root, query, cb) -> {
            if (action == null || action.isBlank()) return null;
            List<String> actions = java.util.Arrays.stream(action.split(",")).map(String::trim).filter(a -> !a.isEmpty()).toList();
            if (actions.isEmpty()) return null;
            return actions.size() == 1 ? cb.equal(root.get("action"), actions.get(0)) : root.get("action").in(actions);
        };
    }

    public static Specification<AuditLog> actorIdIs(Long actorId) {
        return (root, query, cb) ->
                actorId == null ? null : cb.equal(root.get("actor").get("id"), actorId);
    }

    public static Specification<AuditLog> actorNameContains(String actorName) {
        return (root, query, cb) -> {
            if (actorName == null || actorName.isBlank()) return null;
            return cb.like(
                cb.lower(root.join("actor", JoinType.LEFT).<String>get("fullName")),
                "%" + actorName.toLowerCase() + "%"
            );
        };
    }

    public static Specification<AuditLog> occurredAfter(OffsetDateTime from) {
        return (root, query, cb) ->
                from == null ? null : cb.greaterThanOrEqualTo(root.get("occurredAt"), from);
    }

    public static Specification<AuditLog> occurredBefore(OffsetDateTime to) {
        return (root, query, cb) ->
                to == null ? null : cb.lessThanOrEqualTo(root.get("occurredAt"), to);
    }

    /**
     * Splits the STATUS_CHANGE action into Activate/Deactivate for the Audit Log's Action filter
     * and KPI strip — STATUS_CHANGE itself doesn't say which direction, only after_value's
     * {@code status} field does (see UserService/BusinessRuleService's writeAudit calls).
     */
    public static Specification<AuditLog> afterStatusIs(String status) {
        return (root, query, cb) -> {
            if (status == null || status.isBlank()) return null;
            var afterStatus = cb.function("jsonb_extract_path_text", String.class, root.get("afterValue"), cb.literal("status"));
            return cb.equal(afterStatus, status);
        };
    }

    /**
     * Matches audit rows whose before/after JSON carries a "name" field equal to one of the given
     * values — the {@code {"name": ..., "value": ...}} shape written by BusinessRuleService's
     * ruleSnapshot(). Lets a caller (e.g. one Business Rules section) ask for its own latest audit
     * row directly, instead of paging through a shared, unfiltered list hoping its row is still
     * within the window.
     */
    public static Specification<AuditLog> entityNameIn(List<String> names) {
        return (root, query, cb) -> {
            if (names == null || names.isEmpty()) return null;
            var beforeName = cb.function("jsonb_extract_path_text", String.class, root.get("beforeValue"), cb.literal("name"));
            var afterName  = cb.function("jsonb_extract_path_text", String.class, root.get("afterValue"),  cb.literal("name"));
            return cb.or(beforeName.in(names), afterName.in(names));
        };
    }
}
