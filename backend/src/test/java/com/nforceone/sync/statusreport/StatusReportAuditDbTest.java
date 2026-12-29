package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportRepository;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos;
import com.nforceone.sync.statusreport.admin.StatusReportAuditRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Database-backed tests for the Status Report Audit trail and the Pending-with-TL / Pending-with-PM / Escalated buckets (V121 + V123).
 * WRITTEN, NOT RUN by Claude: like {@link StatusReportDbTest} they need a LOCAL database whose name ends in _test and are SKIPPED when
 * POC_IT_DB_URL is unset. They run the real SQL of {@link StatusReportAuditRepository} and {@link AdminStatusReportRepository}.
 */
@EnabledIfEnvironmentVariable(named = PocItDatabase.ENV_URL, matches = ".+",
        disabledReason = "SKIPPED: POC_IT_DB_URL is not set. Create a LOCAL database whose name ends in _test and set POC_IT_DB_URL, POC_IT_DB_USER and POC_IT_DB_PASSWORD.")
class StatusReportAuditDbTest {

    static PocItDatabase db;
    static JdbcTemplate jdbc;
    static StatusReportAuditRepository audit;
    static AdminStatusReportRepository reports;
    static final AtomicInteger SEQ = new AtomicInteger(7000);

    static final String[] TOUCHED_TABLES = {"app_user", "project", "project_type", "status_report", "status_report_event", "audit_log"};

