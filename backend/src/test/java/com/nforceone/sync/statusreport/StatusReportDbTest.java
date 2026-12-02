package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.daily.DailyReportBody;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar;
import com.nforceone.sync.statusreport.daily.DailyReportContent;
import com.nforceone.sync.statusreport.daily.JdbcStatusReportStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Database-backed tests for V121 (the native Status Report tables) and {@link JdbcStatusReportStore}. WRITTEN, NOT RUN by Claude:
 * they need a LOCAL database whose name ends in _test. With POC_IT_DB_URL unset every test is SKIPPED (visibly); set to anything
 * but a localhost *_test database the run is REFUSED (see {@link PocItDatabase}). The schema is a throwaway one built by Flyway
 * from db/migration plus db-proposed V120 and V121 (V121 added AFTER V119 and V120), dropped at the end.
 *
 * <p>Plain JDBC on purpose: it tests exactly the SQL and the constraints, with fixtures inserted the same way StatusReportPocDbTest does.
 * Nothing here touches any other database.
 */
@EnabledIfEnvironmentVariable(named = PocItDatabase.ENV_URL, matches = ".+",
        disabledReason = "SKIPPED: POC_IT_DB_URL is not set. Create a LOCAL database whose name ends in _test and set POC_IT_DB_URL, POC_IT_DB_USER and POC_IT_DB_PASSWORD.")
class StatusReportDbTest {

    static PocItDatabase db;
    static JdbcTemplate jdbc;
    static JdbcStatusReportStore store;
    static final AtomicInteger SEQ = new AtomicInteger(5000);

