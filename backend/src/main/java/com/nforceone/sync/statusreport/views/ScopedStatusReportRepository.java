package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.statusreport.admin.AdminStatusReportRepository;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Option;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos.Options;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only queries behind the Team Lead and PM "Status Reports" pages. They start from the SAME base as the Admin page
 * ({@link AdminStatusReportRepository#base}: LIVE Daily reports that left the draft state), so a draft can never reach a list, a count or a dropdown,
 * and they ALWAYS carry a project-id scope: the caller's own projects are part of the SQL, never of the request.
 */
@Repository
public class ScopedStatusReportRepository {

    public static final int LIST_LIMIT = 2000;

    private static final String FROM = " FROM status_report r JOIN project p ON p.id = r.project_id JOIN app_user u ON u.id = r.owner_id "
            + "LEFT JOIN app_user d ON d.id = r.decided_by ";

    /** "TL" / "PM" by who the decider is on THIS project; anyone else (an old row decided by an Admin) is shown by their system role. */
    private static final String CAPACITY = "CASE WHEN r.decided_by IS NULL THEN NULL WHEN r.decided_by = p.lead_id THEN 'TL' "
            + "WHEN r.decided_by = p.pm_id THEN 'PM' ELSE d.role END";

    private static final String COLUMNS = "SELECT r.id, r.project_id, p.name, r.owner_id, u.full_name, r.period_date, " + AdminStatusReportRepository.BUCKET
            + ", r.submitted_at, d.full_name, " + CAPACITY + ", r.decided_at, r.review_comment, r.approver_id, r.escalated_at";

    /** One listed report plus what the service needs to compute {@code canDecide}. */
    public record Stored(long id, long projectId, String projectName, long pocId, String pocName, LocalDate reportDate, String state,
                         Instant submittedAt, String decidedByName, String decidedByRole, Instant decidedAt, String rejectionComment,
                         Long approverId, boolean escalated) {}

    private final JdbcTemplate jdbc;

    public ScopedStatusReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The SQL predicate for a state filter; null for an unknown name (it then matches nothing, never everything). */
    static String statePredicate(String state) {
        if (state == null) return null;
        return switch (state) {
            case "PENDING" -> "r.state = 'SUBMITTED'";
            case "ESCALATED", "APPROVED", "REJECTED" -> AdminStatusReportRepository.BUCKET + " = '" + state + "'";   // constants only
            default -> null;
        };
    }

    /**
     * The caller's projects, OR (SYNC-773) any report routed to the caller as the approver fixed at submit time - pending, approved or
     * rejected - so a Team Lead who was replaced keeps the reports routed to them, and only those, not the rest of a project they no longer
     * lead. {@code approverId} null = no such grant. Needs a non-empty {@code projectIds} or a non-null {@code approverId}.
     */
    private static void scope(Collection<Long> projectIds, Long approverId, StringBuilder sql, List<Object> args) {
        sql.append(" AND (");
        if (!projectIds.isEmpty()) {
            sql.append("r.project_id IN (");
            int k = 0;
            for (Long id : projectIds) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(id); }
            sql.append(")");
        }
        if (approverId != null) {
            if (!projectIds.isEmpty()) sql.append(" OR ");
            sql.append("r.approver_id = ?");   // any state: base() already leaves drafts out
            args.add(approverId);
        }
        sql.append(")");
    }

    private static void where(Filters f, boolean withState, StringBuilder sql, List<Object> args) {
        if (f == null) return;
        if (f.project() != null) { sql.append(" AND r.project_id = ?"); args.add(f.project()); }
        if (f.poc() != null) { sql.append(" AND r.owner_id = ?"); args.add(f.poc()); }
        if (withState && f.state() != null && !f.state().isBlank()) {
            String s = statePredicate(f.state());
            sql.append(" AND ").append(s == null ? "FALSE" : s);
        }
        if (f.from() != null && !f.from().isBlank()) { sql.append(" AND r.period_date >= ?"); args.add(LocalDate.parse(f.from())); }
        if (f.to() != null && !f.to().isBlank()) { sql.append(" AND r.period_date <= ?"); args.add(LocalDate.parse(f.to())); }
    }

    /** {@code projectIds} must not be empty (the service refuses an empty scope with a 403 first). */
    public List<Stored> list(Collection<Long> projectIds, Long approverId, Filters f, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(COLUMNS).append(FROM).append(AdminStatusReportRepository.base("DAILY"));
        scope(projectIds, approverId, sql, args);
        where(f, true, sql, args);
        sql.append(" ORDER BY r.period_date DESC, p.name, u.full_name, r.id DESC LIMIT ").append(limit);
        return jdbc.query(sql.toString(), (rs, i) -> new Stored(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getObject(6, LocalDate.class), rs.getString(7), instant(rs.getObject(8, OffsetDateTime.class)), rs.getString(9),
                roleLabel(rs.getString(10)), instant(rs.getObject(11, OffsetDateTime.class)), rs.getString(12),
                (Long) rs.getObject(13), rs.getObject(14) != null), args.toArray());
    }

    /** Counts per bucket for the current filters, ignoring the state filter. */
    public Map<String, Integer> counts(Collection<Long> projectIds, Long approverId, Filters f) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String s : ScopedStatusReportDtos.BUCKETS) out.put(s, 0);
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + AdminStatusReportRepository.BUCKET + ", COUNT(*)").append(FROM).append(AdminStatusReportRepository.base("DAILY"));
        scope(projectIds, approverId, sql, args);
        where(f, false, sql, args);
        sql.append(" GROUP BY 1");
        jdbc.query(sql.toString(), rs -> { out.put(rs.getString(1), rs.getInt(2)); }, args.toArray());
        return out;
    }

    /** Dropdown choices, unaffected by the current filters: every project in scope, and everyone who filed a listed report in scope. */
    public Options options(Collection<Long> projectIds, Long approverId) {
        List<Object> a1 = new ArrayList<>();
        // SYNC-773: the projects of the reports still waiting on the caller are choices too, even when they no longer lead them
        StringBuilder projects = new StringBuilder("SELECT p.id, p.name FROM project p WHERE (");
        if (!projectIds.isEmpty()) {
            projects.append("p.id IN (");
            int k = 0;
            for (Long id : projectIds) { projects.append(k++ > 0 ? ", ?" : "?"); a1.add(id); }
            projects.append(")");
        }
        if (approverId != null) {
            if (!projectIds.isEmpty()) projects.append(" OR ");
            projects.append("p.id IN (SELECT w.project_id FROM status_report w WHERE w.approver_id = ? AND w.state <> 'DRAFT' AND w.superseded_at IS NULL AND w.report_type = 'DAILY')");
            a1.add(approverId);
        }
        projects.append(") ORDER BY p.name");
        List<Option> ps = jdbc.query(projects.toString(), (rs, i) -> new Option(rs.getLong(1), rs.getString(2)), a1.toArray());

        List<Object> a2 = new ArrayList<>();
        StringBuilder pocs = new StringBuilder("SELECT DISTINCT u.id, u.full_name").append(FROM).append(AdminStatusReportRepository.base("DAILY"));
        scope(projectIds, approverId, pocs, a2);
        pocs.append(" ORDER BY u.full_name");
        return new Options(ps, jdbc.query(pocs.toString(), (rs, i) -> new Option(rs.getLong(1), rs.getString(2)), a2.toArray()));
    }

    private static Instant instant(OffsetDateTime o) {
        return o == null ? null : o.toInstant();
    }

    /** "TL" and "PM" pass through; a system role is shown as people say it. */
    private static String roleLabel(String role) {
        if (role == null) return null;
        return switch (role) {
            case "ADMIN" -> "Admin";
            case "SUPERADMIN" -> "Super Admin";
            case "EMPLOYEE" -> "Employee";
            default -> role;
        };
    }
}
