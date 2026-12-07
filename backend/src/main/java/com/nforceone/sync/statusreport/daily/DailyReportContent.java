package com.nforceone.sync.statusreport.daily;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What "the same content" means for the identical-content check, and the other content helpers ("Use as new", the title).
 *
 * <h3>What the identical-content check compares</h3>
 * {@link #hash} is the SHA-256 of a canonical text of EVERYTHING the person typed EXCEPT the report date: sprint number, sprint
 * start and end, Prepared by, Reviewed by, Today's status, Summary, Scope, Dev Summary, QA Summary, every Test execution row, the
 * Defects row, every Blocker row and every Plan item. Nothing else goes in: not the project (the comparison is already inside one
 * project), the owner, the ids, the timestamps, the version or the state.
 * Canonical form, so cosmetic differences do not hide a copy: text is trimmed with runs of white space collapsed to one space;
 * a value that is a number is compared as that number ("05", "5" and "5.0" are the same); blank values and wholly blank rows
 * disappear; the sprint number is the number ("Sprint 3" = "3"); keys are sorted, so field order never matters.
 *
 * <p>The service compares that hash only with OTHER, LIVE (not superseded) reports of the SAME project that are SUBMITTED or
 * APPROVED. A draft or a sent-back report is never compared - it is not information that was filed - and a superseded report
 * is out of play. So a new POC who copies a previous POC's sent-back report is never blocked by it.
 */
public final class DailyReportContent {

    private DailyReportContent() {}

    public static String hash(DailyReportBody b) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical(b).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The canonical text itself (exposed so the test can show exactly what is compared). */
    public static String canonical(DailyReportBody b) {
        Map<String, Object> m = new TreeMap<>();
        Integer sprint = DailyReportValidator.parseSprint(b.sprint());
        put(m, "sprint", sprint != null ? sprint : norm(b.sprint()));
        put(m, "sprintStart", norm(b.sprintStart()));
        put(m, "sprintEnd", norm(b.sprintEnd()));
        put(m, "preparedBy", norm(b.preparedBy()));
        put(m, "reviewedBy", norm(b.reviewedBy()));
        put(m, "status", norm(b.status()));
        put(m, "summary", norm(b.summary()));
        put(m, "scope", norm(b.scope()));
        put(m, "devSummary", norm(b.devSummary()));
        put(m, "qaSummary", norm(b.qaSummary()));

        List<Object> tests = new ArrayList<>();
        for (DailyReportBody.TestRow r : b.testsOrEmpty()) {
            if (r == null) continue;
            Map<String, Object> row = new TreeMap<>();
            put(row, "module", norm(r.module())); put(row, "planned", norm(r.planned())); put(row, "executed", norm(r.executed()));
            put(row, "passed", norm(r.passed())); put(row, "failed", norm(r.failed())); put(row, "blocked", norm(r.blocked()));
            put(row, "remarks", norm(r.remarks()));
            if (!row.isEmpty()) tests.add(row);
        }
        put(m, "tests", tests.isEmpty() ? null : tests);

        DailyReportBody.Defects d = b.defectsOrEmpty();
        Map<String, Object> defects = new TreeMap<>();
        put(defects, "raised", norm(d.raised())); put(defects, "closed", norm(d.closed())); put(defects, "open", norm(d.open()));
        put(defects, "critHigh", norm(d.critHigh())); put(defects, "comments", norm(d.comments()));
        put(m, "defects", defects.isEmpty() ? null : defects);

        List<Object> blockers = new ArrayList<>();
        for (DailyReportBody.BlockerRow r : b.blockersOrEmpty()) {
            if (r == null) continue;
            Map<String, Object> row = new TreeMap<>();
            put(row, "blocker", norm(r.blocker())); put(row, "owner", norm(r.owner())); put(row, "raisedOn", norm(r.raisedOn()));
            put(row, "status", norm(r.status())); put(row, "notes", norm(r.notes()));
            if (!row.isEmpty()) blockers.add(row);
        }
        put(m, "blockers", blockers.isEmpty() ? null : blockers);

        List<Object> plan = new ArrayList<>();
        for (String p : b.planOrEmpty()) {
            Object n = norm(p);
            if (n != null) plan.add(n);
        }
        put(m, "plan", plan.isEmpty() ? null : plan);
        return write(m);
    }

    /** Trim, collapse white space, and read a plain number as a number; null when blank. */
    static Object norm(String v) {
        if (v == null) return null;
        String t = v.trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) return null;
        if (t.matches("^-?\\d+(\\.\\d+)?$")) {
            BigDecimal n = new BigDecimal(t).stripTrailingZeros();
            return n.scale() < 0 ? n.setScale(0) : n;
        }
        return t;
    }

    private static void put(Map<String, Object> m, String k, Object v) {
        if (v != null) m.put(k, v);
    }

    private static String write(Object o) {
        StringBuilder sb = new StringBuilder();
        write(o, sb);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(Object o, StringBuilder sb) {
        if (o instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) map).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                quote(e.getKey(), sb);
                sb.append(':');
                write(e.getValue(), sb);
            }
            sb.append('}');
        } else if (o instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                write(list.get(i), sb);
            }
            sb.append(']');
        } else if (o instanceof BigDecimal n) {
            sb.append(n.toPlainString());
        } else {
            quote(String.valueOf(o), sb);
        }
    }

    private static void quote(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\');
            sb.append(c);
        }
        sb.append('"');
    }

    /* ------------------------------------------------------------------------------------------ "Use as new" */

    /**
     * A copy of a saved report to start a new one from: keeps the structure and the stable values (project, sprint, Prepared by,
     * Reviewed by, Scope, test rows, defects row, blockers, plan) and CLEARS the time-specific ones the checkpoint marks
     * resetOnCopy: Date, Today's status, Summary, Dev Summary, QA Summary. (Sprint-closed fields do not exist in Phase 1.)
     */
    public static DailyReportBody copyForReuse(DailyReportBody b) {
        return new DailyReportBody(b.projectId(), b.sprint(), b.sprintStart(), b.sprintEnd(), null, b.preparedBy(), b.reviewedBy(),
                null, null, b.scope(), null, null, b.tests(), b.defects(), b.blockers(), b.plan(), null);
    }

    /**
     * "Clone": a copy of a saved Daily report with EVERYTHING kept (sprint, status, summaries, scope, test rows, defects, blockers, plan)
     * except the date, which the POC picks for the new report. Nobody retypes what is still true; the identical-content check at submit
     * still makes them update it with the new day's real information.
     */
    public static DailyReportBody cloneOf(DailyReportBody b) {
        return new DailyReportBody(b.projectId(), b.sprint(), b.sprintStart(), b.sprintEnd(), null, b.preparedBy(), b.reviewedBy(),
                b.status(), b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), null);
    }

    /** "Daily - Sync - 25-11-2026" (the date as Sync writes dates), or "Daily - Sync" while the date is not typed yet. */
    public static String title(String projectName, String isoDate) {
        return isoDate == null ? "Daily - " + projectName : "Daily - " + projectName + " - " + DailyReportRules.dmy(isoDate);
    }

    /** The two parts of a dated Daily title; see {@link #parseTitle}. */
    public record TitleParts(String project, String date) {}

    private static final java.util.regex.Pattern DATED_TITLE =
            java.util.regex.Pattern.compile("^Daily - (.+) - ([0-9]{1,2}-[0-9]{1,2}-[0-9]{4})$");

    /**
     * The inverse of {@link #title} for a dated report: "Daily - Sync - 25-11-2026" gives project "Sync" and date "25-11-2026".
     * Empty for anything else (a Weekly title, a title with no date yet), so a notice can fall back to naming the title as it is.
     */
    public static java.util.Optional<TitleParts> parseTitle(String title) {
        if (title == null) return java.util.Optional.empty();
        var m = DATED_TITLE.matcher(title);
        return m.matches() ? java.util.Optional.of(new TitleParts(m.group(1), m.group(2))) : java.util.Optional.empty();
    }
}
