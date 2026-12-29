package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Entry;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Filters;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Option;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Summary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Read-only queries behind the Status Report Audit page. Nothing here writes, and no table is added: the trail is two existing sources
 * merged on read.
 * <ul>
 *   <li>{@code status_report_event}: submit, approve, send back, escalate and the rest, written by the report services in the same
 *       transaction as the change.</li>
 *   <li>{@code audit_log} rows with action {@code STATUS_REPORT_POC_CHANGED}: a POC assignment, written by {@code PocWriter}.</li>
 * </ul>
 * RESUBMIT is worked out here, not stored: the second and later SUBMIT of one report. Every entry has an actor and a project, and a
 * report date when it is about one report.
 */
@Repository
public class StatusReportAuditRepository {

    /**
     * The merged trail with the shown action already decided, so the filters and the counts use the same word as the rows. The window
     * function runs over the WHOLE event table (before any filter), so a resubmit stays a resubmit whatever the filters are.
     */
    private static final String TRAIL = "WITH trail AS ("
            + " SELECT 'E' || e.id AS id, e.at AS at, "
            + "  CASE WHEN e.action = 'SUBMIT' AND e.report_id IS NOT NULL "
            + "            AND ROW_NUMBER() OVER (PARTITION BY e.report_id, e.action ORDER BY e.at, e.id) > 1 THEN 'RESUBMIT' "
            + "       WHEN e.action = 'CREATE' THEN 'CREATE' WHEN e.action = 'CLONE' THEN 'CLONE' WHEN e.action = 'SUBMIT' THEN 'SUBMIT' WHEN e.action = 'APPROVE' THEN 'APPROVE' WHEN e.action = 'SEND_BACK' THEN 'REJECT' "
            + "       WHEN e.action = 'ESCALATE' THEN 'ESCALATE' WHEN e.action = 'WITHDRAW' THEN 'WITHDRAW' ELSE 'OTHER' END AS action, "
            + "  e.action AS raw_action, e.project_id AS project_id, e.report_id AS report_id, e.actor_id AS actor_id, "
            + "  (e.capacity = 'system') AS by_system, e.detail AS details, 'STATUS_REPORT' AS kind, NULL::date AS eod_date "
            + " FROM status_report_event e "
            + " UNION ALL "
            + " SELECT 'A' || a.id, a.occurred_at, 'POC_ASSIGNED', a.action, a.entity_id, NULL::bigint, a.actor_id, FALSE, "
            + "  'POC changed from ' || COALESCE(NULLIF(a.before_value::jsonb ->> 'statusReportPocName', ''), 'nobody') || ' to '"
            + "  || COALESCE(NULLIF(a.after_value::jsonb ->> 'statusReportPocName', ''), 'nobody') "
            + "  || CASE WHEN COALESCE(a.after_value::jsonb ->> 'reason', 'MANUAL') = 'MANUAL' THEN '' "
            + "          ELSE ' (' || (a.after_value::jsonb ->> 'reason') || ')' END, 'STATUS_REPORT', NULL::date "
            + " FROM audit_log a WHERE a.entity_type = 'PROJECT' AND a.action = 'STATUS_REPORT_POC_CHANGED'"
            // SYNC-931: the EOD lifecycle rows the EOD services write to audit_log (entity EOD_ENTRY). The Daily Log keeps its PLAIN_LOG_* names; the
            // first of its submits is a submit, a later one a resubmit. A row with no project (a whole-entry submit) still shows, with no project name.
            + " UNION ALL "
            + " SELECT 'O' || a.id, a.occurred_at, "
            + "  CASE a.action WHEN 'EOD_SUBMITTED' THEN 'SUBMIT' WHEN 'EOD_RESUBMITTED' THEN 'RESUBMIT' "
            + "       WHEN 'PLAIN_LOG_SUBMITTED' THEN CASE WHEN ROW_NUMBER() OVER (PARTITION BY a.entity_id, a.action ORDER BY a.occurred_at, a.id) > 1 THEN 'RESUBMIT' ELSE 'SUBMIT' END "
            + "       WHEN 'EOD_APPROVED' THEN 'APPROVE' WHEN 'PLAIN_LOG_APPROVED' THEN 'APPROVE' "
            + "       WHEN 'EOD_REJECTED' THEN 'REJECT' WHEN 'PLAIN_LOG_REJECTED' THEN 'REJECT' ELSE 'CLARIFICATION' END, "
            + "  a.action, NULLIF(a.after_value::jsonb ->> 'projectId', '')::bigint, NULL::bigint, a.actor_id, FALSE, "
            + "  COALESCE(NULLIF(a.after_value::jsonb ->> 'employeeName', ''), 'An employee') || ' (EOD entry)' "
            + "  || COALESCE(' (' || NULLIF(a.after_value::jsonb ->> 'comment', '') || ')', ''), "
            + "  'EOD', COALESCE(NULLIF(a.after_value::jsonb ->> 'entryDate', ''), NULLIF(a.after_value::jsonb ->> 'date', ''))::date "
            + " FROM audit_log a WHERE a.entity_type = 'EOD_ENTRY' AND a.action IN ('EOD_SUBMITTED', 'EOD_RESUBMITTED', 'EOD_APPROVED', 'EOD_REJECTED', "
            + "  'PLAIN_LOG_SUBMITTED', 'PLAIN_LOG_APPROVED', 'PLAIN_LOG_REJECTED', 'EOD_CLARIFICATION_REQUESTED', 'EOD_CLARIFICATION_REPLIED', 'EOD_CLARIFICATION_RESOLVED')"
            + ") ";

