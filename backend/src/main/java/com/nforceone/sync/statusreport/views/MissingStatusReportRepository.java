package com.nforceone.sync.statusreport.views;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plain-JDBC reads and writes behind the Missing status reports tab: when each project's current POC was assigned (from the audit log, since
 * no column stores it) and the once-per-project-per-day reminder lock (V124, proposed). No entity maps to either, so a database without V124 breaks nothing
 * else: listing works, and only sending answers a 503.
 */
@Repository
public class MissingStatusReportRepository {

    private final JdbcTemplate jdbc;
    private volatile boolean reminderTable;   // cached once it has answered yes

    public MissingStatusReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * When each project's CURRENT POC was assigned: the latest POC-change audit row of the project whose new POC is {@code pocId}. A project
     * with none (a POC set before the audit existed) is simply absent from the map; the caller falls back to the project's own first owed day.
     */
    public Map<Long, Instant> pocAssignedAt(Map<Long, Long> pocByProject) {
        Map<Long, Instant> out = new HashMap<>();
        if (pocByProject.isEmpty()) return out;
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT a.entity_id, a.after_value::jsonb ->> 'statusReportPocId', MAX(a.occurred_at) FROM audit_log a "
                + "WHERE a.entity_type = 'PROJECT' AND a.action = 'STATUS_REPORT_POC_CHANGED' AND a.entity_id IN (");
        int k = 0;
        for (Long id : pocByProject.keySet()) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(id); }
        sql.append(") GROUP BY 1, 2");
        jdbc.query(sql.toString(), rs -> {
            long project = rs.getLong(1);
            String poc = rs.getString(2);
            if (poc != null && poc.equals(String.valueOf(pocByProject.get(project)))) {
                OffsetDateTime at = rs.getObject(3, OffsetDateTime.class);
                if (at != null) out.put(project, at.toInstant());
            }
        }, args.toArray());
        return out;
    }

    /** Is V124 in this database? Cheap once it has answered yes. */
    public boolean hasReminderTable() {
        if (reminderTable) return true;
        Boolean yes = jdbc.queryForObject("SELECT to_regclass('status_report_missing_reminder') IS NOT NULL", Boolean.class);
        reminderTable = Boolean.TRUE.equals(yes);
        return reminderTable;
    }

    /** The reason sending needs V124: a 503 that says so. */
    public void requireReminderTable() {
        if (!hasReminderTable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Reminders are not available yet: the database is missing migration V124 (status_report_missing_reminder).");
        }
    }

    /** When each of these projects' POC was last reminded on {@code day}; a project not reminded that day is absent. Empty when V124 is not there. */
    public Map<Long, Instant> remindedAt(Collection<Long> projectIds, LocalDate day) {
        Map<Long, Instant> out = new HashMap<>();
        if (projectIds.isEmpty() || !hasReminderTable()) return out;
        List<Object> args = new ArrayList<>();
        args.add(day);
        StringBuilder sql = new StringBuilder("SELECT project_id, sent_at FROM status_report_missing_reminder WHERE remind_date = ? AND project_id IN (");
        int k = 0;
        for (Long id : projectIds) { sql.append(k++ > 0 ? ", ?" : "?"); args.add(id); }
        sql.append(")");
        jdbc.query(sql.toString(), rs -> {
            OffsetDateTime at = rs.getObject(2, OffsetDateTime.class);
            if (at != null) out.put(rs.getLong(1), at.toInstant());
        }, args.toArray());
        return out;
    }

    /**
     * Takes today's lock for the project. True when this call inserted the row (so it, and only it, may send); false when the project was
     * already reminded that day. Run in the same transaction as the notification and the audit event.
     */
    public boolean tryLock(long projectId, LocalDate day, long pocId, long sentBy, String dates) {
        requireReminderTable();
        return jdbc.update("INSERT INTO status_report_missing_reminder (project_id, remind_date, poc_id, sent_by, dates) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (project_id, remind_date) DO NOTHING", projectId, day, pocId, sentBy, dates) == 1;
    }
}
