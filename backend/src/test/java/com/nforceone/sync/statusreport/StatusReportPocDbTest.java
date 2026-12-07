package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.AllocationService;
import com.nforceone.sync.project.dto.UpdateAllocationRequest;
import com.nforceone.sync.project.PmScopeService;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.project.ProjectService;
import com.nforceone.sync.project.dto.CreateProjectRequest;
import com.nforceone.sync.project.dto.UpdateProjectRequest;
import com.nforceone.sync.org.ProjectTypeRepository;
import com.nforceone.sync.approval2.EodProjectApprovalRepository;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import com.nforceone.sync.statusreport.dto.MyPocProjectDto;
import com.nforceone.sync.statusreport.dto.PocCandidateDto;
import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.statusreport.dto.StatusReportPocDto;
import com.nforceone.sync.statusreport.dto.UpdateStatusReportPocRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Database-backed tests for the Status Report POC against a REAL PostgreSQL: the SQL the other tests only mock or parse.
 *
 * <p><b>Skipped unless you opt in.</b> In an ordinary {@code mvn test} (and in CI) the whole class is SKIPPED, visibly, because
 * {@code POC_IT_DB_URL} is not set. To run it, point it at a LOCAL throwaway database:
 * <pre>
 *   createdb nforce_poc_test                      (any name ending in _test, on localhost)
 *   set POC_IT_DB_URL=jdbc:postgresql://localhost:5432/nforce_poc_test
 *   set POC_IT_DB_USER=...   set POC_IT_DB_PASSWORD=...
 *   ./mvnw.cmd -o test -Dtest=StatusReportPocDbTest
 * </pre>
 * With the variables unset every test is SKIPPED (visibly, with the reason). With them set to anything but a localhost *_test
 * database the run is REFUSED. See {@link PocItDatabase} for the guard rails and the filtered migration chain it builds
 * (V92-V95 and V107 left out because they need pgvector; V119 comes from db/migration like the rest).
 *
 * <p>It builds its own minimal Spring context — datasource, JPA, transactions and the beans under test, not the whole
 * application — so nothing else (AI, scheduling, security) starts. Every test creates its own rows with unique codes and
 * e-mails, so tests do not depend on each other; the whole schema is dropped at the end.
 */
@EnabledIfEnvironmentVariable(named = PocItDatabase.ENV_URL, matches = ".+",
        disabledReason = "SKIPPED: POC_IT_DB_URL is not set. Create a LOCAL database whose name ends in _test and set POC_IT_DB_URL, POC_IT_DB_USER and POC_IT_DB_PASSWORD to run the database-backed Status Report POC tests.")