    private static final String JOINED = " FROM trail t LEFT JOIN project p ON p.id = t.project_id "
            + "LEFT JOIN status_report r ON r.id = t.report_id LEFT JOIN app_user u ON u.id = t.actor_id ";

    /** "System" for an automatic action (the actor column then only records who it concerned). */
    private static final String ACTOR_NAME = "CASE WHEN t.by_system THEN 'System' ELSE u.full_name END";

    private final JdbcTemplate jdbc;

    public StatusReportAuditRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static void where(Filters f, StringBuilder sql, List<Object> args) {
        sql.append(" WHERE TRUE");
        if (f == null) return;
        if (f.project() != null) { sql.append(" AND t.project_id = ?"); args.add(f.project()); }
        if (f.action() != null && !f.action().isBlank()) { sql.append(" AND t.action = ?"); args.add(f.action()); }
        if (f.type() != null && !f.type().isBlank()) { sql.append(" AND t.kind = ?"); args.add(f.type()); }
        if (f.actorName() != null && !f.actorName().isBlank()) {
            String like = "%" + f.actorName().trim().toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND LOWER(COALESCE(").append(ACTOR_NAME).append(", '')) LIKE ? ESCAPE '!'");
            args.add(like);
        }
        if (f.from() != null) { sql.append(" AND t.at >= ?"); args.add(OffsetDateTime.ofInstant(f.from(), ZoneOffset.UTC)); }
        if (f.to() != null) { sql.append(" AND t.at <= ?"); args.add(OffsetDateTime.ofInstant(f.to(), ZoneOffset.UTC)); }
    }

    public int count(Filters f) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(TRAIL).append("SELECT COUNT(*)").append(JOINED);
        where(f, sql, args);
        Integer n = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    public List<Entry> page(Filters f, boolean newestFirst, int offset, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(TRAIL).append("SELECT t.id, t.at, t.action, t.raw_action, t.project_id, p.name, t.report_id, "
                + "CASE WHEN t.kind = 'EOD' THEN 'EOD' ELSE r.report_type END, r.period_start, COALESCE(r.period_date, t.eod_date), t.actor_id, ").append(ACTOR_NAME).append(", CASE WHEN t.by_system THEN NULL ELSE u.role END, t.details").append(JOINED);
        where(f, sql, args);
        String dir = newestFirst ? "DESC" : "ASC";   // a constant, never request text
        sql.append(" ORDER BY t.at ").append(dir).append(", t.id ").append(dir).append(" LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), (rs, i) -> map(rs), args.toArray());
    }

    /** Tile counts for the same filters. A resubmit counts as submitted; everything not named is other. */
    public Summary summary(Filters f) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(TRAIL).append("SELECT t.action, COUNT(*)").append(JOINED);
        where(f, sql, args);
        sql.append(" GROUP BY t.action");
        int[] c = new int[9];   // poc, created, cloned, submitted, withdrawn, approved, rejected, escalated, other
        jdbc.query(sql.toString(), rs -> {
            int n = rs.getInt(2);
            switch (rs.getString(1)) {
                case "POC_ASSIGNED" -> c[0] += n;
                case "CREATE" -> c[1] += n;
                case "CLONE" -> c[2] += n;
                case "SUBMIT", "RESUBMIT" -> c[3] += n;     // CLARIFICATION falls to "other"
                case "WITHDRAW" -> c[4] += n;
                case "APPROVE" -> c[5] += n;
                case "REJECT" -> c[6] += n;
                case "ESCALATE" -> c[7] += n;
                default -> c[8] += n;
            }
        }, args.toArray());
        return new Summary(c[0] + c[1] + c[2] + c[3] + c[4] + c[5] + c[6] + c[7] + c[8], c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8]);
    }

    /** Dropdown choices: the projects that have at least one entry, unaffected by the current filters. */
    public List<Option> projects() {
        return jdbc.query(TRAIL + "SELECT DISTINCT p.id, p.name" + JOINED + " WHERE p.id IS NOT NULL ORDER BY p.name",
                (rs, i) -> new Option(rs.getLong(1), rs.getString(2)));
    }

    private static Entry map(ResultSet rs) throws SQLException {
        return new Entry(rs.getString(1), instant(rs, 2), rs.getString(3), rs.getString(4), (Long) rs.getObject(5), rs.getString(6),
                (Long) rs.getObject(7), rs.getString(8), rs.getObject(9, LocalDate.class), rs.getObject(10, LocalDate.class),
                (Long) rs.getObject(11), rs.getString(12), AdminStatusReportRepository.roleLabel(rs.getString(13)), rs.getString(14));
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