    @BeforeAll
    static void build() {
        db = PocItDatabase.prepare();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(db.jdbcUrl(), db.user(), db.password()));
        store = new JdbcStatusReportStore(jdbc);
    }

    @AfterAll
    static void drop() {
        if (db != null) db.close();
    }

    /* ------------------------------------------------------------------------------------------------ fixtures */

    long user(String role) {
        int n = SEQ.incrementAndGet();
        return jdbc.queryForObject("INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at) "
                        + "VALUES (?, ?, 'x', ?, 'ACTIVE', ?, NOW()) RETURNING id", Long.class,
                "SR " + n, "sr" + n + "@example.test", role, String.format("NF-%08d", 91000000 + n));
    }

    long project(long pmId) {
        int n = SEQ.incrementAndGet();
        long type = jdbc.queryForObject("SELECT id FROM project_type WHERE requires_client = FALSE ORDER BY id LIMIT 1", Long.class);
        return jdbc.queryForObject("INSERT INTO project (code, name, project_type_id, status, pm_id, start_date, created_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', ?, DATE '2026-11-01', NOW()) RETURNING id", Long.class, "SR-" + n, "SR project " + n, type, pmId);
    }

    static DailyReportBody body(long projectId, String date, String summary) {
        return new DailyReportBody(projectId, "3", "2026-11-02", "2026-11-27", date, "Prep", "Rev", "Green", summary, "Scope", "Dev " + summary, "QA " + summary,
                List.of(new DailyReportBody.TestRow("Login", "10", "8", "6", "1", "1", "ok"), new DailyReportBody.TestRow("Cart", "5", "5", "5", "0", "0", "fine")),
                new DailyReportBody.Defects("2", "1", "3", "1", "c"),
                List.of(new DailyReportBody.BlockerRow("Env", "Ops", "2026-11-20", "Open", "n")), List.of("one", "two"), null);
    }

    long insert(long project, long owner, String date, String summary) {
        DailyReportBody b = body(project, date, summary);
        return store.insert(project, owner, DailyReportContent.title("P", date), b, DailyReportContent.hash(b));
    }

    int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /* ----------------------------------------------------------------------------------------------- migration */

    @Test
    void v121IsAppliedAfterV119AndV120AndTheStoreSeesTheSchema() {
        List<String> versions = jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE version IN ('119', '120', '121') ORDER BY installed_rank", String.class);
        assertEquals(List.of("119", "120", "121"), versions);
        store.requireSchema(); // no 503
    }

    /* -------------------------------------------------------------------------------------------- round trip */

    @Test
    void aReportRoundTripsWithItsRowsAndKeepsItsOriginalOwner() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, owner, "2026-11-23", "round trip");
        var r = store.find(id).orElseThrow();
        assertEquals("DRAFT", r.state());
        assertEquals(owner, r.ownerId());
        assertEquals(LocalDate.of(2026, 11, 23), r.periodDate());
        assertEquals(2, r.body().tests().size());
        assertEquals("Cart", r.body().tests().get(1).module());
        assertEquals("1", r.body().defects().critHigh());
        assertEquals("Env", r.body().blockers().get(0).blocker());
        assertEquals(List.of("one", "two"), r.body().plan());
        assertEquals("3", r.body().sprint());
        assertEquals("Green", r.body().status());
    }

    @Test
    void aDraftWithNoDateYetIsAllowedAndTwoOfThemDoNotCollide() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        DailyReportBody nodate = body(p, null, "x");
        store.insert(p, owner, "Daily - P", nodate, null);
        store.insert(p, owner, "Daily - P", nodate, null); // the unique index ignores a NULL period_date
        assertEquals(2, count("SELECT count(*) FROM status_report WHERE project_id = ? AND period_date IS NULL", p));
    }

    /* ---------------------------------------------------------------------------- one live report per day */

    @Test
    void aSecondLiveReportForTheSameProjectAndDayIsRejectedByTheIndex() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        insert(p, owner, "2026-11-23", "first");
        assertThrows(DuplicateKeyException.class, () -> insert(p, owner, "2026-11-23", "second"));
        long otherProject = project(user("PM"));
        insert(otherProject, owner, "2026-11-23", "other project, same day: fine");
    }

    @Test
    void twoConcurrentCreatesForTheSameDayLeaveExactlyOne() throws Exception {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results = List.of(
                    pool.submit(() -> { try { insert(p, owner, "2026-11-24", "racer one"); return true; } catch (DuplicateKeyException e) { return false; } }),
                    pool.submit(() -> { try { insert(p, owner, "2026-11-24", "racer two"); return true; } catch (DuplicateKeyException e) { return false; } }));
            int wins = 0;
            for (Future<Boolean> f : results) if (f.get()) wins++;
            assertEquals(1, wins);
            assertEquals(1, count("SELECT count(*) FROM status_report WHERE project_id = ? AND period_date = DATE '2026-11-24'", p));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void supersedingAnOrphanFreesTheDayAndKeepsTheOldReportWithItsOwner() {
        long oldPoc = user("EMPLOYEE"), newPoc = user("EMPLOYEE"), p = project(user("PM"));
        long orphan = insert(p, oldPoc, "2026-11-23", "orphan");
        jdbc.update("UPDATE status_report SET state = 'SENT_BACK' WHERE id = ?", orphan);
        store.supersede(orphan);
        long fresh = insert(p, newPoc, "2026-11-23", "fresh"); // allowed now
        assertEquals(fresh, store.liveHolder(p, LocalDate.of(2026, 11, 23), null).orElseThrow().id());
        assertEquals(oldPoc, store.find(orphan).orElseThrow().ownerId());
        assertTrue(store.find(orphan).orElseThrow().superseded());
        // a SUBMITTED report is never superseded
        long done = insert(p, oldPoc, "2026-11-24", "done");
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED' WHERE id = ?", done);
        store.supersede(done);
        assertFalse(store.find(done).orElseThrow().superseded());
    }

    /* ----------------------------------------------------------------------------------------------- CHECKs */

    @Test
    void theMinimalChecksHold() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, owner, "2026-11-23", "checks");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report SET state = 'WITHDRAWN' WHERE id = ?", id));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report SET defects_raised = -1 WHERE id = ?", id));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report SET defects_open = 1, defects_crit_high = 2 WHERE id = ?", id));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report SET state = 'SUBMITTED', period_date = NULL WHERE id = ?", id));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report_test_row SET executed = 99 WHERE report_id = ? AND row_no = 0", id)); // > planned
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report_test_row SET passed = 9, failed = 9 WHERE report_id = ? AND row_no = 0", id)); // > executed
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("UPDATE status_report_test_row SET planned = -1 WHERE report_id = ? AND row_no = 0", id));
        // a half-filled draft is fine: the full required-field list is the service's job, not the database's
        jdbc.update("INSERT INTO status_report (project_id, owner_id) VALUES (?, ?)", p, owner);
    }

    /* ------------------------------------------------------------------------------------------------ guards */

    @Test
    void updateSubmitAndDeleteAreGuardedByStateAndVersion() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, owner, "2026-11-23", "guards");
        DailyReportBody changed = body(p, "2026-11-23", "changed");
        assertFalse(store.update(id, 7, "t", changed, "h"));                    // stale version
        assertTrue(store.update(id, 0, "t", changed, DailyReportContent.hash(changed)));
        assertEquals(1, store.find(id).orElseThrow().version());
        assertEquals("changed", store.find(id).orElseThrow().body().summary());
        assertFalse(store.markSubmitted(id, 0, null));                          // old version
        assertTrue(store.markSubmitted(id, 1, null));
        assertEquals("SUBMITTED", store.find(id).orElseThrow().state());
        assertFalse(store.update(id, 2, "t", changed, "h"));                    // locked
        assertFalse(store.delete(id));                                          // only Draft / Sent back
        jdbc.update("UPDATE status_report SET state = 'SENT_BACK' WHERE id = ?", id);
        assertTrue(store.delete(id));
        assertEquals(0, count("SELECT count(*) FROM status_report_test_row WHERE report_id = ?", id)); // children cascade
    }

    @Test
    void anEventOutlivesADeletedDraftAndTheOwnerCannotBeRemoved() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, owner, "2026-11-23", "events");
        store.addEvent(p, id, owner, "CREATE", null, "2026-11-23");
        assertTrue(store.delete(id));
        assertEquals(1, count("SELECT count(*) FROM status_report_event WHERE project_id = ? AND report_id IS NULL AND action = 'CREATE'", p));
        long id2 = insert(p, owner, "2026-11-24", "owner kept");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("DELETE FROM app_user WHERE id = ?", owner)); // RESTRICT: users are soft-deleted
        assertEquals(owner, store.find(id2).orElseThrow().ownerId());
    }

    @Test
    void replacingTheProjectsPocLeavesEveryReportUntouched() {
        long oldPoc = user("EMPLOYEE"), newPoc = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, oldPoc, "2026-11-23", "pending");
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED' WHERE id = ?", id);
        jdbc.update("UPDATE project SET status_report_poc_id = ? WHERE id = ?", oldPoc, p);
        jdbc.update("UPDATE project SET status_report_poc_id = ? WHERE id = ?", newPoc, p); // a POC change
        var r = store.find(id).orElseThrow();
        assertEquals(oldPoc, r.ownerId());
        assertEquals("SUBMITTED", r.state());
        assertEquals(0, r.version());
    }

    /* ----------------------------------------------------------------------------------------------- reads */

    @Test
    void identicalContentComparesOnlyLiveSubmittedOrApprovedReportsOfTheSameProject() {
        long owner = user("EMPLOYEE"), p = project(user("PM")), other = project(user("PM"));
        long a = insert(p, owner, "2026-11-23", "same");
        long b = insert(p, owner, "2026-11-24", "same");
        String hash = DailyReportContent.hash(body(p, "2026-11-23", "same"));
        assertTrue(store.sameContent(p, hash, b).isEmpty());                    // a is a Draft: not compared
        jdbc.update("UPDATE status_report SET state = 'SENT_BACK' WHERE id = ?", a);
        assertTrue(store.sameContent(p, hash, b).isEmpty());                    // Sent back: not compared
        jdbc.update("UPDATE status_report SET state = 'APPROVED' WHERE id = ?", a);
        assertEquals(a, store.sameContent(p, hash, b).orElseThrow().id());      // Approved: compared
        assertTrue(store.sameContent(p, hash, a).isEmpty());                    // never itself
        assertTrue(store.sameContent(other, hash, b).isEmpty());                // another project
        jdbc.update("UPDATE status_report SET superseded_at = NOW() WHERE id = ?", a);
        assertTrue(store.sameContent(p, hash, b).isEmpty());                    // superseded: out of play
    }

    @Test
    void liveStatesCountsListAndExcusesAreScopedAndSearchable() {
        long ownerA = user("EMPLOYEE"), ownerB = user("EMPLOYEE"), p = project(user("PM")), foreign = project(user("PM"));
        long d1 = insert(p, ownerA, "2026-11-23", "a1");
        insert(p, ownerA, "2026-11-24", "a2");
        jdbc.update("UPDATE status_report SET state = 'APPROVED' WHERE id = ?", d1);
        insert(p, ownerB, "2026-11-25", "b1");
        insert(foreign, ownerB, "2026-11-23", "foreign");

        Map<LocalDate, DailyReportCalendar.Filed> states = store.liveStates(p, LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 26));
        assertEquals(3, states.size());
        assertEquals("APPROVED", states.get(LocalDate.of(2026, 11, 23)).state());
        assertEquals(ownerB, states.get(LocalDate.of(2026, 11, 25)).ownerId());

        Map<String, Integer> counts = store.counts(ownerA, null);
        assertEquals(1, counts.get("DRAFT"));
        assertEquals(1, counts.get("APPROVED"));
        assertEquals(0, counts.get("SENT_BACK"));
        assertEquals(1, store.counts(ownerA, p).get("APPROVED"));

        // own reports only, or own plus the projects the caller is POC of
        assertEquals(2, store.list(ownerA, Set.of(), null, null).size());
        assertEquals(3, store.list(ownerA, Set.of(p), null, null).size());
        assertTrue(store.list(ownerA, Set.of(p), null, null).stream().noneMatch(r -> r.projectId() == foreign));
        assertEquals(1, store.list(ownerA, Set.of(p), p, "2026-11-24").size());
        assertEquals(0, store.list(ownerA, Set.of(p), null, "100%").size());    // % and _ are literal in the search
        assertEquals(0, store.list(ownerA, Set.of(p), null, "a_b").size());

        long admin = user("ADMIN");
        jdbc.update("INSERT INTO status_report_excuse (project_id, excused_date, reason, excused_by) VALUES (?, DATE '2026-11-23', 'On Hold', ?)", p, admin);
        assertEquals(Set.of(LocalDate.of(2026, 11, 23)), store.excusedDates(p, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 26)));
        assertEquals(Set.of(), store.excusedDates(p, LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 26)));
        assertEquals(Set.of(), store.excusedDates(foreign, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 26)));
    }

    @Test
    void anExcuseNeedsAReasonAndIsUniquePerProjectAndDay() {
        long admin = user("ADMIN"), p = project(user("PM"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO status_report_excuse (project_id, excused_date, reason, excused_by) VALUES (?, DATE '2026-11-23', '   ', ?)", p, admin));
        jdbc.update("INSERT INTO status_report_excuse (project_id, excused_date, reason, excused_by) VALUES (?, DATE '2026-11-23', 'On Hold', ?)", p, admin);
        assertThrows(DuplicateKeyException.class,
                () -> jdbc.update("INSERT INTO status_report_excuse (project_id, excused_date, reason, excused_by) VALUES (?, DATE '2026-11-23', 'again', ?)", p, admin));
    }
}
