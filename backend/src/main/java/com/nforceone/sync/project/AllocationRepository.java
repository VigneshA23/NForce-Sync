package com.nforceone.sync.project;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

public interface AllocationRepository extends JpaRepository<Allocation, Long> {

    /**
     * THE definition of "allocated on :today" (alias {@code a} = Allocation): the window has started and has not ended,
     * both ends inclusive, an open end (null) never ends. Every Status Report POC rule — the candidate list, the
     * eligibility check on save, and the later auto-clear hooks, the daily job and the capabilities — builds on this one
     * fragment, so they cannot drift apart. {@code :today} always comes from BusinessClock, never the JVM zone.
     */
    String ALLOCATED_ON = "a.effectiveFrom <= :today AND (a.effectiveTo IS NULL OR a.effectiveTo >= :today)";

    /** Is this employee allocated to this project on {@code today} — through ANY of their allocation rows? */
    @Query("SELECT COUNT(a) > 0 FROM Allocation a " +
           "WHERE a.project.id = :projectId AND a.employee.id = :employeeId AND " + ALLOCATED_ON)
    boolean isAllocatedOn(@Param("projectId") Long projectId,
                          @Param("employeeId") Long employeeId,
                          @Param("today") LocalDate today);

    /**
     * Status Report POC candidates: ACTIVE, non-deleted users allocated to the project on {@code today}, filtered by a
     * name pattern (already lower-cased, with {@code % _ !} escaped using {@code !} as the escape character by the caller)
     * and returned as id + name only — nothing else about a user leaves through this query.
     */
    @Query("SELECT DISTINCT new com.nforceone.sync.statusreport.dto.PocCandidateDto(u.id, u.fullName) " +
           "FROM Allocation a JOIN a.employee u " +
           "WHERE a.project.id = :projectId " +
           "AND u.status = com.nforceone.sync.auth.AppUser.Status.ACTIVE AND u.deletedAt IS NULL " +
           "AND LOWER(u.fullName) LIKE :pattern ESCAPE '!' " +
           "AND " + ALLOCATED_ON + " " +
           "ORDER BY u.fullName ASC, u.id ASC")
    List<PocCandidateDto> findPocCandidates(@Param("projectId") Long projectId,
                                            @Param("today") LocalDate today,
                                            @Param("pattern") String pattern,
                                            Pageable page);

    List<Allocation> findByEmployeeId(Long employeeId);
    List<Allocation> findByProjectId(Long projectId);

    /**
     * Active team members for a Team Lead: distinct employees with an active allocation
     * (effectiveFrom <= today AND effectiveTo IS NULL OR effectiveTo >= today) on any project
     * where project.lead_id = leadId, excluding the lead themselves.
     * Used by TeamLeadService.activeMembers() — the Phase 7b allocation-based "my team" definition.
     */
    @Query("SELECT DISTINCT a.employee FROM Allocation a " +
           "JOIN a.project p " +
           "WHERE p.lead.id = :leadId " +
           "AND a.employee.id <> :leadId " +
           "AND a.employee.status = com.nforceone.sync.auth.AppUser.Status.ACTIVE " +
           "AND a.employee.deletedAt IS NULL " +
           "AND a.effectiveFrom <= :today " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :today)")
    List<AppUser> findActiveMembersByProjectLead(@Param("leadId") Long leadId,
                                                  @Param("today") LocalDate today);

