package com.nforceone.sync.project;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface ProjectRepository extends JpaRepository<Project, Long> {

    /**
     * The ONLY writers of project.status_report_poc_id / status_report_poc_version (V119): set the POC and bump the version
     * in one statement, but only while the version is still the one the caller read (compare-and-increment). 0 rows = lost
     * the race. Native on purpose (the entity maps both columns read-only); flush + clear so the persistence context never
     * serves a stale copy afterwards. Set and clear are two statements because a bound NULL has no reliable JDBC type.
     * Called ONLY by statusreport.PocWriter, which also writes the audit row in the same transaction.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE project SET status_report_poc_id = :newPocId, " +
                   "status_report_poc_version = status_report_poc_version + 1 " +
                   "WHERE id = :projectId AND status_report_poc_version = :expectedVersion", nativeQuery = true)
    int compareAndSetStatusReportPoc(@Param("projectId") Long projectId,
                                     @Param("newPocId") Long newPocId,
                                     @Param("expectedVersion") int expectedVersion);

    /** As {@link #compareAndSetStatusReportPoc} but clears the POC (Story 2/3 callers; PocWriter picks the statement). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE project SET status_report_poc_id = NULL, " +
                   "status_report_poc_version = status_report_poc_version + 1 " +
                   "WHERE id = :projectId AND status_report_poc_version = :expectedVersion", nativeQuery = true)
    int compareAndClearStatusReportPoc(@Param("projectId") Long projectId,
                                       @Param("expectedVersion") int expectedVersion);

    /**
     * Ids of the projects whose Status Report POC is this user, ASCENDING. Story 3: when one person is POC of several projects
     * and stops qualifying, every caller clears them in this one order, so two concurrent clears can never lock the rows in
     * opposite orders and deadlock. Native, read-only (the entity maps the column read-only).
     */
    @Query(value = "SELECT id FROM project WHERE status_report_poc_id = :userId ORDER BY id", nativeQuery = true)
    List<Long> findProjectIdsWherePocIs(@Param("userId") Long userId);

    /** Ids of every project that has a POC, ascending (served by the partial index): the daily re-check works through these. */
    @Query(value = "SELECT id FROM project WHERE status_report_poc_id IS NOT NULL ORDER BY id", nativeQuery = true)
    List<Long> findProjectIdsWithPoc();

    /** The Admin POC-coverage list: projects in any of the given statuses, by name. Lazy PM is read inside the caller's transaction. */
    List<Project> findByStatusInOrderByNameAsc(java.util.Collection<Project.Status> statuses);

    boolean existsByCode(String code);

    /** Case-insensitive lookup by Sync project code (the status-app's sync_code is this same field). A list: the code is unique only by exact text. */
    List<Project> findByCodeIgnoreCase(String code);

    /** Uniqueness check for an edit — excludes the project being edited from the clash test. */
    boolean existsByCodeAndIdNot(String code, Long id);

    /** SYNC-924: the projects (in these statuses) whose end date is {@code date} or earlier. */
    List<Project> findByStatusInAndEndDateLessThanEqual(java.util.Collection<Project.Status> statuses, LocalDate date);

    // Projects the employee may log EOD time against on a given date: an allocation whose
    // effective window covers that date, on a project with the given status (callers pass ACTIVE).
    // DISTINCT because an employee may hold several NON-overlapping rows for the same project (leaving and
    // rejoining); overlapping rows are refused (AllocationService.requireNoOverlap, V54).
    @Query("SELECT DISTINCT a.project FROM Allocation a " +
           "WHERE a.employee.id = :employeeId " +
           "AND a.project.status = :status " +
           "AND (a.project.endDate IS NULL OR a.project.endDate > :onDate) " +      // SYNC-924: nothing is booked on or after the project's end date
           "AND a.effectiveFrom <= :onDate " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :onDate) " +
           "ORDER BY a.project.name ASC")
    List<Project> findAllocatedToEmployeeOnDate(@Param("employeeId") Long employeeId,
                                                @Param("onDate") LocalDate onDate,
                                                @Param("status") Project.Status status);

    // JOIN FETCH lead to avoid N+1 lazy-load round trips when listing for management view
    @org.springframework.data.jpa.repository.Query(
            "SELECT p FROM Project p LEFT JOIN FETCH p.lead ORDER BY p.name ASC")
    List<Project> findAllWithPmOrderByNameAsc();

    /**
     * Projects a given PM oversees — the scope for the Project Dashboard and the PM reports.
     * Keys off {@code pm} (the actual PM field after Phase 4 rename).
     */
    List<Project> findByPmIdOrderByNameAsc(Long pmId);

    /** FK guard for deleting a project type. */
    long countByProjectTypeId(Long projectTypeId);

    /** Org-wide project-status distribution — backs the Super Admin Executive Dashboard. */
    @Query("SELECT p.status, COUNT(p) FROM Project p GROUP BY p.status")
    List<Object[]> countGroupedByStatus();

    /** True when the given user is the assigned lead of at least one project in the given status. */
    boolean existsByLeadIdAndStatus(Long leadId, Project.Status status);

    /** True when the given user is the assigned PM of at least one project in the given status. */
    boolean existsByPmIdAndStatus(Long pmId, Project.Status status);

    /** Grouped-headcount idiom, keyed on project type. */
    @Query("SELECT p.projectType.id, COUNT(DISTINCT a.employee.id) " +
           "FROM Allocation a JOIN a.project p " +
           "WHERE a.effectiveFrom <= :today " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :today) " +
           "GROUP BY p.projectType.id")
    List<Object[]> countCurrentEmployeesByProjectType(@Param("today") LocalDate today);

    // "My Projects" for an Employee (and, historically, mis-used for the Team Lead's own list
    // too): the given AppUser's OWN allocation rows — i.e. projects they are personally staffed
    // on. Still correct for that purpose; it is NOT who a project's assigned Team Lead is, so it
    // must not be used to scope the Team Lead "My Projects" list (see findByLeadIdOrderByNameAsc).
    @Query("SELECT DISTINCT a.project FROM Allocation a LEFT JOIN FETCH a.project.lead " +
           "WHERE a.employee.id = :teamLeadId " +
           "AND a.effectiveFrom <= :onDate " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :onDate) " +
           "ORDER BY a.project.name ASC")
    List<Project> findAllocatedToTeamLeadOnDate(@Param("teamLeadId") Long teamLeadId,
                                                @Param("onDate") LocalDate onDate);

    /**
     * Projects actually assigned to this Team Lead — keyed on {@code Project.lead} (the
     * {@code lead_id} column after Phase 4 rename). Source of truth for the Team Lead
     * "My Projects" list.
     */
    @Query("SELECT p FROM Project p LEFT JOIN FETCH p.lead WHERE p.lead.id = :teamLeadId ORDER BY p.name ASC")
    List<Project> findByLeadIdOrderByNameAsc(@Param("teamLeadId") Long teamLeadId);
}
