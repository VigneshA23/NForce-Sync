package com.nforceone.sync.statusreport.daily;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The V121 tables through plain JDBC. No JPA entity, so a backend running without V121 breaks nothing else: every Status Report
 * endpoint first calls {@link #requireSchema()}, which answers a clear 503 until the tables exist.
 *
 * <p>The caller has already format-validated the body ({@link DailyReportValidator#formatIssues}), so every number here is a
 * whole number in range and every date parses; blank values are stored as NULL and wholly blank rows are not stored.
 */
@Repository
public class JdbcStatusReportStore implements StatusReportStore {

    private static final String[] TABLES = {"status_report", "status_report_test_row", "status_report_blocker", "status_report_plan_item",
            "status_report_event", "status_report_excuse"};

    private final JdbcTemplate jdbc;
    private final AtomicBoolean schemaKnown = new AtomicBoolean(false);

    public JdbcStatusReportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireSchema() {
        if (schemaKnown.get()) return;
        Boolean ok;
        try {
            StringBuilder sql = new StringBuilder("SELECT ");
            for (int i = 0; i < TABLES.length; i++) sql.append(i > 0 ? " AND " : "").append("to_regclass('").append(TABLES[i]).append("') IS NOT NULL");
            ok = jdbc.queryForObject(sql.toString(), Boolean.class);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
        if (!Boolean.TRUE.equals(ok)) throw unavailable(null);
        schemaKnown.set(true);
    }

    private static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Status Reports are not available yet: this database does not have the Status Report tables (V121).", cause);
    }

    /* ---------------------------------------------------------------------------------------------- writes */

    @Override
    public long insert(long projectId, long ownerId, String title, DailyReportBody b, String hash) {
        LocalDate day = date(b.date());
        return insertRow("DAILY", projectId, ownerId, day, day, title, b, hash);
    }

    @Override
    public long insertWeekly(long projectId, long ownerId, String title, DailyReportBody b, String hash) {
        LocalDate monday = date(b.date());
        return insertRow("WEEKLY", projectId, ownerId, monday, monday == null ? null : monday.plusDays(4), title, b, hash);
    }

    /** {@code start} = period_start, {@code end} = period_date: both the day for DAILY; Monday and Friday for WEEKLY (V122 CHECKs enforce it). */
    private long insertRow(String type, long projectId, long ownerId, LocalDate start, LocalDate end, String title, DailyReportBody b, String hash) {
        DailyReportBody.Defects d = b.defectsOrEmpty();
        Long id = jdbc.queryForObject(
                "INSERT INTO status_report (project_id, owner_id, report_type, state, period_date, period_start, title, sprint_number, sprint_start, "
                        + "sprint_end, prepared_by, reviewed_by_text, day_status, summary, scope_text, dev_summary, qa_summary, defects_raised, defects_closed, "
                        + "defects_open, defects_crit_high, defects_comments, content_hash) "
                        + "VALUES (?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                projectId, ownerId, type, end, start, title, DailyReportValidator.parseSprint(b.sprint()), date(b.sprintStart()), date(b.sprintEnd()),
                t(b.preparedBy()), t(b.reviewedBy()), t(b.status()), t(b.summary()), t(b.scope()), t(b.devSummary()), t(b.qaSummary()),
                num(d.raised()), num(d.closed()), num(d.open()), num(d.critHigh()), t(d.comments()), hash);
        writeChildren(id, b);
        return id;
    }

    @Override
    public boolean update(long id, int expectedVersion, String title, DailyReportBody b, String hash) {
        LocalDate day = date(b.date());
        return updateRow("DAILY", id, expectedVersion, day, day, title, b, hash);
    }

    @Override
    public boolean updateWeekly(long id, int expectedVersion, String title, DailyReportBody b, String hash) {
        LocalDate monday = date(b.date());
        return updateRow("WEEKLY", id, expectedVersion, monday, monday == null ? null : monday.plusDays(4), title, b, hash);
    }

    private boolean updateRow(String type, long id, int expectedVersion, LocalDate start, LocalDate end, String title, DailyReportBody b, String hash) {
        DailyReportBody.Defects d = b.defectsOrEmpty();
        int n = jdbc.update(
                "UPDATE status_report SET period_date = ?, period_start = ?, title = ?, sprint_number = ?, sprint_start = ?, sprint_end = ?, prepared_by = ?, "
                        + "reviewed_by_text = ?, day_status = ?, summary = ?, scope_text = ?, dev_summary = ?, qa_summary = ?, defects_raised = ?, "
                        + "defects_closed = ?, defects_open = ?, defects_crit_high = ?, defects_comments = ?, content_hash = ?, "
                        + "version = version + 1, updated_at = NOW() "
                        + "WHERE id = ? AND version = ? AND superseded_at IS NULL AND state IN ('DRAFT', 'SENT_BACK') AND report_type = ?",
                end, start, title, DailyReportValidator.parseSprint(b.sprint()), date(b.sprintStart()), date(b.sprintEnd()),
                t(b.preparedBy()), t(b.reviewedBy()), t(b.status()), t(b.summary()), t(b.scope()), t(b.devSummary()), t(b.qaSummary()),
                num(d.raised()), num(d.closed()), num(d.open()), num(d.critHigh()), t(d.comments()), hash, id, expectedVersion, type);
        if (n == 0) return false;
        for (String table : new String[]{"status_report_test_row", "status_report_blocker", "status_report_plan_item"}) {
            jdbc.update("DELETE FROM " + table + " WHERE report_id = ?", id);
        }
        writeChildren(id, b);
        return true;
    }

    private void writeChildren(long id, DailyReportBody b) {
        int row = 0;
        for (DailyReportBody.TestRow r : b.testsOrEmpty()) {
            if (r == null || (t(r.module()) == null && num(r.planned()) == null && num(r.executed()) == null && num(r.passed()) == null
                    && num(r.failed()) == null && num(r.blocked()) == null && t(r.remarks()) == null)) continue;
            jdbc.update("INSERT INTO status_report_test_row (report_id, row_no, module, planned, executed, passed, failed, blocked, remarks) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, row++, t(r.module()), num(r.planned()), num(r.executed()), num(r.passed()), num(r.failed()), num(r.blocked()), t(r.remarks()));
        }
        row = 0;
        for (DailyReportBody.BlockerRow r : b.blockersOrEmpty()) {
            if (r == null || (t(r.blocker()) == null && t(r.owner()) == null && date(r.raisedOn()) == null && t(r.status()) == null && t(r.notes()) == null)) continue;
            jdbc.update("INSERT INTO status_report_blocker (report_id, row_no, blocker, owner_text, raised_on, status, notes) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    id, row++, t(r.blocker()), t(r.owner()), date(r.raisedOn()), t(r.status()), t(r.notes()));
        }
        row = 0;
        for (String p : b.planOrEmpty()) {
            if (t(p) == null) continue;
            jdbc.update("INSERT INTO status_report_plan_item (report_id, row_no, item_text) VALUES (?, ?, ?)", id, row++, t(p));
        }
    }

    @Override
    public boolean delete(long id) {
        return jdbc.update("DELETE FROM status_report WHERE id = ? AND state IN ('DRAFT', 'SENT_BACK')", id) == 1;
    }

    @Override
    public boolean markSubmitted(long id, int expectedVersion, Long approverId) {
        return jdbc.update("UPDATE status_report SET state = 'SUBMITTED', submitted_at = NOW(), decided_at = NULL, decided_by = NULL, "
                + "review_comment = NULL, approver_id = ?, escalated_at = NULL, escalated_to_id = NULL, version = version + 1, updated_at = NOW() "
                + "WHERE id = ? AND version = ? AND superseded_at IS NULL AND state IN ('DRAFT', 'SENT_BACK')", approverId, id, expectedVersion) == 1;
    }

    @Override
    public boolean markWithdrawn(long id, int expectedVersion) {
        return jdbc.update("UPDATE status_report SET state = 'DRAFT', submitted_at = NULL, approver_id = NULL, escalated_at = NULL, escalated_to_id = NULL, "
                + "decided_at = NULL, decided_by = NULL, review_comment = NULL, version = version + 1, updated_at = NOW() "
                + "WHERE id = ? AND version = ? AND superseded_at IS NULL AND state = 'SUBMITTED'", id, expectedVersion) == 1;
    }

    @Override
    public boolean reassignOwner(long id, long newOwnerId) {
        return jdbc.update("UPDATE status_report SET owner_id = ?, updated_at = NOW() "
                + "WHERE id = ? AND report_type = 'DAILY' AND superseded_at IS NULL AND state IN ('DRAFT', 'SENT_BACK')", newOwnerId, id) == 1;
    }

    @Override
    public boolean decide(long id, int expectedVersion, String newState, long decidedBy, String comment) {
        return jdbc.update("UPDATE status_report SET state = ?, decided_at = NOW(), decided_by = ?, review_comment = ?, "
                + "version = version + 1, updated_at = NOW() "
                + "WHERE id = ? AND version = ? AND superseded_at IS NULL AND state = 'SUBMITTED'",
                newState, decidedBy, "SENT_BACK".equals(newState) ? comment : null, id, expectedVersion) == 1;
    }

    @Override
    public List<Row> reviewQueue(String reportType, Collection<Long> projectIds, Long approverId, String state, Long projectFilter, String query, LocalDate from, LocalDate to) {
        if (projectIds != null && projectIds.isEmpty() && approverId == null) return List.of();
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT r.id, r.project_id, p.name, r.owner_id, u.full_name, r.state, r.period_date, r.title, r.updated_at, r.approver_id, r.escalated_at, "
                + "d.full_name, r.submitted_at, r.decided_at "
                + "FROM status_report r JOIN project p ON p.id = r.project_id JOIN app_user u ON u.id = r.owner_id "
                + "LEFT JOIN app_user d ON d.id = r.decided_by "
                + "WHERE r.report_type = ? AND r.superseded_at IS NULL AND r.state IN ('SUBMITTED', 'APPROVED', 'SENT_BACK')");
        args.add(typeOf(reportType));
        if (state != null) { sql.append(" AND r.state = ?"); args.add(state); }
        if (from != null) { sql.append(" AND r.period_date >= ?"); args.add(from); }
        if (to != null) { sql.append(" AND r.period_date <= ?"); args.add(to); }
        if (projectIds != null) {
            // SYNC-773: the projects in scope, OR a report still waiting on this person as the approver fixed at submit time
            sql.append(" AND (");
            if (!projectIds.isEmpty()) {
                sql.append("r.project_id IN (");
                int k = 0;
                for (Long pid : projectIds) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(pid); }
                sql.append(")");
            }
            if (approverId != null) {
                if (!projectIds.isEmpty()) sql.append(" OR ");
                sql.append("r.approver_id = ?");   // any listed state: the base above already leaves drafts out
                args.add(approverId);
            }
            sql.append(")");
        }
        if (projectFilter != null) { sql.append(" AND r.project_id = ?"); args.add(projectFilter); }
        if (query != null && !query.isBlank()) {
            String like = "%" + query.trim().toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND (LOWER(COALESCE(r.title, '')) LIKE ? ESCAPE '!' OR LOWER(p.name) LIKE ? ESCAPE '!' OR LOWER(u.full_name) LIKE ? ESCAPE '!')");
            args.add(like); args.add(like); args.add(like);
        }
        sql.append(" ORDER BY CASE WHEN r.state = 'SUBMITTED' THEN 0 ELSE 1 END, r.period_date DESC, r.id DESC LIMIT 500");
        return jdbc.query(sql.toString(), (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getObject(7, LocalDate.class), rs.getString(8), instant(rs, 9),
                rs.getObject(10) == null ? null : rs.getLong(10), instant(rs, 11), rs.getString(12), null, instant(rs, 13), instant(rs, 14)), args.toArray());
    }

    @Override
    public java.util.Set<Long> approverPendingProjectIds(long approverId, String reportType) {
        return new java.util.HashSet<>(jdbc.queryForList("SELECT DISTINCT project_id FROM status_report WHERE report_type = ? AND approver_id = ? "
                + "AND state <> 'DRAFT' AND superseded_at IS NULL", Long.class, typeOf(reportType), approverId));
    }

    @Override
    public boolean wasApproverIn(long userId, long projectId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM status_report WHERE project_id = ? AND approver_id = ? AND state <> 'DRAFT'",
                Integer.class, projectId, userId);
        return n != null && n > 0;
    }

    /* ----------------------------------------------------------------------------------- earlier versions (V124) */

    private final AtomicBoolean versionTableKnown = new AtomicBoolean(false);

    /** True once status_report_version exists. Cheap after the first yes; a database without V124 just has no earlier versions. */
    private boolean hasVersionTable() {
        if (versionTableKnown.get()) return true;
        try {
            Boolean ok = jdbc.queryForObject("SELECT to_regclass('status_report_version') IS NOT NULL", Boolean.class);
            if (Boolean.TRUE.equals(ok)) versionTableKnown.set(true);
            return Boolean.TRUE.equals(ok);
        } catch (DataAccessException e) {
            return false;
        }
    }

    @Override
    public void saveVersion(long reportId, String bodyJson) {
        if (!hasVersionTable()) return;
        jdbc.update("INSERT INTO status_report_version (report_id, version_no, title, body_json, submitted_at, decided_at, decided_by, review_comment) "
                + "SELECT r.id, COALESCE((SELECT MAX(v.version_no) FROM status_report_version v WHERE v.report_id = r.id), 0) + 1, "
                + "r.title, ?::jsonb, r.submitted_at, r.decided_at, r.decided_by, COALESCE(r.review_comment, '') "
                + "FROM status_report r WHERE r.id = ?", bodyJson, reportId);
    }

    private static final String VERSION_SELECT = "SELECT v.version_no, v.title, v.body_json::text, v.submitted_at, v.decided_at, v.decided_by, u.full_name, v.review_comment "
            + "FROM status_report_version v LEFT JOIN app_user u ON u.id = v.decided_by ";

    private static VersionRecord mapVersion(ResultSet rs) throws SQLException {
        return new VersionRecord(rs.getInt(1), rs.getString(2), rs.getString(3), instant(rs, 4), instant(rs, 5),
                rs.getObject(6) == null ? null : rs.getLong(6), rs.getString(7), rs.getString(8));
    }

    @Override
    public List<VersionRecord> versions(long reportId) {
        if (!hasVersionTable()) return List.of();
        return jdbc.query(VERSION_SELECT + "WHERE v.report_id = ? ORDER BY v.version_no", (rs, i) -> mapVersion(rs), reportId);
    }

    @Override
    public Optional<VersionRecord> version(long reportId, int versionNo) {
        if (!hasVersionTable()) return Optional.empty();
        return jdbc.query(VERSION_SELECT + "WHERE v.report_id = ? AND v.version_no = ?", (rs, i) -> mapVersion(rs), reportId, versionNo).stream().findFirst();
    }

    @Override
    public Map<Long, Integer> versionCounts(Collection<Long> reportIds) {
        if (reportIds.isEmpty() || !hasVersionTable()) return Map.of();
        StringBuilder sql = new StringBuilder("SELECT report_id, COUNT(*) FROM status_report_version WHERE report_id IN (");
        int k = 0;
        for (int i = 0; i < reportIds.size(); i++) sql.append(k++ > 0 ? ", ?" : "?");
        sql.append(") GROUP BY report_id");
        Map<Long, Integer> out = new HashMap<>();
        jdbc.query(sql.toString(), rs -> { out.put(rs.getLong(1), rs.getInt(2)); }, reportIds.toArray());
        return out;
    }

    @Override
    public List<HistoryEvent> history(long reportId) {
        return jdbc.query("SELECT e.action, u.full_name, e.capacity, e.detail, e.at FROM status_report_event e JOIN app_user u ON u.id = e.actor_id "
                        + "WHERE e.report_id = ? AND e.action IN ('SUBMIT', 'ESCALATE', 'APPROVE', 'SEND_BACK', 'TAKEOVER') ORDER BY e.at, e.id",
                (rs, i) -> new HistoryEvent(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), instant(rs, 5)), reportId);
    }

    @Override
    public boolean addExcuse(long projectId, LocalDate date, String reason, long excusedBy) {
        return jdbc.update("INSERT INTO status_report_excuse (project_id, excused_date, reason, excused_by) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                projectId, date, reason, excusedBy) == 1;
    }

    @Override
    public Optional<String> removeExcuse(long projectId, LocalDate date) {
        return jdbc.query("DELETE FROM status_report_excuse WHERE project_id = ? AND excused_date = ? RETURNING reason",
                (rs, i) -> rs.getString(1), projectId, date).stream().findFirst();
    }

    @Override
    public List<Excuse> excuses(long projectId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT e.excused_date, e.reason, e.excused_by, u.full_name, e.created_at FROM status_report_excuse e "
                        + "JOIN app_user u ON u.id = e.excused_by WHERE e.project_id = ? AND e.excused_date BETWEEN ? AND ? ORDER BY e.excused_date",
                (rs, i) -> new Excuse(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getLong(3), rs.getString(4), instant(rs, 5)),
                projectId, from, to);
    }

    @Override
    public void supersede(long id) {
        jdbc.update("UPDATE status_report SET superseded_at = NOW(), updated_at = NOW() "
                + "WHERE id = ? AND superseded_at IS NULL AND state IN ('DRAFT', 'SENT_BACK')", id);
    }

    @Override
    public void addEvent(long projectId, Long reportId, long actorId, String action, String capacity, String detail) {
        jdbc.update("INSERT INTO status_report_event (project_id, report_id, actor_id, action, capacity, detail) VALUES (?, ?, ?, ?, ?, ?)",
                projectId, reportId, actorId, action, capacity, detail);
    }

    @Override
    public List<DailyReportDtos.Sprint> sprintPlan(long projectId) {
        return jdbc.query("SELECT sprint_number, start_date, end_date FROM project_sprint WHERE project_id = ? ORDER BY sprint_number",
                (rs, i) -> new DailyReportDtos.Sprint(rs.getInt(1), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class)), projectId);
    }

    @Override
    public boolean hasEvent(long reportId, String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM status_report_event WHERE report_id = ? AND action = ?", Integer.class, reportId, action);
        return n != null && n > 0;
    }

    @Override
    public int countEvents(long reportId, String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM status_report_event WHERE report_id = ? AND action = ?", Integer.class, reportId, action);
        return n == null ? 0 : n;
    }

    @Override
    public int escalationSlaHours() {
        List<Integer> v = jdbc.query("SELECT status_report_escalation_sla_hours FROM business_rule_config WHERE id = 1", (rs, i) -> rs.getInt(1));
        return v.isEmpty() || v.get(0) <= 0 ? 48 : v.get(0);
    }

    @Override
    public List<Stale> staleForEscalation(Instant cutoff) {
        return jdbc.query("SELECT r.id, r.project_id, r.owner_id, u.full_name, r.title, r.approver_id, r.report_type "
                + "FROM status_report r JOIN app_user u ON u.id = r.owner_id "
                + "WHERE r.state = 'SUBMITTED' AND r.superseded_at IS NULL AND r.escalated_at IS NULL AND r.submitted_at <= ? "
                + "ORDER BY r.submitted_at, r.id",
                (rs, i) -> new Stale(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getObject(6) == null ? null : rs.getLong(6), "WEEKLY".equals(rs.getString(7))),
                java.sql.Timestamp.from(cutoff));
    }

    @Override
    public boolean markEscalated(long id, long escalatedToId) {
        return jdbc.update("UPDATE status_report SET escalated_at = NOW(), escalated_to_id = ? "
                + "WHERE id = ? AND state = 'SUBMITTED' AND superseded_at IS NULL AND escalated_at IS NULL", escalatedToId, id) == 1;
    }

    /* ----------------------------------------------------------------------------------------------- reads */

    private static final String SELECT_FULL = "SELECT r.*, p.name AS project_name, u.full_name AS owner_name "
            + "FROM status_report r JOIN project p ON p.id = r.project_id JOIN app_user u ON u.id = r.owner_id ";

    @Override
    public Optional<StoredReport> find(long id) {
        List<StoredReport> rows = jdbc.query(SELECT_FULL + "WHERE r.id = ?", (rs, i) -> mapReport(rs), id);
        return rows.stream().findFirst();
    }

    private StoredReport mapReport(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        List<DailyReportBody.TestRow> tests = jdbc.query(
                "SELECT module, planned, executed, passed, failed, blocked, remarks FROM status_report_test_row WHERE report_id = ? ORDER BY row_no",
                (r, i) -> new DailyReportBody.TestRow(r.getString(1), str(r, 2), str(r, 3), str(r, 4), str(r, 5), str(r, 6), r.getString(7)), id);
        List<DailyReportBody.BlockerRow> blockers = jdbc.query(
                "SELECT blocker, owner_text, raised_on, status, notes FROM status_report_blocker WHERE report_id = ? ORDER BY row_no",
                (r, i) -> new DailyReportBody.BlockerRow(r.getString(1), r.getString(2), r.getObject(3, LocalDate.class) == null ? null : r.getObject(3, LocalDate.class).toString(),
                        r.getString(4), r.getString(5)), id);
        List<String> plan = jdbc.query("SELECT item_text FROM status_report_plan_item WHERE report_id = ? ORDER BY row_no", (r, i) -> r.getString(1), id);
        LocalDate period = rs.getObject("period_date", LocalDate.class);
        String type = rs.getString("report_type");
        // A Weekly report's body carries its MONDAY as the date (the form's "week starting"); a Daily one carries the day.
        LocalDate bodyDay = "WEEKLY".equals(type) ? rs.getObject("period_start", LocalDate.class) : period;
        LocalDate ss = rs.getObject("sprint_start", LocalDate.class), se = rs.getObject("sprint_end", LocalDate.class);
        Object sprint = rs.getObject("sprint_number");
        DailyReportBody body = new DailyReportBody(rs.getLong("project_id"), sprint == null ? null : String.valueOf(sprint),
                ss == null ? null : ss.toString(), se == null ? null : se.toString(), bodyDay == null ? null : bodyDay.toString(),
                rs.getString("prepared_by"), rs.getString("reviewed_by_text"), rs.getString("day_status"), rs.getString("summary"),
                rs.getString("scope_text"), rs.getString("dev_summary"), rs.getString("qa_summary"), tests,
                new DailyReportBody.Defects(str(rs, "defects_raised"), str(rs, "defects_closed"), str(rs, "defects_open"),
                        str(rs, "defects_crit_high"), rs.getString("defects_comments")),
                blockers, plan, (long) rs.getInt("version"));
        Long decidedBy = rs.getObject("decided_by") == null ? null : rs.getLong("decided_by");
        return new StoredReport(id, rs.getLong("project_id"), rs.getString("project_name"), rs.getLong("owner_id"), rs.getString("owner_name"),
                rs.getString("state"), period, rs.getString("title"), rs.getInt("version"), rs.getObject("superseded_at") != null, body,
                decidedBy, rs.getString("review_comment"), instant(rs, "submitted_at"), instant(rs, "decided_at"),
                instant(rs, "created_at"), instant(rs, "updated_at"), type,
                rs.getObject("approver_id") == null ? null : rs.getLong("approver_id"), instant(rs, "escalated_at"));
    }

    /** Only the two stored values ever reach SQL as a parameter; anything else is a programming error, not user input. */
    private static String typeOf(String reportType) {
        if (!"DAILY".equals(reportType) && !"WEEKLY".equals(reportType)) throw new IllegalArgumentException("report type: " + reportType);
        return reportType;
    }

    /* ---------------------------------------------------------------------------------------- Weekly reads */

    @Override
    public Optional<DailyReportCalendar.Filed> weeklyHolder(long projectId, LocalDate monday, Long excludeId) {
        String sql = "SELECT id, state, owner_id FROM status_report WHERE project_id = ? AND report_type = 'WEEKLY' AND period_start = ? AND superseded_at IS NULL"
                + (excludeId == null ? "" : " AND id <> ?");
        Object[] args = excludeId == null ? new Object[]{projectId, monday} : new Object[]{projectId, monday, excludeId};
        return jdbc.query(sql, (rs, i) -> new DailyReportCalendar.Filed(rs.getLong(1), rs.getString(2), rs.getLong(3)), args).stream().findFirst();
    }

    @Override
    public Map<LocalDate, DailyReportCalendar.Filed> weeklyStates(long projectId, LocalDate fromMonday, LocalDate toMonday) {
        Map<LocalDate, DailyReportCalendar.Filed> out = new HashMap<>();
        jdbc.query("SELECT period_start, id, state, owner_id FROM status_report "
                        + "WHERE project_id = ? AND report_type = 'WEEKLY' AND period_start BETWEEN ? AND ? AND superseded_at IS NULL",
                rs -> {
                    out.put(rs.getObject(1, LocalDate.class), new DailyReportCalendar.Filed(rs.getLong(2), rs.getString(3), rs.getLong(4)));
                }, projectId, fromMonday, toMonday);
        return out;
    }

    @Override
    public Optional<SameContent> weeklySameContent(long projectId, String hash, long excludeId) {
        return jdbc.query("SELECT r.id, r.title, u.full_name FROM status_report r JOIN app_user u ON u.id = r.owner_id "
                        + "WHERE r.project_id = ? AND r.content_hash = ? AND r.id <> ? AND r.superseded_at IS NULL AND r.report_type = 'WEEKLY' "
                        + "AND r.state IN ('SUBMITTED', 'APPROVED') ORDER BY r.id DESC LIMIT 1",
                (rs, i) -> new SameContent(rs.getLong(1), rs.getString(2), rs.getString(3)), projectId, hash, excludeId).stream().findFirst();
    }

    @Override
    public List<Row> weeklyList(long ownerId, Collection<Long> readableProjectIds, Long projectFilter, String query) {
        return listOfType("WEEKLY", ownerId, readableProjectIds, projectFilter, query);
    }

    @Override
    public Map<String, Integer> weeklyCounts(long ownerId, Long projectFilter) {
        return countsOfType("WEEKLY", ownerId, projectFilter);
    }

    @Override
    public Optional<DailyReportCalendar.Filed> liveHolder(long projectId, LocalDate date, Long excludeId) {
        String sql = "SELECT id, state, owner_id FROM status_report WHERE project_id = ? AND period_date = ? AND superseded_at IS NULL AND report_type = 'DAILY'"
                + (excludeId == null ? "" : " AND id <> ?");
        Object[] args = excludeId == null ? new Object[]{projectId, date} : new Object[]{projectId, date, excludeId};
        return jdbc.query(sql, (rs, i) -> new DailyReportCalendar.Filed(rs.getLong(1), rs.getString(2), rs.getLong(3)), args).stream().findFirst();
    }

    @Override
    public Map<LocalDate, DailyReportCalendar.Filed> liveStates(long projectId, LocalDate from, LocalDate to) {
        Map<LocalDate, DailyReportCalendar.Filed> out = new HashMap<>();
        jdbc.query("SELECT period_date, id, state, owner_id, escalated_at IS NOT NULL FROM status_report "
                        + "WHERE project_id = ? AND period_date BETWEEN ? AND ? AND superseded_at IS NULL AND report_type = 'DAILY'",
                rs -> {
                    out.put(rs.getObject(1, LocalDate.class), new DailyReportCalendar.Filed(rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getBoolean(5)));
                }, projectId, from, to);
        return out;
    }

    @Override
    public Optional<SameContent> sameContent(long projectId, String hash, long excludeId) {
        return jdbc.query("SELECT r.id, r.title, u.full_name FROM status_report r JOIN app_user u ON u.id = r.owner_id "
                        + "WHERE r.project_id = ? AND r.content_hash = ? AND r.id <> ? AND r.superseded_at IS NULL AND r.report_type = 'DAILY' "
                        + "AND r.state IN ('SUBMITTED', 'APPROVED') ORDER BY r.id DESC LIMIT 1",
                (rs, i) -> new SameContent(rs.getLong(1), rs.getString(2), rs.getString(3)), projectId, hash, excludeId).stream().findFirst();
    }

    @Override
    public List<Row> list(long ownerId, Collection<Long> readableProjectIds, Long projectFilter, String query) {
        return listOfType("DAILY", ownerId, readableProjectIds, projectFilter, query);
    }

    private List<Row> listOfType(String reportType, long ownerId, Collection<Long> readableProjectIds, Long projectFilter, String query) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT r.id, r.project_id, p.name, r.owner_id, u.full_name, r.state, r.period_date, r.title, r.updated_at, "
                + "r.approver_id, r.escalated_at, dec.full_name, r.review_comment "
                + "FROM status_report r JOIN project p ON p.id = r.project_id JOIN app_user u ON u.id = r.owner_id "
                + "LEFT JOIN app_user dec ON dec.id = r.decided_by "
                + "WHERE r.report_type = ? AND r.superseded_at IS NULL AND (r.owner_id = ?");
        args.add(typeOf(reportType));
        args.add(ownerId);
        if (!readableProjectIds.isEmpty()) {
            sql.append(" OR r.project_id IN (");
            int k = 0;
            for (Long pid : readableProjectIds) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(pid); }
            sql.append(")");
        }
        sql.append(")");
        if (projectFilter != null) { sql.append(" AND r.project_id = ?"); args.add(projectFilter); }
        if (query != null && !query.isBlank()) {
            String like = "%" + query.trim().toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND (LOWER(COALESCE(r.title, '')) LIKE ? ESCAPE '!' OR LOWER(p.name) LIKE ? ESCAPE '!')");
            args.add(like); args.add(like);
        }
        sql.append(" ORDER BY r.period_date DESC NULLS FIRST, r.id DESC LIMIT 500");
        return jdbc.query(sql.toString(), (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getObject(7, LocalDate.class), rs.getString(8), instant(rs, 9),
                rs.getObject(10) == null ? null : rs.getLong(10), instant(rs, 11), rs.getString(12), rs.getString(13)), args.toArray());
    }

    @Override
    public Map<String, Integer> counts(long ownerId, Long projectFilter) {
        return countsOfType("DAILY", ownerId, projectFilter);
    }

    private Map<String, Integer> countsOfType(String reportType, long ownerId, Long projectFilter) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String s : new String[]{"DRAFT", "SUBMITTED", "ESCALATED", "APPROVED", "SENT_BACK"}) out.put(s, 0);
        // a SUBMITTED report that has escalated is counted as ESCALATED, not as waiting for the Team Lead
        String sql = "SELECT CASE WHEN state = 'SUBMITTED' AND escalated_at IS NOT NULL THEN 'ESCALATED' ELSE state END AS s, COUNT(*) "
                + "FROM status_report WHERE owner_id = ? AND report_type = ? AND superseded_at IS NULL"
                + (projectFilter == null ? "" : " AND project_id = ?") + " GROUP BY 1";
        Object[] args = projectFilter == null ? new Object[]{ownerId, typeOf(reportType)} : new Object[]{ownerId, typeOf(reportType), projectFilter};
        jdbc.query(sql, rs -> { out.put(rs.getString(1), rs.getInt(2)); }, args);
        return out;
    }

    @Override
    public Set<LocalDate> excusedDates(long projectId, LocalDate from, LocalDate to) {
        return new HashSet<>(jdbc.query("SELECT excused_date FROM status_report_excuse WHERE project_id = ? AND excused_date BETWEEN ? AND ?",
                (rs, i) -> rs.getObject(1, LocalDate.class), projectId, from, to));
    }

    /* --------------------------------------------------------------------------------------------- helpers */

    private static String t(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static LocalDate date(String s) {
        return DailyReportValidator.parseDate(s);
    }

    private static Integer num(String s) {
        Long n = DailyReportValidator.parseWhole(s);
        return n == null ? null : (int) (long) n;
    }

    private static String str(ResultSet rs, int col) throws SQLException {
        Object o = rs.getObject(col);
        return o == null ? null : String.valueOf(o);
    }

    private static String str(ResultSet rs, String col) throws SQLException {
        Object o = rs.getObject(col);
        return o == null ? null : String.valueOf(o);
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