    @BeforeAll
    static void build() {
        db = PocItDatabase.prepare();
        db.requireTables(TOUCHED_TABLES);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(db.jdbcUrl(), db.user(), db.password()));
        audit = new StatusReportAuditRepository(jdbc);
        reports = new AdminStatusReportRepository(jdbc);
    }

    @AfterAll
    static void drop() {
        if (db != null) db.close();
    }

    long user(String name) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject("INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at) "
                        + "VALUES (?, ?, 'x', 'EMPLOYEE', 'ACTIVE', ?, NOW()) RETURNING id", Long.class,
                name + " " + n, "sra" + n + "@example.test", String.format("NF-%08d", 92000000 + n));
    }

    long project(long pm, Long lead) {
        int n = SEQ.incrementAndGet();
        long type = jdbc.queryForObject("SELECT id FROM project_type WHERE requires_client = FALSE ORDER BY id LIMIT 1", Long.class);
        return jdbc.queryForObject("INSERT INTO project (code, name, project_type_id, status, pm_id, lead_id, start_date, created_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', ?, ?, DATE '2026-11-01', NOW()) RETURNING id", Long.class, "SRA-" + n, "SRA project " + n, type, pm, lead);
    }

    long report(long project, long owner, String date, String state, Long approver, boolean escalated) {
        return jdbc.queryForObject("INSERT INTO status_report (project_id, owner_id, state, period_date, title, submitted_at, approver_id, escalated_at) "
                        + "VALUES (?, ?, ?, ?::date, 't', NOW(), ?, " + (escalated ? "NOW()" : "NULL") + ") RETURNING id", Long.class,
                project, owner, state, date, approver);
    }

    void event(long project, Long report, long actor, String action, String capacity, String detail, String at) {
        jdbc.update("INSERT INTO status_report_event (project_id, report_id, actor_id, action, capacity, detail, at) VALUES (?, ?, ?, ?, ?, ?, ?::timestamptz)",
                project, report, actor, action, capacity, detail, at);
    }

    /* -------------------------------------------------------------------------------- the pending buckets */

    @Test
    void aSubmittedReportIsInExactlyOneBucketAndTheListCountsAndFilterAgree() {
        long pm = user("PM"), tl = user("TL"), poc = user("POC");
        long p = project(pm, tl);
        long withTl = report(p, poc, "2026-12-01", "SUBMITTED", tl, false);
        long withPm = report(p, tl, "2026-12-02", "SUBMITTED", pm, false);      // the TL filed it, so the PM decides directly
        long legacy = report(p, poc, "2026-12-03", "SUBMITTED", null, false);   // submitted before V123: no approver recorded
        long escalated = report(p, poc, "2026-12-04", "SUBMITTED", tl, true);   // escalated wins over the approver
        report(p, poc, "2026-12-05", "APPROVED", tl, false);
        report(p, poc, "2026-12-06", "SENT_BACK", tl, false);
        report(p, poc, "2026-12-07", "DRAFT", null, false);                     // a draft never shows

        Filters mine = new Filters(p, null, null, null, null, null, null, null);
        Map<String, Integer> c = reports.counts("DAILY", mine);
        assertEquals(1, c.get("PENDING_TL"));
        assertEquals(2, c.get("PENDING_PM"));     // the TL-filed report and the pre-V123 one
        assertEquals(1, c.get("ESCALATED"));
        assertEquals(1, c.get("APPROVED"));
        assertEquals(1, c.get("REJECTED"));
        assertEquals(6, c.values().stream().mapToInt(Integer::intValue).sum());   // every listed report once, the draft not at all

        assertEquals(List.of(withTl), ids(p, "PENDING_TL"));
        assertEquals(List.of(withPm, legacy), ids(p, "PENDING_PM").stream().sorted().toList());
        assertEquals(List.of(escalated), ids(p, "ESCALATED"));
        assertEquals(4, ids(p, "PENDING").size());                                // the three pending buckets together
        assertEquals(0, ids(p, "NOT_A_STATE").size());                            // an unknown state matches nothing
        assertEquals("PENDING_TL", reports.list("DAILY", new Filters(p, null, null, null, "PENDING_TL", null, null, null), 10).get(0).state());
    }

    private List<Long> ids(long project, String state) {
        return reports.list("DAILY", new Filters(project, null, null, null, state, null, null, null), 100).stream().map(r -> r.id()).toList();
    }

    /* ------------------------------------------------------------------------------------------ the audit */

    @Test
    void theTrailMergesEventsAndPocChangesAndTellsASubmitFromAResubmit() {
        long pm = user("PM"), poc = user("POC"), admin = user("Admin");
        long p = project(pm, null);
        long r = report(p, poc, "2026-12-01", "SUBMITTED", pm, false);
        event(p, r, poc, "CREATE", null, "2026-12-01", "2026-12-01T04:00:00Z");   // SYNC-777: starting a report is its own action, not "other"
        event(p, r, poc, "CLONE", null, "from report 1", "2026-12-01T04:30:00Z");
        event(p, r, poc, "SUBMIT", null, "first", "2026-12-01T05:00:00Z");
        event(p, r, pm, "SEND_BACK", "pm", "add tickets", "2026-12-01T06:00:00Z");
        event(p, r, poc, "SUBMIT", null, "second", "2026-12-01T07:00:00Z");
        event(p, r, pm, "ESCALATE", "system", "no decision after 48h; escalated to PM", "2026-12-01T08:00:00Z");
        event(p, r, pm, "APPROVE", "pm", "t", "2026-12-01T09:00:00Z");
        event(p, r, poc, "WITHDRAW", null, "t", "2026-12-01T09:30:00Z");
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, before_value, after_value, occurred_at) "
                        + "VALUES ('PROJECT', ?, 'STATUS_REPORT_POC_CHANGED', ?, ?::jsonb, ?::jsonb, ?::timestamptz)", p, admin,
                "{\"statusReportPocName\":\"Old Poc\"}", "{\"statusReportPocName\":\"New Poc\",\"reason\":\"MANUAL\"}", "2026-11-30T05:00:00Z");
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, occurred_at) VALUES ('PROJECT', ?, 'SOMETHING_ELSE', ?, NOW())", p, admin);

        StatusReportAuditDtos.Filters mine = new StatusReportAuditDtos.Filters(p, null, null, null, null);
        var rows = audit.page(mine, false, 0, 50);   // oldest first
        assertEquals(List.of("POC_ASSIGNED", "CREATE", "CLONE", "SUBMIT", "REJECT", "RESUBMIT", "ESCALATE", "APPROVE", "WITHDRAW"), rows.stream().map(e -> e.action()).toList());

        var poc0 = rows.get(0);
        assertEquals("POC changed from Old Poc to New Poc", poc0.details());
        assertNull(poc0.reportId());
        assertNull(poc0.periodDate());
        assertEquals(p, poc0.projectId());
        assertEquals(admin, poc0.actorId());

        var escalate = rows.get(6);
        assertEquals("System", escalate.actorName());   // the automatic escalation is not blamed on the PM
        assertNull(escalate.actorRole());
        var submit = rows.get(3);
        assertEquals(java.time.LocalDate.of(2026, 12, 1), submit.periodDate());
        assertEquals("DAILY", submit.reportType());
        assertEquals(Instant.parse("2026-12-01T05:00:00Z"), submit.at());

        StatusReportAuditDtos.Summary s = audit.summary(mine);
        assertEquals(9, s.total());
        assertEquals(1, s.withdrawn());
        assertEquals(1, s.pocAssigned());
        assertEquals(1, s.created());
        assertEquals(1, s.cloned());
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, "CLONE", null, null, null)));
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, "CREATE", null, null, null)));
        assertEquals(2, s.submitted());   // submit + resubmit
        assertEquals(1, s.approved());
        assertEquals(1, s.rejected());
        assertEquals(1, s.escalated());
        assertEquals(0, s.other());
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, "RESUBMIT", null, null, null)));
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, null, "admin", null, null)));   // only the POC assignment was done by the Admin
    }

    @Test
    void aResubmitStaysAResubmitWhateverTheFiltersAre() {
        long pm = user("PM"), poc = user("POC");
        long p = project(pm, null);
        long r = report(p, poc, "2026-12-01", "SUBMITTED", pm, false);
        event(p, r, poc, "SUBMIT", null, "first", "2026-12-01T05:00:00Z");
        event(p, r, poc, "SUBMIT", null, "second", "2026-12-01T07:00:00Z");
        // a date filter that excludes the first submit must not turn the second into a "first submit"
        var from = Instant.parse("2026-12-01T06:00:00Z");
        var rows = audit.page(new StatusReportAuditDtos.Filters(p, null, null, from, null), true, 0, 10);
        assertEquals(1, rows.size());
        assertEquals("RESUBMIT", rows.get(0).action());
    }

    @Test
    void theActorFilterIsAContainsAndTheLikeCharactersAreLiteral() {
        long pm = user("PM"), poc = user("Zed Poc");
        long p = project(pm, null);
        long r = report(p, poc, "2026-12-01", "SUBMITTED", pm, false);
        event(p, r, poc, "SUBMIT", null, "x", "2026-12-01T05:00:00Z");
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, null, "zed", null, null)));
        assertEquals(0, audit.count(new StatusReportAuditDtos.Filters(p, null, "%", null, null)));   // not a wildcard
        assertTrue(audit.projects().stream().anyMatch(o -> o.id() == p));
    }

    /** SYNC-931: EOD lifecycle rows written to audit_log by the EOD services appear in the trail, are told apart by type, and filter by project. */
    @Test
    void eodRowsAreInTheTrailWithTheirOwnTypeAndFilterByProject() {
        long pm = user("PM"), emp = user("Employee");
        long p = project(pm, null);
        long entryId = 5000 + SEQ.incrementAndGet();
        String body = "{\"employeeName\":\"Asha Rao\",\"entryDate\":\"2026-12-01\",\"projectId\":" + p + ",\"projectName\":\"Alpha\"}";
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, after_value, occurred_at) VALUES ('EOD_ENTRY', ?, 'EOD_APPROVED', ?, ?, NOW())", entryId, pm, body);
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, after_value, occurred_at) VALUES ('EOD_ENTRY', ?, 'EOD_CLARIFICATION_REQUESTED', ?, ?, NOW())", entryId, pm, body);
        // a Daily Log: two submits are a submit then a resubmit, with no project and the old date key
        String plain = "{\"date\":\"2026-12-02\",\"employeeName\":\"Asha Rao\"}";
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, after_value, occurred_at) VALUES ('EOD_ENTRY', ?, 'PLAIN_LOG_SUBMITTED', ?, ?, NOW() - interval '2 minutes')", entryId + 1, emp, plain);
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, after_value, occurred_at) VALUES ('EOD_ENTRY', ?, 'PLAIN_LOG_SUBMITTED', ?, ?, NOW() - interval '1 minute')", entryId + 1, emp, plain);
        // an internal fingerprint row is not an audit line
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, after_value, occurred_at) VALUES ('EOD_ENTRY', ?, 'REJECTED_CONTENT_FINGERPRINT', ?, 'x', NOW())", entryId, pm);

        var mine = new StatusReportAuditDtos.Filters(p, null, null, null, null, "EOD");
        var rows = audit.page(mine, false, 0, 50);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> "EOD".equals(r.reportType()) && r.periodDate() != null && r.projectId() != null && r.projectId() == p));
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, "APPROVE", null, null, null, "EOD")));
        assertEquals(1, audit.count(new StatusReportAuditDtos.Filters(p, "CLARIFICATION", null, null, null, "EOD")));
        assertEquals(0, audit.count(new StatusReportAuditDtos.Filters(p, null, null, null, null, "STATUS_REPORT")));

        var all = audit.page(new StatusReportAuditDtos.Filters(null, null, null, null, null, "EOD"), false, 0, 500);
        var plainRows = all.stream().filter(r -> r.rawAction().equals("PLAIN_LOG_SUBMITTED")).toList();
        assertTrue(plainRows.stream().anyMatch(r -> r.action().equals("RESUBMIT")));
        assertTrue(plainRows.stream().anyMatch(r -> r.action().equals("SUBMIT")));
        assertTrue(plainRows.stream().allMatch(r -> r.projectId() == null && r.projectName() == null));
        assertTrue(all.stream().noneMatch(r -> r.rawAction().equals("REJECTED_CONTENT_FINGERPRINT")));
    }
}
