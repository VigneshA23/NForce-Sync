package com.nforceone.sync.eod;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SYNC-931: the {@code after_value} of an EOD lifecycle row in the Admin Audit Log (entity {@code EOD_ENTRY}). The Audit Log page reads
 * {@code employeeName} and {@code entryDate} from it to word the row ("Approved Jane's EOD entry, 2026-12-01"), so every EOD action writes the
 * same shape. The acting user and the time are the row's own actor and timestamp.
 */
public final class EodAuditPayload {

    /** Actions written for the project (task) form; the Daily Log keeps its existing PLAIN_LOG_* names, which the page words the same way. */
    public static final String SUBMITTED = "EOD_SUBMITTED";
    public static final String RESUBMITTED = "EOD_RESUBMITTED";
    public static final String APPROVED = "EOD_APPROVED";
    public static final String REJECTED = "EOD_REJECTED";
    public static final String CLARIFICATION_REQUESTED = "EOD_CLARIFICATION_REQUESTED";
    public static final String CLARIFICATION_REPLIED = "EOD_CLARIFICATION_REPLIED";
    public static final String CLARIFICATION_RESOLVED = "EOD_CLARIFICATION_RESOLVED";

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private EodAuditPayload() {}

    public static String of(EodEntry entry, String projectName, Long pieceId, String comment) {
        return of(entry, null, projectName, pieceId, comment);
    }

    /** {@code projectId} lets the Status Report Audit page filter an EOD row by project; absent for an action that is about the whole entry. */
    public static String of(EodEntry entry, Long projectId, String projectName, Long pieceId, String comment) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeName", entry.getEmployee() != null ? entry.getEmployee().getFullName() : null);
        m.put("entryDate", String.valueOf(entry.getEntryDate()));
        if (projectId != null) m.put("projectId", projectId);
        if (projectName != null) m.put("projectName", projectName);
        if (pieceId != null) m.put("pieceId", pieceId);
        if (comment != null && !comment.isBlank()) m.put("comment", comment);
        return MAPPER.writeValueAsString(m);
    }
}
