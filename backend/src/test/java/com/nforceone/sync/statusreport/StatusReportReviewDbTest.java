package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.notification.NotificationRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.DailyReportBody;
import com.nforceone.sync.statusreport.daily.DailyReportDtos;
import com.nforceone.sync.statusreport.daily.DailyReportRules;
import com.nforceone.sync.statusreport.daily.JdbcStatusReportStore;
import com.nforceone.sync.statusreport.daily.ReportingWindow;
import com.nforceone.sync.statusreport.daily.StatusReportExcuseService;
import com.nforceone.sync.statusreport.daily.StatusReportNotifier;
import com.nforceone.sync.statusreport.daily.StatusReportPolicy;
import com.nforceone.sync.statusreport.daily.StatusReportRejection;
import com.nforceone.sync.statusreport.daily.StatusReportReviewService;
import com.nforceone.sync.statusreport.daily.StatusReportService;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Database-backed tests for Phase 2 (approve, send back, notifications, excuses) against REAL PocWriter, the real JDBC store, the
 * real services and the real after-commit notifier. WRITTEN, NOT RUN by Claude: they need a LOCAL database whose name ends in _test
 * (POC_IT_DB_URL, POC_IT_DB_USER, POC_IT_DB_PASSWORD); with those unset every test is SKIPPED, with anything else the run is REFUSED
 * (see {@link PocItDatabase}). The schema is a throwaway one built by Flyway from db/migration + db-proposed V120 and V121.
 *
 * <p>The business clock is FIXED at 10:30 IST on Thursday 26 Nov 2026, so the dates below are always "today" and earlier.
 * Every test makes its own users and project, so tests do not depend on each other.
 */
@EnabledIfEnvironmentVariable(named = PocItDatabase.ENV_URL, matches = ".+",
        disabledReason = "SKIPPED: POC_IT_DB_URL is not set. Create a LOCAL database whose name ends in _test and set POC_IT_DB_URL, POC_IT_DB_USER and POC_IT_DB_PASSWORD.")