@SpringBootTest(classes = StatusReportPocDbTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StatusReportPocDbTest {

    static PocItDatabase db;
    static final AtomicInteger SEQ = new AtomicInteger(1000);

    @BeforeAll
    static void buildThrowawaySchema() {
        db = PocItDatabase.prepare(); // refuses a non-local / non-_test target (the class is already skipped when the URL is unset)
    }

    @AfterAll
    static void dropThrowawaySchema() {
        if (db != null) db.close();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> db.jdbcUrl());
        registry.add("spring.datasource.username", () -> db.user());
        registry.add("spring.datasource.password", () -> db.password());
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    @Configuration
    @AutoConfigurationPackage(basePackages = "com.nforceone.sync")
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, DataJpaRepositoriesAutoConfiguration.class, TransactionAutoConfiguration.class})
    static class Config {
        @Bean BusinessClock businessClock() {
            return new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.systemUTC());
        }

        @Bean ObjectMapper objectMapper() {
            return JsonMapper.builder().build();
        }

        @Bean @Primary
        PocWriter pocWriter(ProjectRepository p, AppUserRepository u, AuditLogRepository a, BusinessClock c, ObjectMapper m,
                            org.springframework.context.ApplicationEventPublisher events) {
            return new PocWriter(p, u, a, c, m, events);
        }

        /** A writer whose audit repository fails AFTER the update ran: to prove the update is rolled back with it. */
        @Bean("failingPocWriter")
        PocWriter failingPocWriter(ProjectRepository p, AppUserRepository u, BusinessClock c, ObjectMapper m,
                                 org.springframework.context.ApplicationEventPublisher events) {
            AuditLogRepository broken = Mockito.mock(AuditLogRepository.class);
            Mockito.when(broken.save(Mockito.any(com.nforceone.sync.auth.AuditLog.class))).thenThrow(new IllegalStateException("audit write failed"));
            return new PocWriter(p, u, broken, c, m, events);
        }

        @Bean NotificationService notificationService(NotificationRepository n, AppUserRepository u) {
            return new NotificationService(n, u);
        }

        /** The real notifier, listening AFTER_COMMIT, writing in its own transaction — exactly as in the application. */
        @Bean PocNotifier pocNotifier(NotificationService n, AppUserRepository u, PlatformTransactionManager tx) {
            return new PocNotifier(n, u, tx);
        }

        @Bean AllocationService allocationService(AllocationRepository a, ProjectRepository p, AppUserRepository u,
                                                  PmScopeService s, PocAutoClearer c) {
            return new AllocationService(a, p, u, s, c);
        }

        /** The daily re-check, built by hand: its startup trigger (PocValiditySweepStartup) is deliberately not in this context. */
        @Bean PocValiditySweep pocValiditySweep(ProjectRepository p, PocAutoClearer c, BusinessClock bc, PlatformTransactionManager tx) {
            return new PocValiditySweep(p, c, bc, tx);
        }

        @Bean StatusReportPocProperties statusReportPocProperties() {
            return new StatusReportPocProperties();          // enforcement off, as by default
        }

        @Bean PocCapabilityService pocCapabilityService(ProjectRepository p, PocValidity v, StatusReportPocProperties props) {
            return new PocCapabilityService(p, v, props);
        }

        @Bean PocEligibilityService pocEligibilityService(ProjectRepository p, AppUserRepository u, PocValidity v, StatusReportPocProperties props) {
            return new PocEligibilityService(p, u, v, props);
        }

        @Bean StatusReportPocAdminService statusReportPocAdminService(ProjectRepository p, AppUserRepository u, PocValidity v) {
            return new StatusReportPocAdminService(p, u, v);
        }

        @Bean StatusReportPocNudgeService statusReportPocNudgeService(StatusReportPocAdminService a, JdbcTemplate j,
                                                                     NotificationService n, AppUserRepository u) {
            return new StatusReportPocNudgeService(a, j, n, u);
        }

        @Bean PocValidity pocValidity(AllocationRepository a, BusinessClock c) {
            return new PocValidity(a, c);
        }

        /** The Story 3 hooks' entry point, joining the caller's transaction exactly as in the application. */
        @Bean PocAutoClearer pocAutoClearer(ProjectRepository p, AppUserRepository u, PocWriter w, PocValidity v) {
            return new PocAutoClearer(p, u, w, v);
        }

        @Bean StatusReportPocPolicy statusReportPocPolicy(AppUserRepository u, ProjectRepository p, AllocationRepository a, BusinessClock c) {
            return new StatusReportPocPolicy(u, p, a, c);
        }

        @Bean StatusReportPocService statusReportPocService(StatusReportPocPolicy policy, PocWriter w, AllocationRepository a,
                                                            ProjectRepository p, AppUserRepository u, BusinessClock c) {
            return new StatusReportPocService(policy, w, a, p, u, c);
        }

        @Bean PmScopeService pmScopeService(ProjectRepository p, AllocationRepository a) {
            return new PmScopeService(p, a);
        }

        @Bean ProjectService projectService(ProjectRepository p, AllocationRepository a, AppUserRepository u,
                                            ProjectTypeRepository t, EodProjectApprovalRepository e, PmScopeService s,
                                            PocAutoClearer clearer, org.springframework.context.ApplicationEventPublisher events) {
            return new ProjectService(p, a, u, t, e, s, clearer, events);
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txManager;
    @Autowired BusinessClock clock;
    @Autowired ObjectMapper mapper;
    @Autowired ProjectRepository projects;
    @Autowired AppUserRepository users;
    @Autowired AllocationRepository allocations;
    @Autowired PocWriter writer;
    @Autowired @Qualifier("failingPocWriter") PocWriter failingWriter;
    @Autowired ProjectService projectService;
    @Autowired StatusReportPocService service;
    @Autowired AllocationService allocationService;
    @Autowired PocAutoClearer clearer;
    @Autowired PocValiditySweep sweep;
    @Autowired PocCapabilityService capabilities;
    @Autowired PocEligibilityService eligibility;
    @Autowired StatusReportPocAdminService adminList;
    @Autowired StatusReportPocNudgeService nudge;

    // ------------------------------------------------------------------------------------------------ fixtures

    long user(String name, String role, String status, boolean deleted) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject(
                "INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at, deleted_at) "
                        + "VALUES (?, ?, 'x', ?, ?, ?, NOW(), CASE WHEN ? THEN NOW() ELSE NULL END) RETURNING id",
                Long.class, name, "it" + n + "@example.test", role, status, String.format("NF-%08d", 90000000 + n), deleted);
    }

    long employee(String name) {
        return user(name, "EMPLOYEE", "ACTIVE", false);
    }

    long pm() {
        return user("IT PM " + SEQ.incrementAndGet(), "PM", "ACTIVE", false);
    }

    long internalProjectType() {
        return jdbc.queryForObject("SELECT id FROM project_type WHERE requires_client = FALSE ORDER BY id LIMIT 1", Long.class);
    }

    long project(long pmId, String status) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject(
                "INSERT INTO project (code, name, project_type_id, status, pm_id, start_date, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, CURRENT_DATE - 90, NOW()) RETURNING id",
                Long.class, "IT-" + n, "IT project " + n, internalProjectType(), status, pmId);
    }

    void allocate(long projectId, long userId, LocalDate from, LocalDate to) {
        jdbc.update("INSERT INTO allocation (employee_id, project_id, allocation_pct, effective_from, effective_to, created_at) "
                + "VALUES (?, ?, 50, ?, ?, NOW())", userId, projectId, from, to);
    }

    LocalDate today() {
        return clock.today();
    }

    int version(long projectId) {
        return jdbc.queryForObject("SELECT status_report_poc_version FROM project WHERE id = ?", Integer.class, projectId);
    }

    Long poc(long projectId) {
        return jdbc.queryForObject("SELECT status_report_poc_id FROM project WHERE id = ?", Long.class, projectId);
    }

    int auditRows(long projectId) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_type = 'PROJECT' AND entity_id = ? "
                + "AND action = 'STATUS_REPORT_POC_CHANGED'", Integer.class, projectId);
    }

    AppUser load(long userId) {
        return users.findById(userId).orElseThrow();
    }

    List<String> candidateNames(long projectId, String q) {
        return allocations.findPocCandidates(projectId, today(), StatusReportPocService.likePattern(q), PageRequest.of(0, 20))
                .stream().map(PocCandidateDto::fullName).toList();
    }

    // ======================================================================== V119 and the entity mapping

    @Test
    void v119AppliedCleanlyOnAFreshSchemaWithTheExpectedShape() {
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version = '119' AND success", Integer.class));

        List<Map<String, Object>> cols = jdbc.queryForList(
                "SELECT column_name, data_type, is_nullable, column_default FROM information_schema.columns "
                        + "WHERE table_schema = ? AND table_name = 'project' AND column_name LIKE 'status_report_poc_%' ORDER BY column_name",
                db.schema());
        assertEquals(2, cols.size());
        assertEquals("status_report_poc_id", cols.get(0).get("column_name"));
        assertEquals("bigint", cols.get(0).get("data_type"));
        assertEquals("YES", cols.get(0).get("is_nullable"));
        assertEquals("status_report_poc_version", cols.get(1).get("column_name"));
        assertEquals("integer", cols.get(1).get("data_type"));
        assertEquals("NO", cols.get(1).get("is_nullable"));
        assertEquals("0", String.valueOf(cols.get(1).get("column_default")));

        assertEquals("SET NULL", jdbc.queryForObject(
                "SELECT rc.delete_rule FROM information_schema.referential_constraints rc "
                        + "JOIN information_schema.key_column_usage k ON k.constraint_name = rc.constraint_name AND k.constraint_schema = rc.constraint_schema "
                        + "WHERE k.table_schema = ? AND k.table_name = 'project' AND k.column_name = 'status_report_poc_id'",
                String.class, db.schema()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname = ? AND indexname = 'idx_project_status_report_poc'",
                Integer.class, db.schema()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid JOIN pg_namespace n ON n.oid = t.relnamespace "
                        + "WHERE n.nspname = ? AND c.conname = 'project_status_report_poc_version_nonneg'", Integer.class, db.schema()));
    }

    @Test
    void theVersionColumnRejectsANegativeNumber() {
        long p = project(pm(), "ACTIVE");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE project SET status_report_poc_version = -1 WHERE id = ?", p));
    }

    @Test
    void aProjectLoadsThroughTheRealEntityMappingWithDefaultPocColumns() {
        long p = project(pm(), "ACTIVE");
        Project loaded = projects.findById(p).orElseThrow();
        assertNull(loaded.getStatusReportPocId());
        assertEquals(0, loaded.getStatusReportPocVersion());
    }

    @Test
    void deletingThePocsUserRowSetsThePocToNullAndLeavesTheVersionAlone() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Soon Gone");
        // Set the POC with a direct UPDATE, not the writer: the writer's AFTER_COMMIT notifier would create a notification row
        // for e (notification.user_id has no ON DELETE rule), and this test is about the project FK only. e is a fresh user
        // with no allocations, notifications or audit rows, so nothing else references it.
        jdbc.update("UPDATE project SET status_report_poc_id = ?, status_report_poc_version = 1 WHERE id = ?", e, p);
        assertEquals(e, poc(p));
        jdbc.update("DELETE FROM app_user WHERE id = ?", e);   // users are never hard-deleted by the app; this is only the FK safety net
        assertNull(poc(p));
        assertEquals(1, version(p));
    }

    @Test
    void editingOtherProjectFieldsThroughProjectServiceLeavesThePocUntouched() {
        long pmId = pm();
        long leadId = employee("IT Lead");
        long p = project(pmId, "ACTIVE");
        long e = employee("IT POC");
        writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);          // POC = e, version = 1

        projectService.update(p, new UpdateProjectRequest("IT-RENAMED-" + p, "Renamed project", null, internalProjectType(),
                "ACTIVE", today().minusDays(80), null, leadId, pmId));

        assertEquals("Renamed project", jdbc.queryForObject("SELECT name FROM project WHERE id = ?", String.class, p));
        assertEquals(e, poc(p));
        assertEquals(1, version(p));
    }

    @Test
    void creatingAProjectThroughProjectServiceLeavesThePocColumnsAtTheirDefaults() {
        long pmId = pm();
        long leadId = employee("IT Lead");
        var created = projectService.create(new CreateProjectRequest("IT-NEW-" + SEQ.incrementAndGet(), "Brand new", null,
                internalProjectType(), today().minusDays(5), null, leadId, pmId));
        assertNull(poc(created.id()));
        assertEquals(0, version(created.id()));
    }

    // ======================================================================== ALLOCATED_ON / isAllocatedOn

    private boolean allocatedToday(long projectId, long userId) {
        return allocations.isAllocatedOn(projectId, userId, today());
    }

    @Test
    void allocatedOnIsInclusiveAtBothEndsAndTreatsNullAsOpenEnded() {
        long p = project(pm(), "ACTIVE");
        long endsToday = employee("Ends Today");
        long endedYesterday = employee("Ended Yesterday");
        long startsTomorrow = employee("Starts Tomorrow");
        long startsToday = employee("Starts Today");
        long openEnded = employee("Open Ended");
        allocate(p, endsToday, today().minusDays(10), today());
        allocate(p, endedYesterday, today().minusDays(10), today().minusDays(1));
        allocate(p, startsTomorrow, today().plusDays(1), null);
        allocate(p, startsToday, today(), today().plusDays(5));
        allocate(p, openEnded, today().minusDays(10), null);

        assertTrue(allocatedToday(p, endsToday));
        assertFalse(allocatedToday(p, endedYesterday));
        assertFalse(allocatedToday(p, startsTomorrow));
        assertTrue(allocatedToday(p, startsToday));
        assertTrue(allocatedToday(p, openEnded));
    }

    @Test
    void allocatedOnLooksAtEveryRowNotJustTheFirst() {
        long p = project(pm(), "ACTIVE");
        long endedThenCurrent = employee("Ended Then Current");
        long endedThenFuture = employee("Ended Then Future");
        allocate(p, endedThenCurrent, today().minusDays(60), today().minusDays(31));
        allocate(p, endedThenCurrent, today().minusDays(30), null);          // leaving and rejoining: two rows
        allocate(p, endedThenFuture, today().minusDays(60), today().minusDays(31));
        allocate(p, endedThenFuture, today().plusDays(10), null);

        assertTrue(allocatedToday(p, endedThenCurrent));
        assertFalse(allocatedToday(p, endedThenFuture));
    }

    @Test
    void allocatedOnIsPerProject() {
        long a = project(pm(), "ACTIVE");
        long b = project(pm(), "ACTIVE");
        long onlyB = employee("Only B");
        long both = employee("Both");
        allocate(b, onlyB, today().minusDays(5), null);
        allocate(a, both, today().minusDays(5), null);
        allocate(b, both, today().minusDays(5), null);

        assertFalse(allocatedToday(a, onlyB));
        assertTrue(allocatedToday(b, onlyB));
        assertTrue(allocatedToday(a, both));
        assertTrue(allocatedToday(b, both));
    }

    @Test
    void v54RefusesAnOverlapAndAllowsRowsThatOnlyTouchWithoutSharingADay() {
        long p = project(pm(), "ACTIVE");
        long e = employee("Touching Rows");
        allocate(p, e, today().minusDays(40), today().minusDays(21));
        // ends on day D, next starts on D+1: legal (leaving and rejoining)
        allocate(p, e, today().minusDays(20), today().minusDays(11));
        // ends on day D, next starts on D itself: overlaps, refused by the exclusion constraint
        assertThrows(DataIntegrityViolationException.class, () -> allocate(p, e, today().minusDays(11), today().minusDays(5)));
    }

    // ======================================================================== the candidate search

    @Test
    void candidatesAreActiveNonDeletedAndAllocatedTodayOnThisProjectOnly() {
        long p = project(pm(), "ACTIVE");
        long other = project(pm(), "ACTIVE");
        long active = employee("Cand Active");
        long inactive = user("Cand Inactive", "EMPLOYEE", "INACTIVE", false);
        long deleted = user("Cand Deleted", "EMPLOYEE", "ACTIVE", true);
        long endedYesterday = employee("Cand Ended");
        long elsewhere = employee("Cand Elsewhere");
        for (long u : new long[]{active, inactive, deleted}) allocate(p, u, today().minusDays(5), null);
        allocate(p, endedYesterday, today().minusDays(9), today().minusDays(1));
        allocate(other, elsewhere, today().minusDays(5), null);

        assertEquals(List.of("Cand Active"), candidateNames(p, ""));
    }

    @Test
    void percentUnderscoreAndTheEscapeCharacterMatchLiterally() {
        long p = project(pm(), "ACTIVE");
        for (String name : new String[]{"50% Done", "50X Done", "a_b", "axb", "Hey!", "Hey"}) {
            allocate(p, employee(name), today().minusDays(5), null);
        }
        assertEquals(List.of("50% Done"), candidateNames(p, "%"));
        assertEquals(List.of("a_b"), candidateNames(p, "_"));
        assertEquals(List.of("Hey!"), candidateNames(p, "!"));
        assertEquals(List.of("50% Done"), candidateNames(p, "50%"));
        assertEquals(List.of("a_b"), candidateNames(p, "a_b"));
        assertEquals(List.of("Hey", "Hey!"), candidateNames(p, "hey"));
    }

    @Test
    void theSearchIsCaseInsensitiveAndMatchesAnywhereInTheName() {
        long p = project(pm(), "ACTIVE");
        allocate(p, employee("Annabel Reed"), today().minusDays(5), null);
        allocate(p, employee("Brian Bell"), today().minusDays(5), null);
        assertEquals(List.of("Annabel Reed"), candidateNames(p, "ANNA"));
        assertEquals(List.of("Annabel Reed"), candidateNames(p, "reed"));
        assertEquals(List.of("Annabel Reed", "Brian Bell"), candidateNames(p, "  e  "));   // trimmed; both contain an e
    }

    @Test
    void candidatesComeBackByNameThenId() {
        long p = project(pm(), "ACTIVE");
        // same-case ASCII names so the order does not depend on the database's collation
        long cara = employee("Cara");
        long bea1 = employee("Bea");
        long anna = employee("Anna");
        long bea2 = employee("Bea");
        for (long u : new long[]{cara, bea1, anna, bea2}) allocate(p, u, today().minusDays(5), null);
        List<PocCandidateDto> got = allocations.findPocCandidates(p, today(), "%%", PageRequest.of(0, 20));
        assertEquals(List.of(anna, bea1, bea2, cara), got.stream().map(PocCandidateDto::id).toList());
    }

    @Test
    void aPersonWithSeveralCoveringRowsIsListedOnce() {
        long p = project(pm(), "ACTIVE");
        long e = employee("Listed Once");
        jdbc.execute("ALTER TABLE allocation DROP CONSTRAINT allocation_no_overlap");
        try {
            allocate(p, e, today().minusDays(20), null);
            allocate(p, e, today().minusDays(10), today().plusDays(10));   // overlapping, only possible with V54 out of the way
            assertEquals(List.of("Listed Once"), candidateNames(p, ""));
            jdbc.update("DELETE FROM allocation WHERE employee_id = ? AND project_id = ? AND effective_to IS NOT NULL", e, p);
        } finally {
            jdbc.execute("ALTER TABLE allocation ADD CONSTRAINT allocation_no_overlap EXCLUDE USING gist ("
                    + "employee_id WITH =, project_id WITH =, daterange(effective_from, effective_to, '[]') WITH &&)");
        }
    }

    @Test
    void atMostTwentyCandidatesAreReturned() {
        long p = project(pm(), "ACTIVE");
        for (int i = 1; i <= 25; i++) {
            allocate(p, employee(String.format("Lim-%02d", i)), today().minusDays(5), null);
        }
        List<String> names = candidateNames(p, "lim-");
        assertEquals(20, names.size());
        assertEquals("Lim-01", names.get(0));
        assertEquals("Lim-20", names.get(19));
    }

    // ======================================================================== PocWriter

    private JsonNode json(String text) {
        return mapper.readTree(text);
    }

    @Test
    void aMatchedUpdateSetsThePocBumpsTheVersionAndWritesOneAuditRow() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Ravi Kumar");

        StatusReportPocDto result = writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);

        assertEquals(e, result.pocUserId());
        assertEquals(1, result.version());
        assertEquals(e, poc(p));
        assertEquals(1, version(p));
        assertEquals(1, auditRows(p));
        Map<String, Object> row = jdbc.queryForMap("SELECT actor_id, before_value::text AS b, after_value::text AS a, occurred_at FROM audit_log "
                + "WHERE entity_type = 'PROJECT' AND entity_id = ?", p);
        assertEquals(pmId, ((Number) row.get("actor_id")).longValue());
        assertNotNull(row.get("occurred_at"));
        assertTrue(json((String) row.get("b")).get("statusReportPocId").isNull());
        assertEquals(0, json((String) row.get("b")).get("version").asInt());
        JsonNode after = json((String) row.get("a"));
        assertEquals(e, after.get("statusReportPocId").asLong());
        assertEquals("Ravi Kumar", after.get("statusReportPocName").asText());
        assertEquals(1, after.get("version").asInt());
        assertEquals("MANUAL", after.get("reason").asText());
    }

    @Test
    void aStaleVersionUpdatesNoRowWritesNoAuditRowAndReportsTheCurrentState() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long first = employee("First");
        long second = employee("Second");
        writer.change(p, 0, first, load(pmId), PocChangeReason.MANUAL);   // version is now 1

        PocRejection rejection = assertThrows(PocRejection.class, () -> writer.change(p, 0, second, load(pmId), PocChangeReason.MANUAL));

        assertEquals(409, rejection.getStatusCode().value());
        assertEquals(first, rejection.getCurrent().pocUserId());
        assertEquals(1, rejection.getCurrent().version());
        assertEquals(first, poc(p));
        assertEquals(1, version(p));
        assertEquals(1, auditRows(p));          // only the first change
    }

    @Test
    void reSavingTheSamePocIsANoOp() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Same");
        writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);
        writer.change(p, 99, e, load(pmId), PocChangeReason.MANUAL);      // even with a nonsense version
        assertEquals(1, version(p));
        assertEquals(1, auditRows(p));
    }

    @Test
    void clearingSetsNullBumpsTheVersionAndAuditsTheSystemAsActor() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("To Be Cleared");
        writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);

        StatusReportPocDto result = writer.change(p, 1, null, null, PocChangeReason.USER_DEACTIVATED);

        assertNull(result.pocUserId());
        assertEquals(2, result.version());
        assertNull(poc(p));
        assertEquals(2, version(p));
        Map<String, Object> row = jdbc.queryForMap("SELECT actor_id, after_value::text AS a FROM audit_log "
                + "WHERE entity_type = 'PROJECT' AND entity_id = ? ORDER BY id DESC LIMIT 1", p);
        assertNull(row.get("actor_id"));
        JsonNode after = json((String) row.get("a"));
        assertTrue(after.get("statusReportPocId").isNull());
        assertEquals("USER_DEACTIVATED", after.get("reason").asText());
    }

    @Test
    void anAuditFailureRollsThePocAndTheVersionBack() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Never Committed");
        AppUser actor = load(pmId);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> failingWriter.change(p, 0, e, actor, PocChangeReason.MANUAL));
        assertEquals("audit write failed", failure.getMessage());

        assertNull(poc(p));
        assertEquals(0, version(p));
        assertEquals(0, auditRows(p));
    }

    // ---- two saves at once, same version: exactly one winner (deterministic, via the row lock)

    private boolean pollUntil(long timeoutMillis, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS)
    void twoConcurrentSavesWithTheSameVersionHaveExactlyOneWinner() throws Exception {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long u1 = employee("Winner Candidate");
        long u2 = employee("Loser Candidate");
        AppUser actor = load(pmId);

        CountDownLatch t1HoldsTheRowLock = new CountDownLatch(1);
        CountDownLatch letT1Commit = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // T1 updates, then WAITS just before it commits, holding the row lock
            Future<StatusReportPocDto> t1 = pool.submit((Callable<StatusReportPocDto>) () ->
                    new TransactionTemplate(txManager).execute(status -> {
                        StatusReportPocDto r = writer.change(p, 0, u1, actor, PocChangeReason.MANUAL);
                        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                            @Override public void beforeCommit(boolean readOnly) {
                                t1HoldsTheRowLock.countDown();
                                try {
                                    if (!letT1Commit.await(40, TimeUnit.SECONDS)) throw new IllegalStateException("T1 was never released");
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        });
                        return r;
                    }));
            assertTrue(t1HoldsTheRowLock.await(30, TimeUnit.SECONDS), "T1 never reached its commit point");

            // T2 read version 0 too; its UPDATE must now BLOCK on T1's row lock
            Future<Object> t2 = pool.submit((Callable<Object>) () -> {
                try {
                    return new TransactionTemplate(txManager).execute(status -> writer.change(p, 0, u2, actor, PocChangeReason.MANUAL));
                } catch (PocRejection rejection) {
                    return rejection;
                }
            });
            boolean t2Blocked = pollUntil(20_000, () -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock' "
                            + "AND query LIKE 'UPDATE project SET status_report_poc_id%'", Integer.class) >= 1);
            letT1Commit.countDown();            // release T1 even if the check failed, so nothing is left hanging
            assertTrue(t2Blocked, "T2 never blocked on the row lock; the test did not exercise the race");

            StatusReportPocDto winner = t1.get(30, TimeUnit.SECONDS);
            Object loser = t2.get(30, TimeUnit.SECONDS);

            assertEquals(u1, winner.pocUserId());
            PocRejection rejection = assertInstanceOf(PocRejection.class, loser);
            assertEquals(409, rejection.getStatusCode().value());
            assertEquals(u1, rejection.getCurrent().pocUserId());
            assertEquals(1, rejection.getCurrent().version());
        } finally {
            letT1Commit.countDown();
            pool.shutdownNow();
        }

        assertEquals(u1, poc(p));
        assertEquals(1, version(p));
        assertEquals(1, auditRows(p));
    }

    // ============================================================ Story 2: clear, and the after-commit notifications

    int notices(long userId, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM notification WHERE user_id = ? AND type = ?", Integer.class, userId, type);
    }

    int noticesAnyType(long userId) {
        return jdbc.queryForObject("SELECT count(*) FROM notification WHERE user_id = ? AND type LIKE 'STATUS_REPORT_POC_%'",
                Integer.class, userId);
    }

    Map<String, Object> onlyNotice(long userId, String type) {
        return jdbc.queryForMap("SELECT title, message, link, is_read FROM notification WHERE user_id = ? AND type = ?", userId, type);
    }

    String where(long projectId) {
        Map<String, Object> p = jdbc.queryForMap("SELECT code, name FROM project WHERE id = ?", projectId);
        return p.get("code") + " – " + p.get("name");
    }

    String nameOf(long userId) {
        return jdbc.queryForObject("SELECT full_name FROM app_user WHERE id = ?", String.class, userId);
    }

    @Test
    void clearingThroughTheServiceWritesARealNullBumpsTheVersionAndAuditsManualWithAfterNull() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Ravi");
        writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);                    // version 1

        StatusReportPocDto result = service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(null, 1));

        assertNull(result.pocUserId());
        assertEquals(2, result.version());
        assertNull(poc(p));                                                              // SQL NULL, read back from the table
        assertEquals(2, version(p));
        assertEquals(2, auditRows(p));
        Map<String, Object> row = jdbc.queryForMap("SELECT actor_id, before_value::text AS b, after_value::text AS a FROM audit_log "
                + "WHERE entity_type = 'PROJECT' AND entity_id = ? ORDER BY id DESC LIMIT 1", p);
        assertEquals(pmId, ((Number) row.get("actor_id")).longValue());
        assertEquals(e, json((String) row.get("b")).get("statusReportPocId").asLong());
        JsonNode after = json((String) row.get("a"));
        assertTrue(after.get("statusReportPocId").isNull());
        assertTrue(after.get("statusReportPocName").isNull());
        assertEquals(2, after.get("version").asInt());
        assertEquals("MANUAL", after.get("reason").asText());
    }

    @Test
    void aStaleClearIs409WithTheCurrentPocAndChangesNothing() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long first = employee("First");
        long second = employee("Second");
        writer.change(p, 0, first, load(pmId), PocChangeReason.MANUAL);                 // version 1
        writer.change(p, 1, second, load(pmId), PocChangeReason.MANUAL);                // version 2: the PM's page still says 1

        int firstBefore = noticesAnyType(first);
        int secondBefore = noticesAnyType(second);

        PocRejection rejection = assertThrows(PocRejection.class,
                () -> service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(null, 1)));

        assertEquals(409, rejection.getStatusCode().value());
        assertEquals(second, rejection.getCurrent().pocUserId());
        assertEquals(second, poc(p));
        assertEquals(2, version(p));
        assertEquals(2, auditRows(p));
        assertEquals(firstBefore, noticesAnyType(first), "a 409 notifies nobody");
        assertEquals(secondBefore, noticesAnyType(second), "a 409 notifies nobody");
    }

    @Test
    void clearingAnAlreadyEmptyProjectIsANoOpNoAuditNoVersionBumpNoNotification() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");

        StatusReportPocDto result = service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(null, 0));
        service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(null, 55));   // stale too: still a no-op

        assertNull(result.pocUserId());
        assertEquals(0, version(p));
        assertEquals(0, auditRows(p));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM notification WHERE type LIKE 'STATUS_REPORT_POC_%' AND message LIKE ?",
                Integer.class, "%" + where(p) + "%"));
    }

    @Test
    void clearingAClosedProjectIs422AndWritesNothing() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Stays");
        writer.change(p, 0, e, load(pmId), PocChangeReason.MANUAL);
        jdbc.update("UPDATE project SET status = 'COMPLETED' WHERE id = ?", p);

        PocRejection rejection = assertThrows(PocRejection.class,
                () -> service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(null, 1)));

        assertEquals(422, rejection.getStatusCode().value());
        assertEquals(PocRejection.PROJECT_CLOSED, rejection.getCode());
        assertEquals(e, poc(p));
        assertEquals(1, version(p));
    }

    @Test
    void afterTheCommitAssignReplaceAndClearEachNoticeExactlyTheRightPeopleWithTheExactWording() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long a = employee("Asha");
        long b = employee("Bala");
        AppUser pmUser = load(pmId);
        String pmName = nameOf(pmId);
        String where = where(p);

        writer.change(p, 0, a, pmUser, PocChangeReason.MANUAL);                          // assign: A
        assertEquals(1, notices(a, "STATUS_REPORT_POC_ASSIGNED"));
        Map<String, Object> assigned = onlyNotice(a, "STATUS_REPORT_POC_ASSIGNED");
        assertEquals("You are now the Status Report POC", assigned.get("title"));
        assertEquals(pmName + " assigned you as the Status Report POC for " + where + ".", assigned.get("message"));
        assertNull(assigned.get("link"));
        assertEquals(0, noticesAnyType(b));

        writer.change(p, 1, b, pmUser, PocChangeReason.MANUAL);                          // replace A with B
        assertEquals(1, notices(b, "STATUS_REPORT_POC_ASSIGNED"));
        Map<String, Object> removed = onlyNotice(a, "STATUS_REPORT_POC_REMOVED");
        assertEquals("You are no longer the Status Report POC", removed.get("title"));
        assertEquals(pmName + " replaced you as the Status Report POC for " + where + ".", removed.get("message"));
        assertNull(removed.get("link"));

        writer.change(p, 2, null, pmUser, PocChangeReason.MANUAL);                       // clear B
        Map<String, Object> cleared = onlyNotice(b, "STATUS_REPORT_POC_REMOVED");
        assertEquals("You are no longer the Status Report POC", cleared.get("title"));
        assertEquals(pmName + " removed you as the Status Report POC for " + where + ".", cleared.get("message"));
        assertEquals(1, notices(a, "STATUS_REPORT_POC_REMOVED"));                        // A got nothing new from the clear

        assertEquals(0, noticesAnyType(pmId), "the Project Manager is never notified in Story 2");
    }

    @Test
    void theActorIsNeverNoticedEvenWhenTheyAreTheOldOrTheNewPoc() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long other = employee("Other");
        AppUser pmUser = load(pmId);

        writer.change(p, 0, pmId, pmUser, PocChangeReason.MANUAL);                       // PM makes themself POC
        writer.change(p, 1, other, pmUser, PocChangeReason.MANUAL);                      // PM hands it to Other
        writer.change(p, 2, pmId, pmUser, PocChangeReason.MANUAL);                       // and takes it back, replacing Other
        writer.change(p, 3, null, pmUser, PocChangeReason.MANUAL);                       // and clears themself

        assertEquals(0, noticesAnyType(pmId));
        assertEquals(1, notices(other, "STATUS_REPORT_POC_ASSIGNED"));
        assertEquals(1, notices(other, "STATUS_REPORT_POC_REMOVED"));
    }

    @Test
    void theNoticeIsNotVisibleFromAnotherConnectionBeforeTheCommitAndIsVisibleAfterIt() throws Exception {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Visible After Commit");
        AppUser pmUser = load(pmId);
        ExecutorService otherConnection = Executors.newSingleThreadExecutor();
        try {
            int[] seenBeforeCommit = {-1};
            new TransactionTemplate(txManager).executeWithoutResult(status -> {
                writer.change(p, 0, e, pmUser, PocChangeReason.MANUAL);                  // joins this transaction; nothing committed yet
                try {
                    seenBeforeCommit[0] = otherConnection.submit(() -> noticesAnyType(e)).get(30, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });
            assertEquals(0, seenBeforeCommit[0], "no notice may exist before the change commits");
            assertEquals(1, otherConnection.submit(() -> noticesAnyType(e)).get(30, TimeUnit.SECONDS), "visible once committed");
        } finally {
            otherConnection.shutdownNow();
        }
    }

    @Test
    void aRolledBackChangeSendsNothingAndLeavesNothing() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Rolled Back");
        AppUser pmUser = load(pmId);

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            writer.change(p, 0, e, pmUser, PocChangeReason.MANUAL);
            status.setRollbackOnly();
        });

        assertNull(poc(p));
        assertEquals(0, version(p));
        assertEquals(0, auditRows(p));
        assertEquals(0, noticesAnyType(e));
    }

    @Test
    void aFailedAuditWriteSendsNothingEither() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long e = employee("Audit Fails");
        AppUser pmUser = load(pmId);

        assertThrows(IllegalStateException.class, () -> failingWriter.change(p, 0, e, pmUser, PocChangeReason.MANUAL));

        assertNull(poc(p));
        assertEquals(0, noticesAnyType(e));
    }

    @Test
    void aSoftDeletedRecipientGetsNoRowButTheChangeStaysCommitted() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        long leaver = employee("Leaver");
        long successor = employee("Successor");
        AppUser pmUser = load(pmId);
        writer.change(p, 0, leaver, pmUser, PocChangeReason.MANUAL);
        jdbc.update("UPDATE app_user SET deleted_at = NOW() WHERE id = ?", leaver);

        writer.change(p, 1, successor, pmUser, PocChangeReason.MANUAL);                  // replaces the (now soft-deleted) POC

        assertEquals(successor, poc(p));                                                  // committed
        assertEquals(2, version(p));
        assertEquals(2, auditRows(p));
        assertEquals(1, notices(successor, "STATUS_REPORT_POC_ASSIGNED"));               // the live recipient is still told
        assertEquals(0, notices(leaver, "STATUS_REPORT_POC_REMOVED"));                   // the soft-deleted one gets no row
    }

    // ============================================================ Story 3: the Status Report POC clears itself

    long allocateRow(long projectId, long userId, LocalDate from, LocalDate to) {
        return jdbc.queryForObject("INSERT INTO allocation (employee_id, project_id, allocation_pct, effective_from, effective_to, "
                + "created_at) VALUES (?, ?, 50, ?, ?, NOW()) RETURNING id", Long.class, userId, projectId, from, to);
    }

    long admin() {
        return user("IT Admin " + SEQ.incrementAndGet(), "ADMIN", "ACTIVE", false);
    }

    /** The reason written into the newest POC audit row of the project. */
    String lastReason(long projectId) {
        return jdbc.queryForObject("SELECT (after_value::jsonb) ->> 'reason' FROM audit_log WHERE entity_type = 'PROJECT' "
                + "AND entity_id = ? AND action = 'STATUS_REPORT_POC_CHANGED' ORDER BY id DESC LIMIT 1", String.class, projectId);
    }

    /** The actor of the newest POC audit row of the project (null = the system). */
    Long lastActor(long projectId) {
        return jdbc.queryForObject("SELECT actor_id FROM audit_log WHERE entity_type = 'PROJECT' AND entity_id = ? "
                + "AND action = 'STATUS_REPORT_POC_CHANGED' ORDER BY id DESC LIMIT 1", Long.class, projectId);
    }

    /** A new ACTIVE project of {@code pmId} whose POC is {@code poc} (assigned by the PM, so the version is 1). */
    long projectWithPoc(long pmId, long poc) {
        long p = project(pmId, "ACTIVE");
        writer.change(p, 0, poc, load(pmId), PocChangeReason.MANUAL);
        return p;
    }

    // ---- the boundaries of "allocated today" (through the real query), judged by the full re-check

    @Test
    void endedYesterdayAndTheNextRowStartsTomorrow_isCleared_asAllocationEnded() {
        long pmId = pm();
        long e = employee("Gap");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), today().minusDays(1));
        allocateRow(p, e, today().plusDays(1), null);

        assertTrue(clearer.revalidate(p, today()));

        assertNull(poc(p));
        assertEquals(2, version(p));
        assertEquals("ALLOCATION_ENDED", lastReason(p));
        assertNull(lastActor(p), "the daily re-check's actor is the system");
    }

    @Test
    void endingToday_staysPoc() {
        long pmId = pm();
        long e = employee("Last Day");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), today());

        assertFalse(clearer.revalidate(p, today()));

        assertEquals(e, poc(p));
        assertEquals(1, version(p));
    }

    @Test
    void endedYesterdayAndANewRowStartsToday_staysPoc() {
        long pmId = pm();
        long e = employee("Rejoined");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), today().minusDays(1));
        allocateRow(p, e, today(), null);

        assertFalse(clearer.revalidate(p, today()));
        assertEquals(e, poc(p));
    }

    @Test
    void sequentialTouchingRowsKeepThePocAcrossTheJoin() {
        long pmId = pm();
        long e = employee("Sequential");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(10), today().minusDays(1));      // ends D-1
        allocateRow(p, e, today(), today().plusDays(5));                      // starts D: touching, no gap

        assertFalse(clearer.revalidate(p, today()));
        assertEquals(e, poc(p));
        assertEquals(1, version(p));
    }

    @Test
    void aPersonAllocatedOnlyToAnotherProjectDoesNotKeepThePoc_asNotAllocated() {
        long pmId = pm();
        long e = employee("Elsewhere");
        long p = projectWithPoc(pmId, e);
        long other = project(pmId, "ACTIVE");
        allocateRow(other, e, today().minusDays(30), null);                   // allocated today — to the OTHER project

        assertTrue(clearer.revalidate(p, today()));

        assertNull(poc(p));
        assertEquals("NOT_ALLOCATED", lastReason(p));                         // no row on this project ever ended: the catch-all
    }

    @Test
    void theFullRuleIsAppliedByTheReCheck_deletedInactiveClosedAndOnHold() {
        long pmId = pm();
        long deleted = user("Deleted POC", "EMPLOYEE", "INACTIVE", true);
        long inactive = user("Inactive POC", "EMPLOYEE", "INACTIVE", false);
        long fine = employee("Fine POC");

        long pDeleted = projectWithPoc(pmId, deleted);
        long pInactive = projectWithPoc(pmId, inactive);
        long pClosed = projectWithPoc(pmId, fine);
        long pHold = projectWithPoc(pmId, fine);
        allocateRow(pDeleted, deleted, today().minusDays(30), null);
        allocateRow(pInactive, inactive, today().minusDays(30), null);
        allocateRow(pClosed, fine, today().minusDays(30), null);
        allocateRow(pHold, fine, today().minusDays(30), null);
        jdbc.update("UPDATE project SET status = 'COMPLETED' WHERE id = ?", pClosed);
        jdbc.update("UPDATE project SET status = 'ON_HOLD' WHERE id = ?", pHold);

        assertTrue(clearer.revalidate(pDeleted, today()));
        assertTrue(clearer.revalidate(pInactive, today()));
        assertTrue(clearer.revalidate(pClosed, today()));
        assertFalse(clearer.revalidate(pHold, today()), "an On Hold project keeps a valid POC");

        assertEquals("USER_DELETED", lastReason(pDeleted));
        assertEquals("USER_DEACTIVATED", lastReason(pInactive));
        assertEquals("PROJECT_CLOSED", lastReason(pClosed));
        assertEquals(fine, poc(pHold));
    }

    @Test
    void theDailySweepWorksThroughTheWholeTable() {
        long pmId = pm();
        long e = employee("Swept");
        long p = projectWithPoc(pmId, e);                                      // never allocated: invalid

        sweep.sweep(today());

        assertNull(poc(p));
        assertEquals("NOT_ALLOCATED", lastReason(p));
    }

    @Test
    void twoSweepsRacingProduceExactlyOneClearOneAuditRowAndOneNoticePerRecipient() throws Exception {
        long pmId = pm();
        long e = employee("Raced");
        long p = projectWithPoc(pmId, e);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Boolean>> both = List.of(
                    pool.submit(() -> { go.await(); return clearer.revalidate(p, today()); }),
                    pool.submit(() -> { go.await(); return clearer.revalidate(p, today()); }));
            go.countDown();
            int cleared = 0;
            for (Future<Boolean> f : both) if (f.get(60, TimeUnit.SECONDS)) cleared++;
            assertEquals(1, cleared, "exactly one of them did the clear");
        } finally {
            pool.shutdownNow();
        }
        assertNull(poc(p));
        assertEquals(2, version(p));
        assertEquals(2, auditRows(p), "the assignment and ONE clear: a lost race writes no audit row");
        assertEquals(1, notices(pmId, "STATUS_REPORT_POC_AUTO_CLEARED"));
    }

    // ---- the hooks, through the real services, in the same transaction

    @Test
    void anAdminDeletingTheAllocationClearsThePocAuditedWithTheAdminAndNoticesThePmAndTheOldPoc() {
        long pmId = pm();
        long adminId = admin();
        long e = employee("Removed");
        long p = projectWithPoc(pmId, e);
        long row = allocateRow(p, e, today().minusDays(30), null);
        String where = where(p);

        allocationService.delete(row, emailOf(adminId));

        assertNull(poc(p));
        assertEquals(2, version(p));
        assertEquals("ALLOCATION_REMOVED", lastReason(p));
        assertEquals(adminId, lastActor(p));
        assertEquals("You are no longer the Status Report POC for " + where + " because your allocation was removed.",
                jdbc.queryForObject("SELECT message FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_POC_REMOVED'", String.class, e));
        Map<String, Object> pmNotice = onlyNotice(pmId, "STATUS_REPORT_POC_AUTO_CLEARED");
        assertEquals("Status Report POC cleared", pmNotice.get("title"));
        assertEquals(nameOf(e) + " is no longer the Status Report POC for " + where
                + " because their allocation was removed. Set a new POC in the project settings.", pmNotice.get("message"));
        assertEquals("/projects/" + p + "/settings", pmNotice.get("link"));
        assertEquals(0, noticesAnyType(adminId), "the Admin who did it is never told");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM allocation WHERE id = ?", Integer.class, row),
                "the pending delete was flushed before the clear and survived it");
    }

    @Test
    void aPercentageOnlyEditKeepsThePocButPullingTheEndDateBeforeTodayClearsIt() {
        long pmId = pm();
        long adminId = admin();
        long e = employee("Edited");
        long p = projectWithPoc(pmId, e);
        long row = allocateRow(p, e, today().minusDays(30), null);

        allocationService.update(row, new UpdateAllocationRequest(today().minusDays(30), null, 60, null), emailOf(adminId));
        assertEquals(e, poc(p));
        assertEquals(1, version(p));

        allocationService.update(row, new UpdateAllocationRequest(today().minusDays(30), today().minusDays(1), 60, null), emailOf(adminId));
        assertNull(poc(p));
        assertEquals("ALLOCATION_REMOVED", lastReason(p));
        assertEquals(adminId, lastActor(p));
    }

    @Test
    void rollingBackTheTriggerRollsBackTheClearTheAuditRowAndTheNotices() {
        long pmId = pm();
        long adminId = admin();
        long e = employee("Rolled Back");
        long p = projectWithPoc(pmId, e);
        long row = allocateRow(p, e, today().minusDays(30), null);
        int pmNoticesBefore = noticesAnyType(pmId);
        int pocNoticesBefore = noticesAnyType(e);

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            allocationService.delete(row, emailOf(adminId));
            status.setRollbackOnly();
        });

        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM allocation WHERE id = ?", Integer.class, row), "the delete rolled back");
        assertEquals(e, poc(p));
        assertEquals(1, version(p));
        assertEquals(1, auditRows(p), "only the original assignment");
        assertEquals(pmNoticesBefore, noticesAnyType(pmId));
        assertEquals(pocNoticesBefore, noticesAnyType(e));
    }

    @Test
    void deactivatingAUserClearsThemFromEveryProjectTheyWerePocOf_noticingOnlyTheProjectManagers() {
        long pm1 = pm();
        long pm2 = pm();
        long e = employee("Leaving");
        long p1 = projectWithPoc(pm1, e);
        long p2 = projectWithPoc(pm2, e);
        int ownNoticesBefore = noticesAnyType(e);

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            jdbc.update("UPDATE app_user SET status = 'INACTIVE' WHERE id = ?", e);
            clearer.onUserLeft(e, PocChangeReason.USER_DEACTIVATED);
        });

        for (long p : new long[]{p1, p2}) {
            assertNull(poc(p));
            assertEquals(2, version(p));
            assertEquals("USER_DEACTIVATED", lastReason(p));
            assertNull(lastActor(p));
        }
        assertEquals(1, notices(pm1, "STATUS_REPORT_POC_AUTO_CLEARED"));
        assertEquals(1, notices(pm2, "STATUS_REPORT_POC_AUTO_CLEARED"));
        assertEquals(ownNoticesBefore, noticesAnyType(e), "an inactive user is not told");
    }

    /**
     * The clear's UPDATE flushes the persistence context and then CLEARS it. This is the proof, against a real database, that a
     * change made through a managed entity and still pending when the hook runs is written out first and is not lost.
     */
    @Test
    void aPendingEntityChangeMadeJustBeforeTheClearIsFlushedFirstAndSurvivesIt() {
        long pmId = pm();
        long e = employee("Pending Change");
        long p = projectWithPoc(pmId, e);

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            AppUser managed = users.findById(e).orElseThrow();
            managed.setStatus(AppUser.Status.INACTIVE);
            users.save(managed);                                  // pending: not yet written
            clearer.onUserLeft(e, PocChangeReason.USER_DEACTIVATED);
        });

        assertEquals("INACTIVE", jdbc.queryForObject("SELECT status FROM app_user WHERE id = ?", String.class, e));
        assertNull(poc(p));
        assertEquals("USER_DEACTIVATED", lastReason(p));
    }

    @Test
    void deletingAUserClearsThemWithTheDeletedReason() {
        long pmId = pm();
        long e = employee("Deleted");
        long p = projectWithPoc(pmId, e);
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            jdbc.update("UPDATE app_user SET status = 'INACTIVE', deleted_at = NOW() WHERE id = ?", e);
            clearer.onUserLeft(e, PocChangeReason.USER_DELETED);
        });
        assertNull(poc(p));
        assertEquals("USER_DELETED", lastReason(p));
    }

    @Test
    void closingTheProjectClearsItsPocWithTheSystemAsActorAndNoticesBoth_withoutAskingForANewPoc() {
        long pmId = pm();
        long leadId = employee("Closer Lead");
        long e = employee("Closed Out");
        long p = projectWithPoc(pmId, e);

        projectService.update(p, new UpdateProjectRequest("IT-CLOSED-" + p, "Closed project", null, internalProjectType(),
                "COMPLETED", today().minusDays(80), today(), leadId, pmId), emailOf(admin()));

        assertNull(poc(p));
        assertEquals("PROJECT_CLOSED", lastReason(p));
        assertNull(lastActor(p));
        // the edit itself (pending in the persistence context when the clear ran) was flushed first and survived the clear
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM project WHERE id = ?", String.class, p));
        assertEquals("Closed project", jdbc.queryForObject("SELECT name FROM project WHERE id = ?", String.class, p));
        assertEquals("You are no longer the Status Report POC for IT-CLOSED-" + p + " – Closed project because the project was closed.",
                jdbc.queryForObject("SELECT message FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_POC_REMOVED'", String.class, e));
        String pmMessage = (String) onlyNotice(pmId, "STATUS_REPORT_POC_AUTO_CLEARED").get("message");
        assertTrue(pmMessage.endsWith("because the project was closed."), pmMessage);
        assertFalse(pmMessage.contains("Set a new POC"));
    }

    @Test
    void changingTheProjectManagerKeepsThePocAndTellsOnlyTheNewPm() {
        long oldPm = pm();
        long newPm = pm();
        long adminId = admin();
        long leadId = employee("PM Change Lead");
        long e = employee("Stays POC");
        long p = projectWithPoc(oldPm, e);
        int oldPmBefore = noticesAnyType(oldPm);

        projectService.update(p, new UpdateProjectRequest("IT-PMCHANGE-" + p, "PM change project", null, internalProjectType(),
                "ACTIVE", today().minusDays(80), null, leadId, newPm), emailOf(adminId));

        assertEquals(e, poc(p));
        assertEquals(1, version(p), "a PM change never touches the POC");
        Map<String, Object> notice = onlyNotice(newPm, "PROJECT_PM_ASSIGNED");
        assertEquals("You are now the Project Manager", notice.get("title"));
        assertEquals("You are now the Project Manager of IT-PMCHANGE-" + p + " – PM change project. Its Status Report POC is Stays POC.",
                notice.get("message"));
        assertEquals("/projects/" + p + "/settings", notice.get("link"));
        assertEquals(oldPmBefore, noticesAnyType(oldPm), "the old Project Manager is not told");
        assertEquals(0, notices(adminId, "PROJECT_PM_ASSIGNED"));
    }

    // ---- races with the Project Manager

    @Test
    void anAutoClearThatLandsBetweenLoadAndSaveMakesTheManualSaveA409ShowingTheClearedPoc() {
        long pmId = pm();
        long first = employee("First");
        long second = employee("Second");
        long p = projectWithPoc(pmId, first);
        allocateRow(p, second, today().minusDays(30), null);
        StatusReportPocDto loaded = service.get(emailOf(pmId), p);                     // the PM's page: POC = first, version 1

        assertTrue(clearer.revalidate(p, today()));                                    // first was never allocated: cleared (version 2)

        PocRejection rejection = assertThrows(PocRejection.class,
                () -> service.change(emailOf(pmId), p, UpdateStatusReportPocRequest.of(second, loaded.version())));
        assertEquals(409, rejection.getStatusCode().value());
        assertNull(rejection.getCurrent().pocUserId());
        assertEquals(2, rejection.getCurrent().version());
        assertNull(poc(p));
    }

    @Test
    void anAutoClearForSomeoneWhoIsNoLongerThePocDoesNothing() {
        long pmId = pm();
        long first = employee("Replaced");
        long second = employee("Replacement");
        long p = projectWithPoc(pmId, first);
        writer.change(p, 1, second, load(pmId), PocChangeReason.MANUAL);               // the PM replaced them already (version 2)
        int audits = auditRows(p);

        assertFalse(clearer.onAllocationChanged(first, p, PocChangeReason.ALLOCATION_REMOVED, null));
        assertEquals(0, clearer.onUserLeft(first, PocChangeReason.USER_DEACTIVATED));

        assertEquals(second, poc(p));
        assertEquals(2, version(p));
        assertEquals(audits, auditRows(p), "nothing was written");
    }

    // ---- optional: the "any row" semantics with overlapping rows, which the V54 constraint normally forbids

    /**
     * Overlapping rows for one person on one project cannot exist while allocation_no_overlap (V54) is in place, so this drops
     * it, for this test only, in the THROWAWAY schema (refusing to run anywhere else) and puts it back afterwards.
     */
    @Test
    void withTwoOverlappingRowsAnyRowCoveringTodayKeepsThePocAndOnlyDeletingTheLastOneClearsIt() {
        String schema = db.schema();
        if (!schema.matches("poc_it_[0-9a-f]{8}")
                || !schema.equals(jdbc.queryForObject("SELECT current_schema()", String.class))) {
            throw new IllegalStateException("REFUSING to alter allocation constraints outside the throwaway schema: " + schema);
        }
        long pmId = pm();
        long adminId = admin();
        long e = employee("Overlap");
        long p = projectWithPoc(pmId, e);
        jdbc.execute("ALTER TABLE " + schema + ".allocation DROP CONSTRAINT allocation_no_overlap");
        try {
            long coversToday = allocateRow(p, e, today().minusDays(10), today().plusDays(5));
            long endedYesterday = allocateRow(p, e, today().minusDays(20), today().minusDays(1));   // overlaps the first

            allocationService.delete(endedYesterday, emailOf(adminId));                // the other row still covers today
            assertEquals(e, poc(p));

            allocationService.delete(coversToday, emailOf(adminId));                   // now nothing does
            assertNull(poc(p));
            assertEquals("ALLOCATION_REMOVED", lastReason(p));
        } finally {
            jdbc.update("DELETE FROM allocation WHERE project_id = ?", p);
            jdbc.execute("ALTER TABLE " + schema + ".allocation ADD CONSTRAINT allocation_no_overlap EXCLUDE USING gist ("
                    + "employee_id WITH =, project_id WITH =, daterange(effective_from, effective_to, '[]') WITH &&)");
        }
    }

    // ============================================================ Story 4: pocProjectIds, the Admin list and Remind PMs

    // ---- pocProjectIds (the FILING rule) against real data

    @Test
    void aPocOfSeveralProjectsGetsAllTheFilableOnes_anOnHoldOneIsKeptByRetentionButNotListed() {
        long pmId = pm();
        long e = employee("Multi POC");
        long p1 = projectWithPoc(pmId, e);
        long p2 = projectWithPoc(pmId, e);
        long hold = projectWithPoc(pmId, e);
        for (long p : new long[]{p1, p2, hold}) allocateRow(p, e, today().minusDays(30), null);
        jdbc.update("UPDATE project SET status = 'ON_HOLD' WHERE id = ?", hold);

        List<Long> ids = capabilities.pocProjectIds(load(e), today());

        assertEquals(List.of(Math.min(p1, p2), Math.max(p1, p2)), ids, "ascending, and the On Hold project is not in it");
        assertFalse(clearer.revalidate(hold, today()), "retention keeps an On Hold POC: the sweep does not clear it");
        assertEquals(e, poc(hold));
    }

    @Test
    void aNonPocGetsNothing() {
        long e = employee("Not A POC");
        assertEquals(List.of(), capabilities.pocProjectIds(load(e), today()));
    }

    @Test
    void aStoredPocWhoseAllocationEndedYesterdayIsExcludedOnReadWhileTheRowStillNamesThem() {
        long pmId = pm();
        long e = employee("Ended Yesterday");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), today().minusDays(1));

        assertEquals(List.of(), capabilities.pocProjectIds(load(e), today()));
        assertEquals(e, poc(p), "reading never clears: the sweep or a hook does that");
        assertEquals(1, version(p));
    }

    @Test
    void theOldPocLosesTheProjectOnTheNextReadAfterTheReplaceAndTheNewOneGainsIt() {
        long pmId = pm();
        long oldPoc = employee("Old POC");
        long newPoc = employee("New POC");
        long p = projectWithPoc(pmId, oldPoc);
        allocateRow(p, oldPoc, today().minusDays(30), null);
        allocateRow(p, newPoc, today().minusDays(30), null);
        assertEquals(List.of(p), capabilities.pocProjectIds(load(oldPoc), today()));

        writer.change(p, 1, newPoc, load(pmId), PocChangeReason.MANUAL);

        assertEquals(List.of(), capabilities.pocProjectIds(load(oldPoc), today()));
        assertEquals(List.of(p), capabilities.pocProjectIds(load(newPoc), today()));
    }

    @Test
    void aClosedProjectIsNeverInPocProjectIdsEvenWithAStoredPoc() {
        long pmId = pm();
        long e = employee("Closed Project POC");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), null);
        jdbc.update("UPDATE project SET status = 'COMPLETED' WHERE id = ?", p);
        assertEquals(List.of(), capabilities.pocProjectIds(load(e), today()));
    }

    // ---- the status-app's question: may this person file for this project (PocEligibilityService, real data)

    String codeOfProject(long projectId) {
        return jdbc.queryForObject("SELECT code FROM project WHERE id = ?", String.class, projectId);
    }

    String employeeCodeOf(long userId) {
        return jdbc.queryForObject("SELECT employee_code FROM app_user WHERE id = ?", String.class, userId);
    }

    @Test
    void theEligibilityAnswerAgreesWithPocProjectIdsOnRealData_andFollowsEveryRealChange() {
        long pmId = pm();
        long e = employee("Eligible POC");
        long other = employee("Not The POC");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), null);
        allocateRow(p, other, today().minusDays(30), null);
        String code = codeOfProject(p);
        String ec = employeeCodeOf(e);
        String oldEmail = emailOf(e);

        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(ec, oldEmail, code).reason());
        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(ec, null, code.toLowerCase()).reason(), "the project code ignores case");
        assertEquals(List.of(p), capabilities.pocProjectIds(load(e), today()), "the menu rule and the status-app rule agree");
        assertEquals(PocEligibilityService.Reason.NOT_POC, eligibility.check(employeeCodeOf(other), null, code).reason());
        assertEquals(PocEligibilityService.Reason.IDENTITY_MISMATCH, eligibility.check(ec, emailOf(other), code).reason());
        assertEquals(PocEligibilityService.Reason.UNKNOWN_USER, eligibility.check("NF-00000000", null, code).reason());
        assertEquals(PocEligibilityService.Reason.UNKNOWN_PROJECT, eligibility.check(ec, null, "NO-SUCH-PROJECT").reason());
        assertFalse(eligibility.check(ec, null, code).enforced(), "the flag is off in this context");

        // a renamed email in Sync: the code still finds the person, the old address alone no longer does
        jdbc.update("UPDATE app_user SET email = ? WHERE id = ?", "renamed" + e + "@example.test", e);
        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(ec, oldEmail, code).reason());
        assertEquals(PocEligibilityService.Reason.UNKNOWN_USER, eligibility.check(null, oldEmail, code).reason());

        // On Hold: the POC is kept (retention) but nobody files
        jdbc.update("UPDATE project SET status = 'ON_HOLD' WHERE id = ?", p);
        assertEquals(PocEligibilityService.Reason.PROJECT_NOT_ACTIVE, eligibility.check(ec, null, code).reason());
        assertEquals(List.of(), capabilities.pocProjectIds(load(e), today()));
        assertEquals(e, poc(p), "reading never clears");
        jdbc.update("UPDATE project SET status = 'ACTIVE' WHERE id = ?", p);
        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(ec, null, code).reason());

        // deactivated and soft-deleted accounts are refused
        jdbc.update("UPDATE app_user SET status = 'INACTIVE' WHERE id = ?", e);
        assertEquals(PocEligibilityService.Reason.USER_INACTIVE, eligibility.check(ec, null, code).reason());
        jdbc.update("UPDATE app_user SET status = 'ACTIVE', deleted_at = NOW() WHERE id = ?", e);
        assertEquals(PocEligibilityService.Reason.USER_INACTIVE, eligibility.check(ec, null, code).reason());
        assertEquals(e, poc(p), "reading never clears the stored POC");
    }

    @Test
    void anAllocationThatEndedYesterdayIsNotAllocatedAndAProjectWithNoPocIsNoPoc() {
        long pmId = pm();
        long e = employee("Ended Yesterday Eligibility");
        long p = projectWithPoc(pmId, e);
        allocateRow(p, e, today().minusDays(30), today().minusDays(1));
        assertEquals(PocEligibilityService.Reason.NOT_ALLOCATED, eligibility.check(employeeCodeOf(e), null, codeOfProject(p)).reason());
        assertEquals(e, poc(p), "the row still names them until a hook or the sweep clears it");

        long noPoc = project(pmId, "ACTIVE");
        assertEquals(PocEligibilityService.Reason.NO_POC, eligibility.check(employeeCodeOf(e), null, codeOfProject(noPoc)).reason());
    }

    /**
     * The EMAIL of a soft-deleted account can be reused by a new live account (V23: the unique index covers non-deleted rows
     * only). Asking by that email must find the LIVE account and must not blow up on two rows with the same address.
     * (The employee code is different: it is table-wide UNIQUE since V2, so it cannot be reused and is not tested here.)
     */
    @Test
    void aLiveAccountThatReusesASoftDeletedAccountsEmailIsTheOneFoundByThatEmail() {
        long pmId = pm();
        long old = employee("Left The Company");
        String reusedEmail = emailOf(old);
        long stale = projectWithPoc(pmId, old);                    // the deleted account is still the stored POC of this one
        allocateRow(stale, old, today().minusDays(30), null);
        jdbc.update("UPDATE app_user SET deleted_at = NOW() WHERE id = ?", old);

        long live = jdbc.queryForObject(
                "INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at) "
                        + "VALUES ('Rejoined Under The Same Email', ?, 'x', 'EMPLOYEE', 'ACTIVE', ?, NOW()) RETURNING id",
                Long.class, reusedEmail, String.format("NF-%08d", 90000000 + SEQ.incrementAndGet()));   // the V23 partial index allows this
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM app_user WHERE email = ?", Integer.class, reusedEmail));

        long mine = projectWithPoc(pmId, live);                    // the live account is the POC of this one, allocated today
        allocateRow(mine, live, today().minusDays(30), null);

        // the live account is found: it IS the POC of `mine`, and is NOT the stored POC of `stale`
        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(null, reusedEmail, codeOfProject(mine)).reason());
        assertEquals(PocEligibilityService.Reason.NOT_POC, eligibility.check(null, reusedEmail, codeOfProject(stale)).reason(),
                "had the deleted account been found instead, this would have been USER_INACTIVE");
        // the upper-case / padded spelling resolves the same way
        assertEquals(PocEligibilityService.Reason.OK, eligibility.check(null, "  " + reusedEmail.toUpperCase() + " ", codeOfProject(mine)).reason());
    }

    // ---- the Admin list

    @Test
    void theAdminListShowsOnlyActiveAndOnHoldProjectsWithNoUsablePocWithTheRightReasonsByName() {
        long pmId = pm();
        long valid = employee("Valid POC");
        long stale = employee("Stale POC");
        int n = SEQ.incrementAndGet();
        long noPocActive = projectNamed(pmId, "S4 " + n + " A no poc", "ACTIVE");
        long noPocHold = projectNamed(pmId, "S4 " + n + " B no poc on hold", "ON_HOLD");
        long validActive = projectNamed(pmId, "S4 " + n + " C valid active", "ACTIVE");
        long validHold = projectNamed(pmId, "S4 " + n + " D valid on hold", "ON_HOLD");
        long invalid = projectNamed(pmId, "S4 " + n + " E invalid poc", "ACTIVE");
        long closedNoPoc = projectNamed(pmId, "S4 " + n + " F closed", "COMPLETED");
        long inactiveNoPoc = projectNamed(pmId, "S4 " + n + " G inactive", "INACTIVE");
        writer.change(validActive, 0, valid, load(pmId), PocChangeReason.MANUAL);
        writer.change(validHold, 0, valid, load(pmId), PocChangeReason.MANUAL);
        writer.change(invalid, 0, stale, load(pmId), PocChangeReason.MANUAL);
        allocateRow(validActive, valid, today().minusDays(30), null);
        allocateRow(validHold, valid, today().minusDays(30), null);                      // `stale` is allocated nowhere

        List<MissingPocProjectDto> mine = adminList.missing(today()).stream()
                .filter(r -> r.name().startsWith("S4 " + n + " ")).toList();

        assertEquals(List.of(noPocActive, noPocHold, invalid), mine.stream().map(MissingPocProjectDto::projectId).toList(),
                "listed by project name; valid POCs, closed and inactive projects are not listed");
        assertEquals("NO_POC", mine.get(0).reason());
        assertEquals("ON_HOLD", mine.get(1).status());
        assertEquals("POC_NO_LONGER_VALID", mine.get(2).reason());
        assertEquals("Stale POC", mine.get(2).pocName());
        assertEquals(nameOf(pmId), mine.get(0).pmName());
        assertFalse(mine.stream().anyMatch(r -> r.projectId() == validHold), "an On Hold project with a valid POC is not listed");
        assertFalse(mine.stream().anyMatch(r -> r.projectId() == closedNoPoc || r.projectId() == inactiveNoPoc));
        assertEquals(0, auditRows(noPocActive), "the list is read-only");
    }

    // ---- Remind PMs (needs V120, which the IT adds to the throwaway schema from db-proposed while it is only proposed)

    int nudgeRows(long projectId, long pmId) {
        return jdbc.queryForObject("SELECT count(*) FROM status_report_poc_nudge WHERE project_id = ? AND pm_id = ?", Integer.class, projectId, pmId);
    }

    @Test
    void remindPmsRemindsEachPmOncePerProjectAndPressingAgainSendsNothingNew() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");                                          // no POC

        nudge.remindPms();
        nudge.remindPms();

        assertEquals(1, notices(pmId, "STATUS_REPORT_POC_NUDGE"));
        assertEquals(1, nudgeRows(p, pmId));
        Map<String, Object> notice = onlyNotice(pmId, "STATUS_REPORT_POC_NUDGE");
        assertEquals("Assign a Status Report POC", notice.get("title"));
        Map<String, Object> proj = jdbc.queryForMap("SELECT code, name FROM project WHERE id = ?", p);
        assertEquals("Please assign a Status Report POC for " + proj.get("code") + " – " + proj.get("name") + ".", notice.get("message"));
        assertEquals("/projects/" + p + "/settings", notice.get("link"));
    }

    @Test
    void aProjectWithAUsablePocIsNotRemindedAndAnInactivePmIsSkippedWithoutARow() {
        long okPm = pm();
        long e = employee("Has POC");
        long withPoc = projectWithPoc(okPm, e);
        allocateRow(withPoc, e, today().minusDays(30), null);

        long inactivePm = user("Inactive PM", "PM", "INACTIVE", false);
        long inactivePmProject = project(inactivePm, "ACTIVE");

        nudge.remindPms();

        assertEquals(0, nudgeRows(withPoc, okPm));
        assertEquals(0, notices(okPm, "STATUS_REPORT_POC_NUDGE"));
        assertEquals(0, nudgeRows(inactivePmProject, inactivePm));
        assertEquals(0, notices(inactivePm, "STATUS_REPORT_POC_NUDGE"));
    }

    @Test
    void aNewProjectManagerOfAnAlreadyRemindedProjectIsRemindedOnceToo_theOldOneIsNotRemindedAgain() {
        long oldPm = pm();
        long newPm = pm();
        long p = project(oldPm, "ACTIVE");
        nudge.remindPms();
        assertEquals(1, notices(oldPm, "STATUS_REPORT_POC_NUDGE"));

        jdbc.update("UPDATE project SET pm_id = ? WHERE id = ?", newPm, p);
        nudge.remindPms();
        nudge.remindPms();

        assertEquals(1, notices(oldPm, "STATUS_REPORT_POC_NUDGE"));
        assertEquals(1, notices(newPm, "STATUS_REPORT_POC_NUDGE"));
        assertEquals(1, nudgeRows(p, oldPm));
        assertEquals(1, nudgeRows(p, newPm));
    }

    @Test
    void twoAdminsPressingItTogetherRemindEachPmExactlyOnce() throws Exception {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<StatusReportPocNudgeService.NudgeResult>> both = List.of(
                    pool.submit(() -> { go.await(); return nudge.remindPms(); }),
                    pool.submit(() -> { go.await(); return nudge.remindPms(); }));
            go.countDown();
            for (Future<StatusReportPocNudgeService.NudgeResult> f : both) f.get(90, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, notices(pmId, "STATUS_REPORT_POC_NUDGE"), "one notice, however many presses");
        assertEquals(1, nudgeRows(p, pmId));
    }

    @Test
    void rollingBackAfterRemindPmsLeavesNoRowAndNoNotice() {
        long pmId = pm();
        long p = project(pmId, "ACTIVE");

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            nudge.remindPms();
            status.setRollbackOnly();
        });

        assertEquals(0, nudgeRows(p, pmId), "the row and the notice commit or roll back together");
        assertEquals(0, notices(pmId, "STATUS_REPORT_POC_NUDGE"));
    }

    /** Without V120 the action is a clear 503 and nothing else is affected. Renames the table in the THROWAWAY schema only. */
    @Test
    void withoutTheReminderTableRemindPmsIs503AndNothingIsSent() {
        String schema = db.schema();
        if (!schema.matches("poc_it_[0-9a-f]{8}")
                || !schema.equals(jdbc.queryForObject("SELECT current_schema()", String.class))) {
            throw new IllegalStateException("REFUSING to alter tables outside the throwaway schema: " + schema);
        }
        long pmId = pm();
        project(pmId, "ACTIVE");
        jdbc.execute("ALTER TABLE " + schema + ".status_report_poc_nudge RENAME TO status_report_poc_nudge_hidden");
        try {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> nudge.remindPms());
            assertEquals(503, e.getStatusCode().value());
            assertTrue(e.getReason().contains("V120"));
            assertEquals(0, notices(pmId, "STATUS_REPORT_POC_NUDGE"));
            assertEquals(List.of(), capabilities.pocProjectIds(load(pmId), today()), "everything else still works");
        } finally {
            jdbc.execute("ALTER TABLE " + schema + ".status_report_poc_nudge_hidden RENAME TO status_report_poc_nudge");
        }
    }

    // ======================================================== the sidebar list: StatusReportPocService.myProjects

    long projectNamed(long pmId, String name, String status) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject(
                "INSERT INTO project (code, name, project_type_id, status, pm_id, start_date, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, CURRENT_DATE - 90, NOW()) RETURNING id",
                Long.class, "IT-" + n, name, internalProjectType(), status, pmId);
    }

    String emailOf(long userId) {
        return jdbc.queryForObject("SELECT email FROM app_user WHERE id = ?", String.class, userId);
    }

    @Test
    void myProjectsListsOnlyThisPmsProjectsInEveryStatusOrderedByNameWithPocNames() {
        long pmId = pm();
        long otherPm = pm();
        int n = SEQ.incrementAndGet();
        // names differ at the first letter and share a case, so the order does not depend on the database's collation
        long gamma = projectNamed(pmId, "Gamma-" + n, "COMPLETED");
        long alpha = projectNamed(pmId, "Alpha-" + n, "ACTIVE");
        long delta = projectNamed(pmId, "Delta-" + n, "INACTIVE");
        long beta = projectNamed(pmId, "Beta-" + n, "ON_HOLD");
        long notMine = projectNamed(otherPm, "Alpha-other-" + n, "ACTIVE");
        long pocUser = employee("Listed POC");
        writer.change(beta, 0, pocUser, load(pmId), PocChangeReason.MANUAL);

        List<MyPocProjectDto> rows = service.myProjects(emailOf(pmId));

        assertEquals(List.of("Alpha-" + n, "Beta-" + n, "Delta-" + n, "Gamma-" + n), rows.stream().map(MyPocProjectDto::name).toList());
        assertEquals(List.of("ACTIVE", "ON_HOLD", "INACTIVE", "COMPLETED"), rows.stream().map(MyPocProjectDto::status).toList());
        assertEquals(List.of(alpha, beta, delta, gamma), rows.stream().map(MyPocProjectDto::projectId).toList());
        assertFalse(rows.stream().anyMatch(r -> r.projectId() == notMine), "another PM's project must never be listed");
        MyPocProjectDto betaRow = rows.get(1);
        assertEquals(pocUser, betaRow.pocUserId());
        assertEquals("Listed POC", betaRow.pocName());
        assertNull(rows.get(0).pocUserId());
        assertNull(rows.get(0).pocName());

        // and the other PM sees only theirs
        assertEquals(List.of(notMine), service.myProjects(emailOf(otherPm)).stream().map(MyPocProjectDto::projectId).toList());
    }

    @Test
    void myProjectsIsRefusedToAnyoneWhoIsNotAnActivePmEvenIfTheyAreSomeProjectsPmId() {
        long admin = user("IT Admin", "ADMIN", "ACTIVE", false);
        long superAdmin = user("IT Super Admin", "SUPERADMIN", "ACTIVE", false);
        long employee = employee("IT Employee");
        long lead = employee("IT Lead");
        long inactivePm = user("IT Inactive PM", "PM", "INACTIVE", false);
        projectNamed(admin, "Admin-owned " + SEQ.incrementAndGet(), "ACTIVE");          // pm_id is an Admin: the ARENA situation
        projectNamed(employee, "Employee-owned " + SEQ.incrementAndGet(), "ACTIVE");    // pm_id is an Employee: the QFORCE AI situation
        projectNamed(inactivePm, "Inactive-PM-owned " + SEQ.incrementAndGet(), "ACTIVE");
        for (long who : new long[]{admin, superAdmin, employee, lead, inactivePm}) {
            ResponseStatusException refusal = assertThrows(ResponseStatusException.class, () -> service.myProjects(emailOf(who)));
            assertEquals(403, refusal.getStatusCode().value());
        }
    }
}
