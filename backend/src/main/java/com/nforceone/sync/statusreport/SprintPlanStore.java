package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.daily.DailyReportDtos;

import java.time.LocalDate;
import java.util.List;

/**
 * Persistence for a project's sprint plan (table {@code project_sprint}, V123). An interface so the rules are tested against an
 * in-memory fake; the real one is {@link JdbcSprintPlanStore} (plain JDBC, no JPA entity, like the Status Report store).
 */
public interface SprintPlanStore {

    /** Answers a clear 503 until the table exists (a database without V123). Cheap once it has answered yes. */
    void requireSchema();

    /** The project's sprints in sprint-number order; empty when nothing is planned. */
    List<DailyReportDtos.Sprint> list(long projectId);

    /** Adds the sprint, or changes the dates of the one that already has this number (the number is unique per project). */
    void upsert(long projectId, int number, LocalDate start, LocalDate end, long createdBy);

    /** Removes the sprint; false when the project has no such sprint. */
    boolean remove(long projectId, int number);
}
