package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.daily.DailyReportDtos;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** The {@code project_sprint} table through plain JDBC. No JPA entity, so a backend without V123 breaks nothing else. */
@Repository
public class JdbcSprintPlanStore implements SprintPlanStore {

    private final JdbcTemplate jdbc;
    private final AtomicBoolean schemaKnown = new AtomicBoolean(false);

    public JdbcSprintPlanStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireSchema() {
        if (schemaKnown.get()) return;
        Boolean ok;
        try {
            ok = jdbc.queryForObject("SELECT to_regclass('project_sprint') IS NOT NULL", Boolean.class);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
        if (!Boolean.TRUE.equals(ok)) throw unavailable(null);
        schemaKnown.set(true);
    }

    private static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "The sprint plan is not available yet: this database does not have the sprint plan table (V123).", cause);
    }

    @Override
    public List<DailyReportDtos.Sprint> list(long projectId) {
        return jdbc.query("SELECT sprint_number, start_date, end_date FROM project_sprint WHERE project_id = ? ORDER BY sprint_number",
                (rs, i) -> new DailyReportDtos.Sprint(rs.getInt(1), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class)), projectId);
    }

    @Override
    public void upsert(long projectId, int number, LocalDate start, LocalDate end, long createdBy) {
        jdbc.update("INSERT INTO project_sprint (project_id, sprint_number, start_date, end_date, created_by) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (project_id, sprint_number) DO UPDATE SET start_date = EXCLUDED.start_date, end_date = EXCLUDED.end_date",
                projectId, number, start, end, createdBy);
    }

    @Override
    public boolean remove(long projectId, int number) {
        return jdbc.update("DELETE FROM project_sprint WHERE project_id = ? AND sprint_number = ?", projectId, number) == 1;
    }
}
