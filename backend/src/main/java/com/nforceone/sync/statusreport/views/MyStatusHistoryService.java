package com.nforceone.sync.statusreport.views;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.statusreport.daily.StatusReportPolicy;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Daily Project Status History" for the assigned POC: every Daily report THEY filed, on the projects where they are the POC now.
 *
 * <p>Own reports only ({@code owner_id = caller}) and only for projects whose stored POC is the caller; a project they used to be POC of
 * drops out, and someone who is POC of nothing gets a 403 (the menu mirrors this). Drafts ARE listed here (they are the caller's own
 * working copies), unlike every reviewer page. Only live reports: a report a newer one replaced is not history.
 * {@code reviewer} is who decided it, or, while it waits, who must decide it.
 */
@Service
@Transactional(readOnly = true)
public class MyStatusHistoryService {

    /** The state filters; PENDING = waiting for the Team Lead (not escalated). */
    public static final List<String> STATES = List.of("DRAFT", "PENDING", "ESCALATED", "APPROVED", "REJECTED");
    public static final int LIMIT = 2000;

    public record Row(long id, long projectId, String projectName, LocalDate reportDate, String state, String reviewer, Instant decidedAt, String rejectionComment) {}

    public record Option(Long id, String name) {}

    public record Response(List<Row> rows, Map<String, Integer> counts, List<Option> projects, boolean truncated) {}

    public record Filters(Long project, String state, String from, String to) {}

    private static final String BUCKET = "CASE r.state WHEN 'DRAFT' THEN 'DRAFT' WHEN 'SENT_BACK' THEN 'REJECTED' WHEN 'APPROVED' THEN 'APPROVED' "
            + "WHEN 'SUBMITTED' THEN CASE WHEN r.escalated_at IS NOT NULL THEN 'ESCALATED' ELSE 'PENDING' END ELSE r.state END";
    private static final String FROM = " FROM status_report r JOIN project p ON p.id = r.project_id LEFT JOIN app_user d ON d.id = r.decided_by "
            + "LEFT JOIN app_user ap ON ap.id = r.approver_id WHERE r.report_type = 'DAILY' AND r.superseded_at IS NULL AND r.owner_id = ? "
            + "AND p.status_report_poc_id = r.owner_id";

    private final AppUserRepository users;
    private final StatusReportStore store;
    private final JdbcTemplate jdbc;

    public MyStatusHistoryService(AppUserRepository users, StatusReportStore store, JdbcTemplate jdbc) {
        this.users = users;
        this.store = store;
        this.jdbc = jdbc;
    }

    public Response list(String email, Filters f) {
        store.requireSchema();
        AppUser me = users.findByEmailAndDeletedAtIsNull(email).orElse(null);
        if (!StatusReportPolicy.isActive(me)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        List<Option> projects = jdbc.query("SELECT p.id, p.name FROM project p WHERE p.status_report_poc_id = ? ORDER BY p.name",
                (rs, i) -> new Option(rs.getLong(1), rs.getString(2)), me.getId());
        if (projects.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        if (f.project() != null && projects.stream().noneMatch(p -> p.id().equals(f.project()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, StatusReportPolicy.CANNOT_SEE);
        }
        if (f.state() != null && !f.state().isBlank() && !STATES.contains(f.state())) {
            throw StatusReportRejection.unprocessable("BAD_STATE_FILTER", "state must be DRAFT, PENDING, ESCALATED, APPROVED or REJECTED.");
        }
        LocalDate from = date(f.from(), "from");
        LocalDate to = date(f.to(), "to");
        if (from != null && to != null && to.isBefore(from)) throw StatusReportRejection.unprocessable("BAD_RANGE", "To cannot be before From.");

        List<Object> args = new ArrayList<>();
        args.add(me.getId());
        StringBuilder where = new StringBuilder();
        if (f.project() != null) { where.append(" AND r.project_id = ?"); args.add(f.project()); }
        if (from != null) { where.append(" AND r.period_date >= ?"); args.add(from); }
        if (to != null) { where.append(" AND r.period_date <= ?"); args.add(to); }

        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String s : STATES) counts.put(s, 0);
        jdbc.query("SELECT " + BUCKET + ", COUNT(*)" + FROM + where + " GROUP BY 1", rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, args.toArray());

        List<Object> listArgs = new ArrayList<>(args);
        StringBuilder sql = new StringBuilder("SELECT r.id, r.project_id, p.name, r.period_date, " + BUCKET + ", COALESCE(d.full_name, ap.full_name), r.decided_at, r.review_comment")
                .append(FROM).append(where);
        if (f.state() != null && !f.state().isBlank()) sql.append(" AND ").append(BUCKET).append(" = ?");
        if (f.state() != null && !f.state().isBlank()) listArgs.add(f.state());
        sql.append(" ORDER BY r.period_date DESC, r.id DESC LIMIT ").append(LIMIT);
        List<Row> rows = jdbc.query(sql.toString(), (rs, i) -> {
            OffsetDateTime at = rs.getObject(7, OffsetDateTime.class);
            String state = rs.getString(5);
            return new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getObject(4, LocalDate.class), state, rs.getString(6),
                    at == null ? null : at.toInstant(), "REJECTED".equals(state) ? rs.getString(8) : null);
        }, listArgs.toArray());
        return new Response(rows, counts, projects, rows.size() >= LIMIT);
    }

    private static LocalDate date(String s, String name) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw StatusReportRejection.unprocessable("BAD_DATE", name + " must be a date (yyyy-MM-dd).");
        }
    }
}
