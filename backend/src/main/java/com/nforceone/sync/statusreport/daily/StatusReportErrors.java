package com.nforceone.sync.statusreport.daily;

import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

/** The one JSON shape every Status Report controller answers a {@link StatusReportRejection} with. */
public final class StatusReportErrors {

    private StatusReportErrors() {}

    /** {"error": message, "reason": code} plus "issues" (422), "rules" (409) and, for a duplicate, "existingReportId". */
    public static ResponseEntity<Map<String, Object>> body(StatusReportRejection ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", ex.getReason());
        body.put("reason", ex.getCode());
        if (ex.getIssues() != null) body.put("issues", ex.getIssues());
        if (ex.getRules() != null) body.put("rules", ex.getRules());
        if (ex.getExistingReportId() != null) body.put("existingReportId", ex.getExistingReportId());
        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }
}