    // JOIN FETCH employee + project to avoid N+1 lazy-load round trips when listing
    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee JOIN FETCH a.project ORDER BY a.effectiveFrom DESC")
    List<Allocation> findAllWithRefsOrderByEffectiveFromDesc();

    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee JOIN FETCH a.project " +
           "WHERE a.project.id = :projectId ORDER BY a.effectiveFrom DESC")
    List<Allocation> findByProjectIdWithRefs(@Param("projectId") Long projectId);

    // Every allocation on a project this Team Lead leads (Project.lead — the Team Lead assignment;
    // Project.pm is the overseeing Project Manager and must not leak in here) — backs Super Admin's
    // read-only "view as Team Lead" Resource Allocation visibility (Reportee Views enhancement).
    // Filters via a join on project.lead.id rather than fetching lead eagerly, so this costs no
    // extra round trip per row.
    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee JOIN FETCH a.project p " +
           "WHERE p.lead.id = :teamLeadId ORDER BY a.effectiveFrom DESC")
    List<Allocation> findByProjectLeadIdWithRefs(@Param("teamLeadId") Long teamLeadId);

    // PM scope check: is this employee allocated (effective-dated, overlapping [from, to]) to any of the
    // given projects? Backs per-employee access by id for a Project Manager (PmScopeService#isMember).
    @Query("SELECT COUNT(a) > 0 FROM Allocation a " +
           "WHERE a.employee.id = :employeeId AND a.project.id IN :projectIds " +
           "AND a.effectiveFrom <= :to AND (a.effectiveTo IS NULL OR a.effectiveTo >= :from)")
    boolean existsMemberOnProjects(@Param("employeeId") Long employeeId,
                                   @Param("projectIds") java.util.Collection<Long> projectIds,
                                   @Param("from") LocalDate from,
                                   @Param("to") LocalDate to);

    /**
     * Headcount for the Projects tab. Counts only EMPLOYEE-role allocations so the number agrees
     * with the rows the Allocation tab actually shows — a plain count would include leads and
     * back-office accounts that are filtered out of the list.
     */
    @Query("SELECT COUNT(a) FROM Allocation a WHERE a.project.id = :projectId AND a.employee.role = :role")
    long countByProjectIdAndEmployeeRole(@Param("projectId") Long projectId,
                                        @Param("role") AppUser.Role role);

    /**
     * Currently active headcount for the Team Lead "My Projects" list — distinct employees (not
     * raw allocation rows) whose EMPLOYEE-role allocation on the project is active as of {@code
     * onDate}. Unlike {@link #countByProjectIdAndEmployeeRole} (used by the Employee/PM project
     * lists, left as-is), this is date-scoped and DISTINCTs by employee, so a re-assigned
     * employee (two Allocation rows on the same project) is not double-counted and a since-ended
     * allocation is not stale-counted — keeping "Team Size" consistent with the Project Details
     * popup's "Assigned Employees" list, which applies this same active-date scoping.
     */
    @Query("SELECT COUNT(DISTINCT a.employee.id) FROM Allocation a " +
           "WHERE a.project.id = :projectId AND a.employee.role = :role " +
           "AND a.effectiveFrom <= :onDate " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :onDate)")
    long countActiveDistinctByProjectIdAndEmployeeRole(@Param("projectId") Long projectId,
                                                        @Param("role") AppUser.Role role,
                                                        @Param("onDate") LocalDate onDate);

    /**
     * Existing allocations of the same employee to the same project whose window overlaps
     * [newFrom, newTo]. Both windows are inclusive at both ends, so windows that merely touch —
     * one ends 31-07, the next starts 01-08 — do NOT overlap, which is what makes a genuine
     * re-assignment legal.
     *
     * <p>Callers substitute {@link Allocation#OPEN_ENDED} for a null end date on both sides (the
     * stored one via COALESCE, the incoming one before binding), so no parameter is ever null.
     * {@code excludeId} is the row being edited, or -1 on create; a sentinel for the same reason.
     *
     * <p>Returns a list rather than Optional: data predating V54 can hold more than one overlapping
     * row, and a single-result query would fail on those instead of reporting the conflict.
     */
    @Query("SELECT a FROM Allocation a " +
           "WHERE a.employee.id = :employeeId " +
           "AND a.project.id = :projectId " +
           "AND a.id <> :excludeId " +
           "AND a.effectiveFrom <= :newTo " +
           "AND COALESCE(a.effectiveTo, :openEnded) >= :newFrom " +
           "ORDER BY a.effectiveFrom ASC")
    List<Allocation> findOverlapping(@Param("employeeId") Long employeeId,
                                     @Param("projectId") Long projectId,
                                     @Param("newFrom") LocalDate newFrom,
                                     @Param("newTo") LocalDate newTo,
                                     @Param("openEnded") LocalDate openEnded,
                                     @Param("excludeId") Long excludeId);

    /**
     * Same overlap idiom as {@link #findOverlapping}, but across every project the employee holds
     * rather than one specific project — the pool that a "total allocation cannot exceed 100%"
     * check has to sum. Deliberately excludes only {@code excludeId} (the row being edited, or -1
     * on create), not by project, since a capacity ceiling applies to the employee as a whole.
     */
    @Query("SELECT a FROM Allocation a " +
           "WHERE a.employee.id = :employeeId " +
           "AND a.id <> :excludeId " +
           "AND a.effectiveFrom <= :newTo " +
           "AND COALESCE(a.effectiveTo, :openEnded) >= :newFrom")
    List<Allocation> findOverlappingForEmployee(@Param("employeeId") Long employeeId,
                                                @Param("newFrom") LocalDate newFrom,
                                                @Param("newTo") LocalDate newTo,
                                                @Param("openEnded") LocalDate openEnded,
                                                @Param("excludeId") Long excludeId);

    // Project Dashboard: every allocation on one of a PM's projects whose effective window
    // overlaps the requested date range, with employee+project JOIN FETCHed to avoid N+1.
    // employee.manager is ALSO eager-fetched: ProjectDashboardService's teamManagerId filter and
    // its Missing EOD breakdown (computeMissingEod, which reports each employee's manager name)
    // both read it — without this, each was its own lazy-load round trip per employee, an N+1
    // that (with several employees behind missing EODs) dominated the dashboard's own load time.
    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee emp LEFT JOIN FETCH emp.manager JOIN FETCH a.project " +
           "WHERE a.project.id IN :projectIds " +
           "AND a.effectiveFrom <= :to " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :from) " +
           "ORDER BY a.project.name ASC, a.employee.fullName ASC")
    List<Allocation> findActiveInRangeForProjects(@Param("projectIds") List<Long> projectIds,
                                                   @Param("from") LocalDate from,
                                                   @Param("to") LocalDate to);

    // Team Lead Reports: all allocations for a set of employees (manager_id scoping),
    // used to populate the project/client filter dropdowns.
    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee JOIN FETCH a.project " +
           "WHERE a.employee.id IN :employeeIds " +
           "ORDER BY a.project.name ASC, a.employee.fullName ASC")
    List<Allocation> findByEmployeeIdIn(@Param("employeeIds") List<Long> employeeIds);

    // Team Lead Reports: active allocations for a team within a date range — used to narrow
    // results when a project filter is applied.
    @Query("SELECT a FROM Allocation a JOIN FETCH a.employee JOIN FETCH a.project " +
           "WHERE a.employee.id IN :employeeIds " +
           "AND a.effectiveFrom <= :to " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :from) " +
           "ORDER BY a.project.name ASC, a.employee.fullName ASC")
    List<Allocation> findActiveInRangeForEmployees(@Param("employeeIds") List<Long> employeeIds,
                                                    @Param("from") LocalDate from,
                                                    @Param("to") LocalDate to);

    /**
     * Which of these employees were assigned to any project on {@code date} — the EOD cutoff
     * reminder's test for "owes an EOD at all".
     *
     * Ids only, with no JOIN FETCH: the scheduler runs every 15 minutes over every shift member
     * and needs a membership test, not the allocation rows themselves.
     */
    @Query("SELECT DISTINCT a.employee.id FROM Allocation a "
         + "WHERE a.employee.id IN :employeeIds "
         + "AND a.effectiveFrom <= :date "
         + "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :date)")
    Set<Long> findEmployeeIdsAllocatedOn(@Param("employeeIds") List<Long> employeeIds,
                                         @Param("date") LocalDate date);

    /**
     * Is this employee on an ACTIVE project on {@code date}? The effective-dated test of
     * {@link #findEmployeeIdsAllocatedOn} (both ends inclusive, null end = open-ended) plus
     * {@code project.status = ACTIVE}: an allocation to an INACTIVE, COMPLETED or ON_HOLD project
     * does not count. Backs BenchModePolicy; the older query is left as-is for its other callers.
     */
    @Query("SELECT COUNT(a) > 0 FROM Allocation a " +
           "WHERE a.employee.id = :employeeId " +
           "AND a.project.status = com.nforceone.sync.project.Project.Status.ACTIVE " +
           "AND (a.project.endDate IS NULL OR a.project.endDate > :date) " +      // SYNC-924: an ended project is no allocation from its end date
           "AND a.effectiveFrom <= :date " +
           "AND (a.effectiveTo IS NULL OR a.effectiveTo >= :date)")
    boolean existsActiveProjectAllocationOn(@Param("employeeId") Long employeeId,
                                            @Param("date") LocalDate date);

    @Query("SELECT COUNT(a) FROM Allocation a WHERE a.employee.id = :userId AND a.project.id = :projectId " +
           "AND a.effectiveFrom <= :today AND (a.effectiveTo IS NULL OR a.effectiveTo >= :today)")
    long countActiveByEmployeeIdAndProjectId(@Param("userId") Long userId,
                                              @Param("projectId") Long projectId,
                                              @Param("today") LocalDate today);

    /**
     * Did this person have a row on this project that ENDED before {@code today}? Only used to tell, when the daily re-check
     * finds a POC no longer allocated, whether their allocation simply ran out (ALLOCATION_ENDED) or there is no such history
     * (NOT_ALLOCATED). Never part of the validity rule itself.
     */
    @Query("SELECT COUNT(a) > 0 FROM Allocation a WHERE a.project.id = :projectId AND a.employee.id = :employeeId " +
           "AND a.effectiveTo IS NOT NULL AND a.effectiveTo < :today")
    boolean existsEndedBefore(@Param("projectId") Long projectId,
                              @Param("employeeId") Long employeeId,
                              @Param("today") LocalDate today);
}
