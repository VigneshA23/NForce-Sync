package com.nforceone.sync.project;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Optional;

/**
 * SYNC-925: the latest day a project already has records for, so its end date cannot be set earlier than them. Two sources, each
 * optional in an older database: the Daily status reports (a live, not superseded report, drafts included) and the employees' EOD
 * entries (any entry with a task booked on the project, drafts included).
 */
@Component
public class ProjectRecordDates {

    private final JdbcTemplate jdbc;

    public ProjectRecordDates(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest period_date of the project's live Daily status reports. */
    public Optional<LocalDate> latestStatusReportDate(long projectId) {
        if (!exists("status_report")) return Optional.empty();
        return Optional.ofNullable(jdbc.queryForObject(
                "SELECT MAX(period_date) FROM status_report WHERE project_id = ? AND report_type = 'DAILY' AND superseded_at IS NULL",
                LocalDate.class, projectId));
    }

    /** The latest entry date of an EOD with a task on the project. */
    public Optional<LocalDate> latestEodDate(long projectId) {
        return Optional.ofNullable(jdbc.queryForObject(
                "SELECT MAX(e.entry_date) FROM eod_task t JOIN eod_entry e ON e.id = t.eod_entry_id WHERE t.project_id = ?",
                LocalDate.class, projectId));
    }

    private boolean exists(String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table));
    }
}
