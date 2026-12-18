package com.nforceone.sync.auth;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    @EntityGraph(attributePaths = {"actor"})
    Page<AuditLog> findAll(Specification<AuditLog> spec, Pageable pageable);

    @EntityGraph(attributePaths = {"actor"})
    Optional<AuditLog> findById(Long id);

    @EntityGraph(attributePaths = {"actor"})
    List<AuditLog> findTop5ByOrderByOccurredAtDesc();

    long countByOccurredAtAfter(OffsetDateTime since);

    Optional<AuditLog> findTopByEntityTypeAndEntityIdAndActionOrderByOccurredAtDescIdDesc(String entityType, Long entityId, String action);

    boolean existsByEntityTypeAndEntityIdAndAction(String entityType, Long entityId, String action);

    // Dashboard "Recent Activity" / "Audit Events (24h)" — admin/config-level events only.
    // Routine EOD approvals are excluded here (high volume, not admin-actionable); the full
    // trail including EOD_ENTRY remains visible and filterable on the Audit Log screen.
    @EntityGraph(attributePaths = {"actor"})
    List<AuditLog> findTop5ByEntityTypeNotOrderByOccurredAtDesc(String entityType);

    @EntityGraph(attributePaths = {"actor"})
    List<AuditLog> findTop10ByEntityTypeNotOrderByOccurredAtDesc(String entityType);

    // Admin Dashboard's "Recent Activity" widget only — 20 rather than 10 so a busy day (the
    // "Audit Events (24h)" KPI routinely runs into the teens) isn't silently truncated below
    // what "View all N" advertises. ExecutiveDashboardService keeps the Top10 variant above;
    // its panel wasn't part of this fix.
    @EntityGraph(attributePaths = {"actor"})
    List<AuditLog> findTop20ByEntityTypeNotOrderByOccurredAtDesc(String entityType);

    long countByOccurredAtAfterAndEntityTypeNot(OffsetDateTime since, String entityType);
}
