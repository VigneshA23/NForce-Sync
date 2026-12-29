package com.nforceone.sync.auth;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long>, JpaSpecificationExecutor<AppUser> {

    // Deleted-inclusive: use only when historical/audit lookup is needed
    Optional<AppUser> findByEmail(String email);

    // Active-only variants: use for all authentication and actor resolution
    Optional<AppUser> findByEmailAndDeletedAtIsNull(String email);

    // SYNC-932: the per-request "is this token holder still allowed in" check (JwtFilter) — a cheap indexed lookup, no entity load.
    boolean existsByEmailAndStatusAndDeletedAtIsNull(String email, AppUser.Status status);

    // Only counts non-deleted rows — mirrors the partial unique index from V23
    boolean existsByEmailAndDeletedAtIsNull(String email);

    boolean existsByEmployeeCode(String employeeCode);

    // Active-only variant — mirrors existsByEmailAndDeletedAtIsNull so a soft-deleted user's
    // employee code can be reused, the same way their email can be.
    boolean existsByEmployeeCodeAndDeletedAtIsNull(String employeeCode);

    // Highest number among 5-digit NF-##### codes (soft-deleted rows included — the unique
    // constraint still covers them). Used to assign a placeholder code when an admin creates a
    // user without an Employee ID, so creation never depends on a DB trigger being present.
    @Query(value = "SELECT COALESCE(MAX(CAST(SUBSTRING(employee_code FROM 4) AS INTEGER)), 0) "
            + "FROM app_user WHERE employee_code ~ '^NF-[0-9]{5}$'", nativeQuery = true)
    long maxPlaceholderCodeNumber();
    // Identity lookups for the Status Report POC eligibility check (a machine caller names a person by employee code or
    // email). The live row wins; the deleted-inclusive lists are only the fallback. A soft-deleted user's EMAIL can be reused by
    // someone else (V23 partial unique index), so the email lookup must not be an Optional. The employee code is still
    // table-wide UNIQUE (V2; no migration relaxed it), so there is at most one row per code and the list is only defensive.
    Optional<AppUser> findByEmployeeCodeAndDeletedAtIsNull(String employeeCode);

    java.util.List<AppUser> findAllByEmployeeCode(String employeeCode);

    java.util.List<AppUser> findAllByEmail(String email);

    // Fix 3: JOIN FETCH manager + createdBy to avoid N+1 lazy-load round trips to Neon
    // Also excludes soft-deleted users (deleted_at IS NULL)
    @Query("SELECT u FROM AppUser u LEFT JOIN FETCH u.manager LEFT JOIN FETCH u.createdBy WHERE u.deletedAt IS NULL ORDER BY u.employeeCode ASC")
    List<AppUser> findAllWithRelationsOrderByEmployeeCodeAsc();

    // Keep original for backward compatibility (used by setStatus, etc.)
    List<AppUser> findAllByOrderByEmployeeCodeAsc();

    // Workspace search (name/email/role/location) — see UserSpecs
    @EntityGraph(attributePaths = {"manager", "createdBy"})
    List<AppUser> findAll(Specification<AppUser> spec, Sort sort);

    long countByStatus(AppUser.Status status);

    List<AppUser> findByStatus(AppUser.Status status);

    long countByRole(AppUser.Role role);

    long countByRoleAndStatus(AppUser.Role role, AppUser.Status status);

    // Admin dashboard KPIs must exclude soft-deleted users — a soft-deleted user keeps
    // status=INACTIVE forever (see UserService.softDeleteUser), so the plain
    // countByStatus/findByStatus/countByRole above would otherwise count them as inactive
    // indefinitely even after deletion.
    long countByDeletedAtIsNull();

    long countByStatusAndDeletedAtIsNull(AppUser.Status status);

    List<AppUser> findByStatusAndDeletedAtIsNull(AppUser.Status status);

    long countByRoleAndDeletedAtIsNull(AppUser.Role role);

    // Replaces 11 individual count calls in AdminStatsController — one round-trip for all role+status counts
    @Query("SELECT u.role, u.status, count(u) FROM AppUser u WHERE u.deletedAt IS NULL GROUP BY u.role, u.status")
    List<Object[]> countGroupedByRoleAndStatus();

    // Projection query — avoids loading full entities just for name strings
    @Query("SELECT u.fullName FROM AppUser u WHERE u.status = com.nforceone.sync.auth.AppUser.Status.INACTIVE AND u.deletedAt IS NULL")
    List<String> findInactiveUserNames();

    List<AppUser> findByManagerId(Long managerId);

    boolean existsByManagerIdAndDeletedAtIsNull(Long managerId);

    List<AppUser> findByRoleAndStatusAndDeletedAtIsNullOrderByFullNameAsc(AppUser.Role role,
                                                                         AppUser.Status status);

    List<AppUser> findByRoleInAndStatusAndDeletedAtIsNullOrderByFullNameAsc(
            Collection<AppUser.Role> roles, AppUser.Status status);

    // Fix 2: FK reference checks before deleting org master records
    long countByDepartmentId(Long departmentId);

    long countByDesignationId(Long designationId);

    long countByLocationId(Long locationId);

    List<AppUser> findByStatusAndDeletedAtIsNullOrderByFullNameAsc(AppUser.Status status);

    /** Everyone currently on a given shift — the audience for that shift's EOD cutoff reminder. */
    List<AppUser> findByShiftIdAndStatusAndDeletedAtIsNull(Long shiftId, AppUser.Status status);

    /** All active users whose role is NOT in the excluded set — used for the lead dropdown (exclude PM only). */
    List<AppUser> findByRoleNotInAndStatusAndDeletedAtIsNullOrderByFullNameAsc(
            java.util.Collection<AppUser.Role> excludedRoles, AppUser.Status status);

    // ── Admin Dashboard: org breakdowns ─────────────────────────────────────────

    // One GROUP BY for the dashboard's department headcount bars — departmentId is nullable
    // (row[0] may be null for a user with no department assigned yet), resolved to a
    // department name (or "Unassigned") by the caller.
    @Query("SELECT u.departmentId, count(u) FROM AppUser u " +
           "WHERE u.deletedAt IS NULL AND u.status = com.nforceone.sync.auth.AppUser.Status.ACTIVE " +
           "GROUP BY u.departmentId")
    List<Object[]> countActiveGroupedByDepartment();

    @Query("SELECT u.locationId, count(u) FROM AppUser u " +
           "WHERE u.deletedAt IS NULL AND u.status = com.nforceone.sync.auth.AppUser.Status.ACTIVE " +
           "GROUP BY u.locationId")
    List<Object[]> countActiveGroupedByLocation();

    // Recently-joined headcount/roster for the dashboard's "New Joiners" card — mirrors
    // findInactiveUserNames (projection query, no full entity load).
    long countByCreatedAtAfterAndDeletedAtIsNull(OffsetDateTime since);

    @Query("SELECT u.fullName FROM AppUser u WHERE u.createdAt > :since AND u.deletedAt IS NULL " +
           "ORDER BY u.createdAt DESC")
    List<String> findRecentlyJoinedUserNames(@Param("since") OffsetDateTime since);
}