@SpringBootTest(classes = StatusReportReviewDbTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StatusReportReviewDbTest {

    static PocItDatabase db;
    static final AtomicInteger SEQ = new AtomicInteger(7000);

    @BeforeAll
    static void build() {
        db = PocItDatabase.prepare();
    }

    @AfterAll
    static void drop() {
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
            return new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-26T05:00:00Z"), ZoneOffset.UTC));
        }

        @Bean ObjectMapper objectMapper() { return JsonMapper.builder().build(); }

        @Bean PocWriter pocWriter(ProjectRepository p, AppUserRepository u, AuditLogRepository a, BusinessClock c, ObjectMapper m, ApplicationEventPublisher e) {
            return new PocWriter(p, u, a, c, m, e);
        }

        @Bean PocValidity pocValidity(AllocationRepository a, BusinessClock c) { return new PocValidity(a, c); }

        @Bean StatusReportPocProperties statusReportPocProperties() { return new StatusReportPocProperties(); }

        @Bean PocCapabilityService pocCapabilityService(ProjectRepository p, PocValidity v, StatusReportPocProperties props) {
            return new PocCapabilityService(p, v, props);
        }

        @Bean NotificationService notificationService(NotificationRepository n, AppUserRepository u) { return new NotificationService(n, u); }

        @Bean JdbcStatusReportStore statusReportStore(JdbcTemplate jdbc) { return new JdbcStatusReportStore(jdbc); }

        /** A Team Lead is not part of what these tests prove; a stub that knows no leads keeps the wiring small. */
        @Bean LeadAccessService leadAccessService() { return Mockito.mock(LeadAccessService.class); }

        @Bean StatusReportPolicy statusReportPolicy(PocValidity v, LeadAccessService l) { return new StatusReportPolicy(v, l); }

        @Bean ReportingWindow reportingWindow() { return new ReportingWindow(); }

        @Bean StatusReportService statusReportService(AppUserRepository u, ProjectRepository p, HolidayRepository h, BusinessClock c, StatusReportPolicy pol,
                                                      PocCapabilityService cap, StatusReportStore s, ReportingWindow w, ApplicationEventPublisher e) {
            return new StatusReportService(u, p, h, c, pol, cap, s, w, e);
        }

        @Bean StatusReportReviewService statusReportReviewService(AppUserRepository u, ProjectRepository p, StatusReportStore s, StatusReportPolicy pol,
                                                                  LeadAccessService l, ApplicationEventPublisher e) {
            return new StatusReportReviewService(u, p, s, pol, l, e, new tools.jackson.databind.ObjectMapper());
        }

        @Bean StatusReportExcuseService statusReportExcuseService(AppUserRepository u, ProjectRepository p, StatusReportStore s, BusinessClock c, ReportingWindow w) {
            return new StatusReportExcuseService(u, p, s, c, w);
        }

        /** The REAL notifier: it listens AFTER_COMMIT and writes in its own transaction, exactly as in the application. */
        @Bean StatusReportNotifier statusReportNotifier(NotificationService n, AppUserRepository u, ProjectRepository p, PlatformTransactionManager tx) {
            return new StatusReportNotifier(n, u, p, tx);
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository users;
    @Autowired PocWriter writer;
    @Autowired StatusReportService service;
    @Autowired StatusReportReviewService review;
    @Autowired StatusReportExcuseService excuseService;

    /* ------------------------------------------------------------------------------------------------ fixtures */

    long user(String role) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject("INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at) "
                        + "VALUES (?, ?, 'x', ?, 'ACTIVE', ?, NOW()) RETURNING id", Long.class,
                "SRR " + n, "srr" + n + "@example.test", role, String.format("NF-%08d", 92000000 + n));
    }

    String email(long userId) {
        return jdbc.queryForObject("SELECT email FROM app_user WHERE id = ?", String.class, userId);
    }

    AppUser load(long userId) {
        return users.findById(userId).orElseThrow();
    }

    long project(long pmId) {
        int n = SEQ.incrementAndGet();
        long type = jdbc.queryForObject("SELECT id FROM project_type WHERE requires_client = FALSE ORDER BY id LIMIT 1", Long.class);
        long id = jdbc.queryForObject("INSERT INTO project (code, name, project_type_id, status, pm_id, start_date, created_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', ?, DATE '2026-11-23', NOW()) RETURNING id", Long.class, "SRR-" + n, "SRR project " + n, type, pmId);
        // SYNC-755: a daily report cannot be submitted until the PM has planned a sprint; the bodies below file under sprint 3
        jdbc.update("INSERT INTO project_sprint (project_id, sprint_number, start_date, end_date) VALUES (?, 3, DATE '2026-11-02', DATE '2026-11-27')", id);
        return id;
    }

    void allocate(long projectId, long userId) {
        jdbc.update("INSERT INTO allocation (employee_id, project_id, allocation_pct, effective_from, effective_to, created_at) "
                + "VALUES (?, ?, 50, DATE '2026-11-01', NULL, NOW())", userId, projectId);
    }

    static DailyReportBody body(long projectId, String date, String summary) {
        return new DailyReportBody(projectId, "3", "2026-11-02", "2026-11-27", date, "Prep", "Rev", "Green", summary, "Scope", "Dev " + summary, "QA " + summary,
                List.of(new DailyReportBody.TestRow("Login", "10", "8", "6", "1", "1", "ok")), new DailyReportBody.Defects("2", "1", "3", "1", "c"),
                List.of(), List.of("Continue"), null);
    }

    long filed(String email, long project, String date) {
        long id = service.create(email, body(project, date, "summary " + date + " " + SEQ.incrementAndGet())).id();
        service.submit(email, id);
        return id;
    }

    int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static void assertStatus(int status, org.junit.jupiter.api.function.Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    /* ---------------------------------------------------------------------------- approve after a REAL POC replace */

    @Test
    void aPendingReportIsApprovedAfterTheProjectsPocWasReplacedThroughPocWriter() {
        long pm = user("PM"), e1 = user("EMPLOYEE"), e2 = user("EMPLOYEE"), p = project(pm);
        allocate(p, e1);
        allocate(p, e2);
        writer.change(p, 0, e1, load(pm), PocChangeReason.MANUAL);                    // e1 becomes the POC

        long pending = filed(email(e1), p, "2026-11-23");                              // e1's report is waiting for approval
        long draft = service.create(email(e1), body(p, "2026-11-24", "draft of e1")).id();

        writer.change(p, 1, e2, load(pm), PocChangeReason.MANUAL);                    // a REAL replace: e2 is the POC now
        assertEquals(e2, jdbc.queryForObject("SELECT status_report_poc_id FROM project WHERE id = ?", Long.class, p));

        // the old POC lost everything on the filing side...
        assertStatus(403, () -> service.create(email(e1), body(p, "2026-11-25", "x")));
        assertStatus(403, () -> service.submit(email(e1), draft));
        DailyReportDtos.Report old = service.get(email(e1), draft);
        assertFalse(old.editable());
        assertEquals("NOT_POC", old.readOnlyReason());

        // ...but the pending report is still decided by the project's PM, and it keeps its original owner
        long version = jdbc.queryForObject("SELECT version FROM status_report WHERE id = ?", Long.class, pending);
        review.approve(email(pm), pending, version);
        assertEquals("APPROVED", jdbc.queryForObject("SELECT state FROM status_report WHERE id = ?", String.class, pending));
        assertEquals(e1, jdbc.queryForObject("SELECT owner_id FROM status_report WHERE id = ?", Long.class, pending));
        assertEquals(pm, jdbc.queryForObject("SELECT decided_by FROM status_report WHERE id = ?", Long.class, pending));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE report_id = ? AND action = 'APPROVE' AND capacity = 'pm'", pending));
        // the owner (the OLD POC) is told, after the commit, by the real notifier
        assertEquals(1, count("SELECT count(*) FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_APPROVED'", e1));
    }

    /* ---------------------------------------------------------------------- SYNC-773: Team Lead replaced after submit */

    @Test
    void aReportPendingOnAReplacedTeamLeadStaysInTheirQueueAndBothTeamLeadsMayDecideIt_whileThePmCannot() {
        long pm = user("PM"), oldLead = user("EMPLOYEE"), newLead = user("EMPLOYEE"), e1 = user("EMPLOYEE"), p = project(pm);
        allocate(p, e1);
        writer.change(p, 0, e1, load(pm), PocChangeReason.MANUAL);                    // e1 is the POC
        jdbc.update("UPDATE project SET lead_id = ? WHERE id = ?", oldLead, p);

        long pending = filed(email(e1), p, "2026-11-23");                              // routed to the Team Lead of the day
        assertEquals(oldLead, jdbc.queryForObject("SELECT approver_id FROM status_report WHERE id = ?", Long.class, pending));

        jdbc.update("UPDATE project SET lead_id = ? WHERE id = ?", newLead, p);       // the User Admin replaces the Team Lead

        // the real SQL: the old Team Lead (who leads nothing now) still has it in the queue, and may decide it
        var oldQueue = review.queue(email(oldLead), null, null, null);
        assertEquals(List.of(pending), oldQueue.stream().map(DailyReportDtos.ReviewRow::id).toList());
        assertTrue(oldQueue.get(0).canDecide());
        assertEquals(pending, service.get(email(oldLead), pending).id());

        // the PM sees it but may not decide it (only once it has escalated); the new Team Lead has the actions too (SYNC-773 QA)
        long version = jdbc.queryForObject("SELECT version FROM status_report WHERE id = ?", Long.class, pending);
        assertStatus(403, () -> review.approve(email(pm), pending, version));
        assertTrue(review.queue(email(newLead), null, null, null).get(0).canDecide());

        review.approve(email(oldLead), pending, version);
        assertEquals("APPROVED", jdbc.queryForObject("SELECT state FROM status_report WHERE id = ?", String.class, pending));
        assertEquals(oldLead, jdbc.queryForObject("SELECT decided_by FROM status_report WHERE id = ?", Long.class, pending));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE report_id = ? AND action = 'APPROVE' AND capacity = 'tl'", pending));
        var after = review.queue(email(oldLead), null, null, null);                    // decided: it stays in their list, without actions
        assertEquals(List.of(pending), after.stream().map(DailyReportDtos.ReviewRow::id).toList());
        assertTrue(!after.get(0).canDecide());
    }

    @Test
    void theProjectsPmSendsAPendingReportBackAfterARealReplaceAndTheNewPocFilesTheDayAgain_andAnAdminCannot() {
        long pm = user("PM"), admin = user("ADMIN"), e1 = user("EMPLOYEE"), e2 = user("EMPLOYEE"), p = project(pm);
        allocate(p, e1);
        allocate(p, e2);
        writer.change(p, 0, e1, load(pm), PocChangeReason.MANUAL);
        long pending = filed(email(e1), p, "2026-11-23");
        writer.change(p, 1, e2, load(pm), PocChangeReason.MANUAL);

        long version = jdbc.queryForObject("SELECT version FROM status_report WHERE id = ?", Long.class, pending);
        // an Admin who is not the project's PM is read-only: 403, and nothing changes
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> review.sendBack(email(admin), pending, version, "Add the failed test ids"));
        assertEquals("SUBMITTED", jdbc.queryForObject("SELECT state FROM status_report WHERE id = ?", String.class, pending));
        review.sendBack(email(pm), pending, version, "Add the failed test ids");
        assertEquals("SENT_BACK", jdbc.queryForObject("SELECT state FROM status_report WHERE id = ?", String.class, pending));
        assertEquals("Add the failed test ids", jdbc.queryForObject("SELECT review_comment FROM status_report WHERE id = ?", String.class, pending));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE report_id = ? AND action = 'SEND_BACK' AND capacity = 'pm'", pending));
        assertEquals(1, count("SELECT count(*) FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_SENT_BACK' AND message LIKE '%Add the failed test ids%'", e1));

        // the sent-back day belongs to a previous POC now: the calendar says so, the new POC files it again, and it is superseded
        DailyReportDtos.Board board = service.board(email(e2), null);
        assertEquals("previous_poc", board.projects().get(0).days().stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 23))).findFirst().orElseThrow().status());
        long fresh = service.create(email(e2), body(p, "2026-11-23", "e2's own report")).id();
        assertNotNull(jdbc.queryForObject("SELECT superseded_at FROM status_report WHERE id = ?", java.sql.Timestamp.class, pending));
        assertEquals(e1, jdbc.queryForObject("SELECT owner_id FROM status_report WHERE id = ?", Long.class, pending));
        assertEquals(e2, jdbc.queryForObject("SELECT owner_id FROM status_report WHERE id = ?", Long.class, fresh));
    }

    /* ----------------------------------------------------------------------------------------- excuse unblocks days */

    @Test
    void anExcuseUnblocksTheLaterDaysAndTakingItBackBlocksThemAgain() {
        long pm = user("PM"), admin = user("ADMIN"), e1 = user("EMPLOYEE"), p = project(pm);
        allocate(p, e1);
        writer.change(p, 0, e1, load(pm), PocChangeReason.MANUAL);

        // 23 Nov was never filed: the 24th is refused
        StatusReportRejection blocked = (StatusReportRejection) assertThrows(StatusReportRejection.class,
                () -> service.create(email(e1), body(p, "2026-11-24", "blocked")));
        assertEquals("missed_days", ((DailyReportRules.RuleIssue) blocked.getRules().get(0)).code());

        // a reason is required, the future is refused, and only Admin / Super Admin may
        assertEquals("REASON_REQUIRED", ((StatusReportRejection) assertThrows(StatusReportRejection.class,
                () -> excuseService.excuse(email(admin), new DailyReportDtos.ExcuseRequest(p, "2026-11-23", " ")))).getCode());
        assertEquals("FUTURE_DATE", ((StatusReportRejection) assertThrows(StatusReportRejection.class,
                () -> excuseService.excuse(email(admin), new DailyReportDtos.ExcuseRequest(p, "2026-11-27", "r")))).getCode());
        assertStatus(403, () -> excuseService.excuse(email(pm), new DailyReportDtos.ExcuseRequest(p, "2026-11-23", "On Hold")));

        excuseService.excuse(email(admin), new DailyReportDtos.ExcuseRequest(p, "2026-11-23", "Project was On Hold"));
        assertEquals(1, count("SELECT count(*) FROM status_report_excuse WHERE project_id = ? AND excused_date = DATE '2026-11-23'", p));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE project_id = ? AND action = 'EXCUSE' AND actor_id = ?", p, admin));

        DailyReportDtos.Board board = service.board(email(e1), null);
        assertEquals("excused", board.projects().get(0).days().stream().filter(d -> d.date().equals(LocalDate.of(2026, 11, 23))).findFirst().orElseThrow().status());
        long id = filed(email(e1), p, "2026-11-24");                                    // now allowed, and submittable
        assertEquals("SUBMITTED", jdbc.queryForObject("SELECT state FROM status_report WHERE id = ?", String.class, id));

        excuseService.unexcuse(email(admin), p, "2026-11-23");
        assertEquals(0, count("SELECT count(*) FROM status_report_excuse WHERE project_id = ?", p));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE project_id = ? AND action = 'UNEXCUSE'", p));
        StatusReportRejection again = (StatusReportRejection) assertThrows(StatusReportRejection.class,
                () -> service.create(email(e1), body(p, "2026-11-25", "blocked again")));
        assertEquals("missed_days", ((DailyReportRules.RuleIssue) again.getRules().get(0)).code());
        assertTrue(service.board(email(e1), null).projects().get(0).missing().stream().anyMatch(m -> m.date().equals(LocalDate.of(2026, 11, 23))));
    }

    @Test
    void theSubmitNoticeReachesTheProjectsPmAfterCommitAndNobodyIsToldOfARolledBackSubmit() {
        long pm = user("PM"), e1 = user("EMPLOYEE"), p = project(pm);
        allocate(p, e1);
        writer.change(p, 0, e1, load(pm), PocChangeReason.MANUAL);
        long draft = service.create(email(e1), body(p, "2026-11-23", "incomplete").withExpected(null)).id();
        // make it incomplete: a submit that is refused tells nobody
        jdbc.update("UPDATE status_report SET summary = NULL WHERE id = ?", draft);
        assertThrows(StatusReportRejection.class, () -> service.submit(email(e1), draft));
        assertEquals(0, count("SELECT count(*) FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_SUBMITTED'", pm));
        jdbc.update("UPDATE status_report SET summary = 'filled in' WHERE id = ?", draft);
        service.submit(email(e1), draft);
        assertEquals(1, count("SELECT count(*) FROM notification WHERE user_id = ? AND type = 'STATUS_REPORT_SUBMITTED' AND link = ?", pm, "/report-review?report=" + draft));
    }
}
