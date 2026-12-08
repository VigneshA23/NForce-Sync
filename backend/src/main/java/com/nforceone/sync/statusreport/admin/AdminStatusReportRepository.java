package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Option;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Options;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Row;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only queries behind the Admin Status Reports page. Every query starts from the same base ({@link #base}): LIVE reports of ONE
 * type (Daily or Weekly) that have LEFT the draft state (SUBMITTED, APPROVED, SENT_BACK). A draft therefore cannot reach the list, the counts, the dropdowns or an
 * export, whatever the caller sends: the state predicate is part of the SQL, never of the request.
 */
@Repository
public class AdminStatusReportRepository {

    /** The hard ceiling on rows one list call returns; past it the response says it was cut off. */
    public static final int LIST_LIMIT = 5000;

    private static final String FROM = " FROM status_report r JOIN project p ON p.id = r.project_id JOIN app_user u ON u.id = r.owner_id "
            + "LEFT JOIN app_user tl ON tl.id = p.lead_id LEFT JOIN app_user pm ON pm.id = p.pm_id LEFT JOIN app_user d ON d.id = r.decided_by ";

    /**
     * The shared WHERE start for one report type ("DAILY" or "WEEKLY", always a constant from the service, never request text).
     * Every query goes through it, so a Daily page can never see a Weekly row and vice versa.
     */
    public static String base(String reportType) {
        if (!"DAILY".equals(reportType) && !"WEEKLY".equals(reportType)) throw new IllegalArgumentException("report type: " + reportType);
        return " WHERE r.report_type = '" + reportType + "' AND r.superseded_at IS NULL AND r.state IN ('SUBMITTED', 'APPROVED', 'SENT_BACK')";
    }

    private final JdbcTemplate jdbc;

    public AdminStatusReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The page's bucket for one report row, as SQL (needs the {@code r} and {@code p} aliases). A SUBMITTED report is ESCALATED once
     * {@code escalated_at} is set, PENDING_PM when the PM is its approver (or no approver was recorded: submitted before V123), else
     * PENDING_TL. SENT_BACK is shown as REJECTED. One expression for the list rows, the counts and the state filter, so they agree.
     */
    public static final String BUCKET = "CASE r.state WHEN 'SUBMITTED' THEN CASE WHEN r.escalated_at IS NOT NULL THEN 'ESCALATED' "
            + "WHEN r.approver_id IS NULL OR r.approver_id = p.pm_id THEN 'PENDING_PM' ELSE 'PENDING_TL' END "
            + "WHEN 'SENT_BACK' THEN 'REJECTED' ELSE r.state END";

    private static final String COLUMNS = "SELECT r.id, r.project_id, p.name, tl.full_name, pm.full_name, r.owner_id, u.full_name, r.period_start, "
            + "r.period_date, " + BUCKET + ", d.full_name, d.role, r.decided_at, r.review_comment";

    /** The SQL predicate for a state filter, or null for an unknown name (it then matches nothing, never everything). */
    static String statePredicate(String state) {
        return switch (state) {
            case "PENDING" -> "r.state = 'SUBMITTED'";
            case "PENDING_TL", "PENDING_PM", "ESCALATED", "APPROVED", "REJECTED" -> BUCKET + " = '" + state + "'";   // constants only
            default -> null;
        };
    }

    /** The WHERE tail for the filters, optionally without the state predicate (the counts ignore it). */
    private static void where(Filters f, boolean withState, StringBuilder sql, List<Object> args) {
        if (f == null) return;
        if (f.project() != null) { sql.append(" AND r.project_id = ?"); args.add(f.project()); }
        if (f.poc() != null) { sql.append(" AND r.owner_id = ?"); args.add(f.poc()); }
        if (f.tl() != null) { sql.append(" AND p.lead_id = ?"); args.add(f.tl()); }
        if (f.pm() != null) { sql.append(" AND p.pm_id = ?"); args.add(f.pm()); }
        if (withState && f.state() != null && !f.state().isBlank()) {
            String s = statePredicate(f.state());
            sql.append(" AND ").append(s == null ? "FALSE" : s);   // an unknown state matches nothing rather than everything
        }
        if (f.isSubmittedToday()) {
            // "Submitted today" REPLACES the date range. The bounds are absolute instants chosen by the service from BusinessClock, so the
            // database session's time zone never decides which day a submission belongs to. No bounds (never from a request) matches nothing.
            if (f.todayStart() == null || f.todayEnd() == null) sql.append(" AND FALSE");
            else {
                sql.append(" AND r.submitted_at >= ? AND r.submitted_at < ?");
                args.add(OffsetDateTime.ofInstant(f.todayStart(), ZoneOffset.UTC));
                args.add(OffsetDateTime.ofInstant(f.todayEnd(), ZoneOffset.UTC));
            }
        } else {
            if (f.from() != null && !f.from().isBlank()) { sql.append(" AND r.period_date >= ?"); args.add(LocalDate.parse(f.from())); }
            if (f.to() != null && !f.to().isBlank()) { sql.append(" AND r.period_date <= ?"); args.add(LocalDate.parse(f.to())); }
        }
        if (f.q() != null && !f.q().isBlank()) {
            String like = "%" + f.q().trim().toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND (LOWER(p.name) LIKE ? ESCAPE '!' OR LOWER(u.full_name) LIKE ? ESCAPE '!' OR LOWER(COALESCE(tl.full_name, '')) LIKE ? ESCAPE '!' "
                    + "OR LOWER(COALESCE(pm.full_name, '')) LIKE ? ESCAPE '!' OR LOWER(COALESCE(d.full_name, '')) LIKE ? ESCAPE '!' "
                    + "OR LOWER(COALESCE(r.review_comment, '')) LIKE ? ESCAPE '!' "
                    + "OR LOWER(to_char(r.period_date, 'DD-MM-YYYY DD Mon YYYY YYYY-MM-DD')) LIKE ? ESCAPE '!')");
            for (int i = 0; i < 7; i++) args.add(like);
        }
    }

    public List<Row> list(String type, Filters f, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(COLUMNS).append(FROM).append(base(type));
        where(f, true, sql, args);
        sql.append(" ORDER BY r.period_date DESC, p.name, u.full_name, r.id DESC LIMIT ").append(limit);
        return jdbc.query(sql.toString(), (rs, i) -> map(rs), args.toArray());
    }

    /** Only these ids, and only if they are submitted-or-later: a draft id in the request is silently not found. */
    public List<Row> byIds(String type, Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(COLUMNS).append(FROM).append(base(type)).append(" AND r.id IN (");
        int k = 0;
        for (Long id : ids) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(id); }
        sql.append(") ORDER BY p.name, r.period_date DESC, u.full_name, r.id DESC");
        return jdbc.query(sql.toString(), (rs, i) -> map(rs), args.toArray());
    }

    /** Counts per bucket ({@link AdminStatusReportDtos#BUCKETS}: they sum to every listed report) for the current filters, ignoring the state filter. */
    public Map<String, Integer> counts(String type, Filters f) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String s : AdminStatusReportDtos.BUCKETS) out.put(s, 0);
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + BUCKET + ", COUNT(*)").append(FROM).append(base(type));
        where(f, false, sql, args);
        sql.append(" GROUP BY 1");
        jdbc.query(sql.toString(), rs -> { out.put(rs.getString(1), rs.getInt(2)); }, args.toArray());
        return out;
    }

    /**
     * The "Submitted today" tile: the SAME base and the SAME {@link #where} as {@link #list}, so the count and the list it opens cannot
     * drift apart. {@code f} must already carry the day bounds ({@link Filters#forSubmittedToday}); its state is ignored.
     */
    public int countSubmittedToday(String type, Filters f) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*)").append(FROM).append(base(type));
        where(f, false, sql, args);
        Integer n = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    /**
     * Projects with a Status Report POC set, narrowed by the project / POC / Team Lead / PM filters (search is ignored: a missing report
     * has no text to search). Whether each one OWES today's report is decided in Java by the existing owed rules, not here.
     */
    public List<AdminStatusReportDtos.MissingProject> missingCandidates(Filters f) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT p.id, p.name, p.status_report_poc_id, poc.full_name, tl.full_name, pm.full_name "
                + "FROM project p JOIN app_user poc ON poc.id = p.status_report_poc_id "
                + "LEFT JOIN app_user tl ON tl.id = p.lead_id LEFT JOIN app_user pm ON pm.id = p.pm_id "
                + "WHERE p.status_report_poc_id IS NOT NULL");
        if (f != null) {
            if (f.project() != null) { sql.append(" AND p.id = ?"); args.add(f.project()); }
            if (f.poc() != null) { sql.append(" AND p.status_report_poc_id = ?"); args.add(f.poc()); }
            if (f.tl() != null) { sql.append(" AND p.lead_id = ?"); args.add(f.tl()); }
            if (f.pm() != null) { sql.append(" AND p.pm_id = ?"); args.add(f.pm()); }
        }
        sql.append(" ORDER BY p.name, p.id");
        return jdbc.query(sql.toString(), (rs, i) -> new AdminStatusReportDtos.MissingProject(rs.getLong(1), rs.getString(2), rs.getLong(3),
                rs.getString(4), rs.getString(5), rs.getString(6)), args.toArray());
    }

    /**
     * The projects that already have a LIVE Daily report for {@code day} that was submitted, approved or sent back (the same states the
     * page lists). A draft is not in this set, so a draft-only project still counts as missing.
     */
    public java.util.Set<Long> projectIdsWithFiledDailyOn(LocalDate day) {
        List<Long> ids = jdbc.query("SELECT DISTINCT r.project_id FROM status_report r " + base("DAILY") + " AND r.period_date = ?",
                (rs, i) -> rs.getLong(1), day);
        return new java.util.HashSet<>(ids);
    }

    /** Dropdown choices: everyone who appears on at least one submitted report, unaffected by the current filters. */
    public Options options(String type) {
        String base = base(type);
        return new Options(
                names("SELECT DISTINCT p.id, p.name" + FROM + base + " ORDER BY p.name"),
                names("SELECT DISTINCT u.id, u.full_name" + FROM + base + " ORDER BY u.full_name"),
                names("SELECT DISTINCT tl.id, tl.full_name" + FROM + base + " AND tl.id IS NOT NULL ORDER BY tl.full_name"),
                names("SELECT DISTINCT pm.id, pm.full_name" + FROM + base + " AND pm.id IS NOT NULL ORDER BY pm.full_name"));
    }

    private List<Option> names(String sql) {
        return jdbc.query(sql, (rs, i) -> new Option(rs.getLong(1), rs.getString(2)));
    }

    private static Row map(ResultSet rs) throws SQLException {
        return new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6), rs.getString(7),
                rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class), rs.getString(10), rs.getString(11),
                roleLabel(rs.getString(12)), instant(rs, 13), rs.getString(14));
    }

    /** The reviewer's real role, as people say it. */
    static String roleLabel(String role) {
        if (role == null) return null;
        return switch (role) {
            case "PM" -> "PM";
            case "ADMIN" -> "Admin";
            case "SUPERADMIN" -> "Super Admin";
            case "EMPLOYEE" -> "Employee";
            default -> role;
        };
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
