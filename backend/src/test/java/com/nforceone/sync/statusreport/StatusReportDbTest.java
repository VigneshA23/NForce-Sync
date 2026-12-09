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
import java.time.OffsetDateTime;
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

    /**
     * Every table this class, JdbcStatusReportStore and AdminStatusReportRepository read or write (FROM / JOIN / INTO / UPDATE /
     * DELETE FROM). None of them is created by an excluded migration (V92, V93, V94, V95, V107 create only the ai_* tables).
     */
    static final String[] TOUCHED_TABLES = {"app_user", "project", "project_type", "status_report", "status_report_test_row",
            "status_report_blocker", "status_report_plan_item", "status_report_event", "status_report_excuse", "flyway_schema_history"};

    @BeforeAll
    static void build() {
        db = PocItDatabase.prepare();
        db.requireTables(TOUCHED_TABLES); // a table missing from the throwaway schema stops the run before any test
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
        long id = jdbc.queryForObject("INSERT INTO project (code, name, project_type_id, status, pm_id, start_date, created_at) "
                + "VALUES (?, ?, ?, 'ACTIVE', ?, DATE '2026-11-01', NOW()) RETURNING id", Long.class, "SR-" + n, "SR project " + n, type, pmId);
        // SYNC-755: a daily report cannot be submitted until the PM has planned a sprint; the bodies below file under sprint 3
        jdbc.update("INSERT INTO project_sprint (project_id, sprint_number, start_date, end_date) VALUES (?, 3, DATE '2026-11-02', DATE '2026-11-27')", id);
        return id;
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

    /* ------------------------------------------------------------------------------- V122: weekly beside daily */

    /** A WEEKLY row written straight through SQL (the weekly submission flow is Phase B and does not exist yet). */
    long weekly(long project, long owner, String state, String monday, String hash) {
        return jdbc.queryForObject("INSERT INTO status_report (project_id, owner_id, report_type, state, period_start, period_date, title, content_hash, submitted_at) "
                + "VALUES (?, ?, 'WEEKLY', ?, ?::date, ?::date + 4, 'Weekly', ?, CASE WHEN ? = 'DRAFT' THEN NULL ELSE NOW() END) RETURNING id",
                Long.class, project, owner, state, monday, monday, hash, state);
    }

    @Test
    void v122IsAppliedAndEveryExistingAndNewDailyRowCarriesItsPeriodStart() {
        assertEquals(1, count("SELECT count(*) FROM flyway_schema_history WHERE version = '122' AND success"));
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long id = insert(p, owner, "2026-11-23", "ps");
        assertEquals(LocalDate.of(2026, 11, 23), jdbc.queryForObject("SELECT period_start FROM status_report WHERE id = ?", LocalDate.class, id));
        store.update(id, 0, "t", body(p, "2026-11-24", "ps2"), "h");
        assertEquals(LocalDate.of(2026, 11, 24), jdbc.queryForObject("SELECT period_start FROM status_report WHERE id = ?", LocalDate.class, id)); // update keeps it in step
        assertEquals(0, count("SELECT count(*) FROM status_report WHERE period_date IS NOT NULL AND period_start IS NULL"));
    }

    @Test
    void aWeeklyAndADailyReportMayShareTheFridayButTwoLiveWeeklyReportsOfOneWeekMayNot() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        insert(p, owner, "2026-11-27", "friday daily");                 // Friday of the week below
        weekly(p, owner, "DRAFT", "2026-11-23", null);                  // same period_date (Fri 27th), different type: allowed
        assertThrows(DuplicateKeyException.class, () -> weekly(p, owner, "DRAFT", "2026-11-23", null));
        weekly(p, owner, "DRAFT", "2026-11-30", null);                  // the next week is free
        jdbc.update("UPDATE status_report SET superseded_at = NOW() WHERE project_id = ? AND report_type = 'WEEKLY' AND period_start = DATE '2026-11-23'", p);
        weekly(p, owner, "DRAFT", "2026-11-23", null);                  // a superseded week frees the slot
    }

    @Test
    void theWeeklyShapeAndTypeRulesHoldInTheDatabase() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(      // not a known type
                "INSERT INTO status_report (project_id, owner_id, report_type) VALUES (?, ?, 'MONTHLY')", p, owner));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(      // weekly must end on a Friday
                "INSERT INTO status_report (project_id, owner_id, report_type, period_start, period_date) VALUES (?, ?, 'WEEKLY', DATE '2026-11-24', DATE '2026-11-28')", p, owner));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(      // ...and start on the Monday four days before
                "INSERT INTO status_report (project_id, owner_id, report_type, period_start, period_date) VALUES (?, ?, 'WEEKLY', DATE '2026-11-24', DATE '2026-11-27')", p, owner));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(      // a daily period is one day
                "INSERT INTO status_report (project_id, owner_id, report_type, period_start, period_date) VALUES (?, ?, 'DAILY', DATE '2026-11-23', DATE '2026-11-24')", p, owner));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(      // a submitted report needs its period_start
                "INSERT INTO status_report (project_id, owner_id, state, period_date) VALUES (?, ?, 'SUBMITTED', DATE '2026-11-24')", p, owner));
    }

    @Test
    void weeklyRowsNeverLeakIntoTheDailyCalendarTheDuplicateContentCheckOrTheDailyLists() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long daily = insert(p, owner, "2026-11-24", "same");
        String hash = DailyReportContent.hash(body(p, "2026-11-24", "same"));
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED' WHERE id = ?", daily);
        long wk = weekly(p, owner, "APPROVED", "2026-11-23", hash);     // same project, same content hash, Approved

        // calendar: the week's Friday must show no filed daily report, and the holder lookup must not find the weekly row
        assertTrue(store.liveStates(p, LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29)).keySet().stream().noneMatch(d -> d.equals(LocalDate.of(2026, 11, 27))));
        assertEquals(1, store.liveStates(p, LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29)).size());
        assertTrue(store.liveHolder(p, LocalDate.of(2026, 11, 27), null).isEmpty());
        assertEquals(daily, store.liveHolder(p, LocalDate.of(2026, 11, 24), null).orElseThrow().id());

        // duplicate-content: the Approved weekly row with the identical hash must not be reported as "same as"
        assertTrue(store.sameContent(p, hash, daily + 1_000_000L).stream().noneMatch(s -> s.id() == wk));
        long other = insert(p, owner, "2026-11-25", "same");
        assertEquals(daily, store.sameContent(p, hash, other).orElseThrow().id());

        // daily list, counts and the PM review queue
        assertTrue(store.list(owner, Set.of(), null, null).stream().noneMatch(r -> r.id() == wk));
        assertEquals(0, store.counts(owner, p).get("APPROVED"));
        assertTrue(store.reviewQueue(null, null, p, null).stream().noneMatch(r -> r.id() == wk));
    }

    /** A weekly body: only the Monday and a summary, as the decided validator needs. */
    static DailyReportBody weekBody(long projectId, String monday, String summary) {
        return new DailyReportBody(projectId, null, null, null, monday, null, null, null, summary, null, null, null, null, null, null, null, null);
    }

    @Test
    void theWeeklyStoreMethodsRoundTripWriteMondayAndFridayAndNeverTouchADailyRow() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long daily = insert(p, owner, "2026-11-27", "daily on the Friday");                       // same period_date as the week's Friday
        long wk = store.insertWeekly(p, owner, "Weekly - P", weekBody(p, "2026-11-23", "w1"), DailyReportContent.hash(weekBody(p, "2026-11-23", "w1")));

        var r = store.find(wk).orElseThrow();
        assertEquals("WEEKLY", r.reportType());
        assertEquals(LocalDate.of(2026, 11, 27), r.periodDate());                                // Friday
        assertEquals("2026-11-23", r.body().date());                                             // the body carries the Monday
        assertEquals(LocalDate.of(2026, 11, 23), jdbc.queryForObject("SELECT period_start FROM status_report WHERE id = ?", LocalDate.class, wk));
        assertEquals("DAILY", store.find(daily).orElseThrow().reportType());

        // the weekly twins see only weekly rows, the daily methods only daily ones
        assertEquals(wk, store.weeklyHolder(p, LocalDate.of(2026, 11, 23), null).orElseThrow().id());
        assertTrue(store.weeklyHolder(p, LocalDate.of(2026, 11, 23), wk).isEmpty());
        assertEquals(Set.of(LocalDate.of(2026, 11, 23)), store.weeklyStates(p, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 31)).keySet());
        assertEquals(daily, store.liveHolder(p, LocalDate.of(2026, 11, 27), null).orElseThrow().id());
        assertEquals(1, store.weeklyList(owner, Set.of(), null, null).size());
        assertEquals(1, store.list(owner, Set.of(), null, null).size());
        assertEquals(1, store.weeklyCounts(owner, p).get("DRAFT"));

        // an update is guarded by type: a Daily id cannot be saved as weekly and a weekly id cannot be saved as daily
        assertFalse(store.updateWeekly(daily, 0, "t", weekBody(p, "2026-11-23", "x"), "h"));
        assertFalse(store.update(wk, 0, "t", body(p, "2026-11-27", "x"), "h"));
        assertTrue(store.updateWeekly(wk, 0, "Weekly - P", weekBody(p, "2026-11-30", "moved"), "h2"));
        var moved = store.find(wk).orElseThrow();
        assertEquals(LocalDate.of(2026, 12, 4), moved.periodDate());                             // Friday of the new week
        assertEquals("2026-11-30", moved.body().date());

        // one live weekly report per project and week
        assertThrows(DuplicateKeyException.class, () -> store.insertWeekly(p, owner, "dup", weekBody(p, "2026-11-30", "again"), "h3"));
    }

    @Test
    void theReviewQueueIsPerTypeAndAWeeklySameContentCheckNeverMatchesADailyReport() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long d = insert(p, owner, "2026-11-24", "same");
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED', submitted_at = NOW() WHERE id = ?", d);
        String hash = DailyReportContent.hash(weekBody(p, "2026-11-23", "same"));
        long w = store.insertWeekly(p, owner, "Weekly - P", weekBody(p, "2026-11-23", "same"), hash);
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED', submitted_at = NOW() WHERE id = ?", w);

        assertEquals(List.of(d), store.reviewQueue("DAILY", null, null, p, null).stream().map(x -> x.id()).toList());
        assertEquals(List.of(w), store.reviewQueue("WEEKLY", null, null, p, null).stream().map(x -> x.id()).toList());
        assertEquals(List.of(d), store.reviewQueue(null, null, p, null).stream().map(x -> x.id()).toList());   // the old 4-argument form is daily
        assertTrue(store.weeklySameContent(p, hash, w + 1_000_000L).stream().anyMatch(s -> s.id() == w));
        assertTrue(store.sameContent(p, hash, d + 1_000_000L).stream().noneMatch(s -> s.id() == w));            // a weekly row is never a daily duplicate
        assertThrows(IllegalArgumentException.class, () -> store.reviewQueue("MONTHLY", null, null, p, null));
    }

    @Test
    void theAdminQueriesKeepTheTwoTypesApartAndNeverShowADraft() {
        long owner = user("EMPLOYEE"), p = project(user("PM"));
        long d1 = insert(p, owner, "2026-11-24", "a");
        jdbc.update("UPDATE status_report SET state = 'SUBMITTED', submitted_at = NOW() WHERE id = ?", d1);
        insert(p, owner, "2026-11-25", "draft stays out");
        long w1 = weekly(p, owner, "SUBMITTED", "2026-11-23", null);
        weekly(p, owner, "DRAFT", "2026-11-30", null);

        var repo = new com.nforceone.sync.statusreport.admin.AdminStatusReportRepository(jdbc);
        var onlyThisProject = new com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters(p, null, null, null, null, null, null, null);
        var daily = repo.list("DAILY", onlyThisProject, 100);
        var weeklyRows = repo.list("WEEKLY", onlyThisProject, 100);
        assertEquals(List.of(d1), daily.stream().map(r -> r.id()).toList());
        assertEquals(List.of(w1), weeklyRows.stream().map(r -> r.id()).toList());
        assertEquals(LocalDate.of(2026, 11, 23), weeklyRows.get(0).periodStart());
        assertEquals(LocalDate.of(2026, 11, 27), weeklyRows.get(0).periodDate());
        assertEquals(1, repo.counts("WEEKLY", onlyThisProject).get("PENDING"));
        assertEquals(1, repo.counts("DAILY", onlyThisProject).get("PENDING"));
        assertTrue(repo.byIds("DAILY", List.of(w1)).isEmpty());          // a weekly id is not found through the daily tab
        assertEquals(1, repo.byIds("WEEKLY", List.of(w1)).size());
        assertEquals(1, repo.options("WEEKLY").projects().stream().filter(o -> o.id() == p).count());
    }

    /**
     * The Daily "Status summary" tiles against real rows (needs the database; skipped without it). One report of each kind, a draft and a
     * superseded report that must never count, and submission instants around midnight IST. The boundary must hold in ANY database
     * session time zone, so the counts are repeated with the session set to three very different zones.
     */
    @Test
    void theStatusSummaryCountsAreExactAndSubmittedTodayIsTheBusinessDayInAnySessionTimeZone() {
        long owner = user("EMPLOYEE"), pm = user("PM"), p = project(pm), p2 = project(pm);
        long pending = insert(p, owner, "2026-11-23", "pending");
        long approved = insert(p, owner, "2026-11-24", "approved");
        long rejected = insert(p, owner, "2026-11-25", "rejected");
        long draft = insert(p, owner, "2026-11-26", "draft stays out");
        long superseded = insert(p, owner, "2026-11-27", "superseded stays out");
        long other = insert(p2, owner, "2026-11-26", "another project, sent back for today");
        String update = "UPDATE status_report SET state = ?, submitted_at = ? WHERE id = ?";
        // today is Thursday 26 Nov IST = [2026-11-25T18:30Z, 2026-11-26T18:30Z)
        jdbc.update(update, "SUBMITTED", OffsetDateTime.parse("2026-11-26T18:29:00Z"), pending);     // 23:59 IST on the 26th: today
        jdbc.update(update, "APPROVED", OffsetDateTime.parse("2026-11-26T18:31:00Z"), approved);     // 00:01 IST on the 27th: NOT today
        jdbc.update(update, "SENT_BACK", OffsetDateTime.parse("2026-11-25T20:00:00Z"), rejected);    // 01:30 IST on the 26th: today
        jdbc.update(update, "SENT_BACK", OffsetDateTime.parse("2026-11-26T05:00:00Z"), other);       // today, other project
        jdbc.update(update, "SUBMITTED", OffsetDateTime.parse("2026-11-26T10:00:00Z"), superseded);
        jdbc.update("UPDATE status_report SET superseded_at = NOW() WHERE id = ?", superseded);

        var bounds = com.nforceone.sync.statusreport.admin.BusinessDayBounds.of(LocalDate.of(2026, 11, 26), java.time.ZoneId.of("Asia/Kolkata"));
        for (String zone : List.of("UTC", "America/Los_Angeles", "Pacific/Auckland")) {
            org.springframework.jdbc.datasource.SingleConnectionDataSource ds =
                    new org.springframework.jdbc.datasource.SingleConnectionDataSource(db.jdbcUrl(), db.user(), db.password(), true);
            try {
                JdbcTemplate session = new JdbcTemplate(ds);
                session.execute("SET TIME ZONE '" + zone + "'");
                var repo = new com.nforceone.sync.statusreport.admin.AdminStatusReportRepository(session);
                var all = new com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters(null, null, null, null, null, null, null, null);
                var forP = new com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters(p, null, null, null, null, null, null, null);

                // Submitted today (all projects): pending 23:59, rejected 01:30 and the other project's = 3; approved at 00:01 IST the next day is out
                assertEquals(3, repo.countSubmittedToday("DAILY", all.forSubmittedToday(bounds)), zone);
                assertEquals(2, repo.countSubmittedToday("DAILY", forP.forSubmittedToday(bounds)), zone);          // honours the project filter
                assertEquals(List.of(pending, rejected).stream().sorted().toList(),
                        repo.list("DAILY", forP.forSubmittedToday(bounds), 100).stream().map(r -> r.id()).sorted().toList(), zone);
                // the tile equals the list it opens, for the all-projects and the one-project case
                assertEquals(3, repo.list("DAILY", all.forSubmittedToday(bounds), 100).size(), zone);
                assertEquals(2, repo.list("DAILY", forP.forSubmittedToday(bounds), 100).size(), zone);
                // a date range on the opened list is ignored, as on the tile
                var ranged = new com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters(p, null, null, null, null, "2026-11-01", "2026-11-02", null, true, bounds.start(), bounds.end());
                assertEquals(2, repo.list("DAILY", ranged, 100).size(), zone);

                // Pending / Approved / Rejected: one each for project p; the draft and the superseded report are in none of them
                var counts = repo.counts("DAILY", forP);
                assertEquals(1, counts.get("PENDING"), zone);
                assertEquals(1, counts.get("APPROVED"), zone);
                assertEquals(1, counts.get("REJECTED"), zone);
                for (String state : List.of("PENDING", "APPROVED", "REJECTED")) {
                    var f = new com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters(p, null, null, null, state, null, null, null);
                    assertEquals(counts.get(state), repo.list("DAILY", f, 100).size(), zone + " " + state);
                }
                var ids = repo.list("DAILY", forP, 100).stream().map(r -> r.id()).toList();
                assertFalse(ids.contains(draft), zone);
                assertFalse(ids.contains(superseded), zone);

                // Missing today: p has only a DRAFT for the 26th (not filed); p2 has a SENT_BACK one (filed)
                var filed = repo.projectIdsWithFiledDailyOn(LocalDate.of(2026, 11, 26));
                assertFalse(filed.contains(p), zone);
                assertTrue(filed.contains(p2), zone);
            } finally {
                ds.destroy();
            }
        }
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
