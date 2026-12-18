package com.nforceone.sync.eod;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * SYNC-923 (EOD flow): a fingerprint of what the employee wrote in an EOD, so a rejected entry cannot be submitted again unchanged.
 * It covers everything the employee can edit (day type, adjustment, location, plans, remarks, every task or log line) and nothing
 * the system sets (status, timestamps, ids), and ignores surrounding whitespace and the order tasks were typed in.
 *
 * <p>The fingerprint is stored in the audit trail when a manager rejects (see {@link #AUDIT_ACTION}); on submit the entry is
 * compared with the latest one. An entry rejected before this existed has none, so it can still be resubmitted.
 */
public final class EodContent {

    public static final String AUDIT_ENTITY = "EOD_ENTRY";
    public static final String AUDIT_ACTION = "REJECTED_CONTENT_FINGERPRINT";
    public static final String MESSAGE = "This EOD was rejected. Make at least one change to it before submitting it again.";

    private EodContent() {}

    /** The audit log's value column is JSON (jsonb), so the fingerprint is stored as an object, never as a bare string. */
    public static String toAudit(String fingerprint) {
        return "{\"fingerprint\":\"" + fingerprint + "\"}";
    }

    /** The fingerprint inside a stored audit value, or null when it is not one (jsonb may re-space the text, so it is parsed). */
    public static String fromAudit(String stored) {
        if (stored == null) return null;
        try {
            var node = JSON.readTree(stored).get("fingerprint");
            return node == null || node.isNull() ? null : node.asText();
        } catch (Exception e) {
            return null;
        }
    }

    private static final tools.jackson.databind.json.JsonMapper JSON = tools.jackson.databind.json.JsonMapper.builder().build();

    public static String fingerprint(EodEntry e, List<EodLogLine> logLines) {
        StringBuilder sb = new StringBuilder();
        add(sb, e.getDayType());
        add(sb, e.getTimeAdjustmentType());
        add(sb, e.getTimeAdjustmentMinutes());
        add(sb, e.getWeekendWorked());
        add(sb, e.getWorkLocation());
        add(sb, e.getNextDayPlan());
        add(sb, e.getRemarks());
        add(sb, e.getLogSummary());
        add(sb, e.getLogTotalHours());
        add(sb, e.getLogNotes());
        e.getTasks().stream()
                .map(t -> line(t.getProject() == null ? null : t.getProject().getId(), t.getTaskCategory() == null ? null : t.getTaskCategory().getId(),
                        t.getDescription(), t.getHours(), t.getTaskStatus(), t.getBlockerReason(), t.getSupportNeeded()))
                .sorted().forEach(sb::append);
        logLines.stream()
                .sorted(Comparator.comparing((EodLogLine l) -> l.getSortOrder() == null ? 0 : l.getSortOrder()).thenComparing(EodLogLine::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(l -> line("L", l.getCategory() == null ? null : l.getCategory().getId(), l.getDescription(), l.getHours(), l.getTaskStatus(), l.getBlockerReason(), null))
                .forEach(sb::append);
        return sha256(sb.toString());
    }

    private static String line(Object a, Object b, String description, BigDecimal hours, Object status, String blocker, String support) {
        StringBuilder sb = new StringBuilder("|T");
        add(sb, a);
        add(sb, b);
        add(sb, description);
        add(sb, hours);
        add(sb, status);
        add(sb, blocker);
        add(sb, support);
        return sb.append('\n').toString();
    }

    private static void add(StringBuilder sb, Object v) {
        sb.append('\u001f');
        if (v == null) return;
        if (v instanceof BigDecimal d) sb.append(d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString());
        else if (v instanceof String s) sb.append(s.trim());
        else sb.append(v);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
