package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No database: a recording JdbcTemplate captures the SQL and the arguments each tile runs, so what is pinned here is the CONTRACT the
 * page relies on: a tile's count and the list it opens use the SAME predicate and the SAME arguments (so their numbers cannot drift),
 * drafts and superseded reports can never be reached, and "submitted today" compares {@code submitted_at} with absolute instants. The
 * same facts are checked against real rows in StatusReportDbTest (which needs a database).
 */
class AdminStatusReportRepositorySqlTest {

    /** Records the last statement; returns nothing. */
    static final class Recording extends JdbcTemplate {
        String sql;
        List<Object> args = new ArrayList<>();

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            record(sql, args);
            return List.of();
        }

        @Override
        public void query(String sql, RowCallbackHandler rch, Object... args) {
            record(sql, args);
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            record(sql, args);
            return requiredType == Integer.class ? requiredType.cast(0) : null;
        }

        private void record(String s, Object[] a) {
            this.sql = s;
            this.args = new ArrayList<>(List.of(a));
        }
    }

    static final BusinessDayBounds TODAY = BusinessDayBounds.of(LocalDate.of(2026, 11, 26), ZoneId.of("Asia/Kolkata"));

    Recording jdbc = new Recording();
    AdminStatusReportRepository repo = new AdminStatusReportRepository(jdbc);

    /** The predicate part of a statement: from WHERE to (not including) GROUP BY / ORDER BY. */
    private static String predicate(String sql) {
        String p = sql.substring(sql.indexOf(" WHERE "));
        for (String end : new String[]{" GROUP BY", " ORDER BY"}) if (p.contains(end)) p = p.substring(0, p.indexOf(end));
        return p;
    }

    private static final String LIVE = "r.report_type = 'DAILY' AND r.superseded_at IS NULL AND r.state IN ('SUBMITTED', 'APPROVED', 'SENT_BACK')";

    private static Filters page(String from, String to, String q) {
        return new Filters(10L, 7L, 4L, 3L, null, from, to, q);
    }

    @Test
    void submittedTodayCountAndTheListItOpensShareTheSamePredicateAndArguments() {
        Filters opened = page(null, null, "alpha").forSubmittedToday(TODAY);             // what the tile counts
        repo.countSubmittedToday("DAILY", opened);
        String countPredicate = predicate(jdbc.sql);
        List<Object> countArgs = jdbc.args;

        repo.list("DAILY", opened, 100);
        assertEquals(countPredicate, predicate(jdbc.sql));
        assertEquals(countArgs, jdbc.args);

        // the page still holds a date range when the tile is clicked (a stale client): the list IGNORES it, exactly as the tile does
        repo.list("DAILY", page("2026-11-01", "2026-11-25", "alpha").forSubmittedToday(TODAY).withToday(TODAY), 100);   // from / to are dropped by forSubmittedToday
        assertEquals(countPredicate, predicate(jdbc.sql));
        Filters withRange = new Filters(10L, 7L, 4L, 3L, null, "2026-11-01", "2026-11-25", "alpha", true, TODAY.start(), TODAY.end());
        repo.list("DAILY", withRange, 100);
        assertEquals(countPredicate, predicate(jdbc.sql), "from / to must not reach the SQL while 'submitted today' is on");
        assertEquals(countArgs, jdbc.args);
        assertFalse(jdbc.sql.contains("period_date >="));
    }

    @Test
    void submittedTodayComparesTheTimestampWithAbsoluteInstantsAndNeverUsesTheDatabaseZone() {
        repo.countSubmittedToday("DAILY", page(null, null, null).forSubmittedToday(TODAY));
        assertTrue(jdbc.sql.contains("r.submitted_at >= ? AND r.submitted_at < ?"));
        assertFalse(jdbc.sql.toLowerCase().contains("::date"), "casting submitted_at to a date would use the session time zone");
        assertFalse(jdbc.sql.toLowerCase().contains("current_date"));
        assertFalse(jdbc.sql.toLowerCase().contains("now()"));
        OffsetDateTime start = (OffsetDateTime) jdbc.args.get(jdbc.args.size() - 2);
        OffsetDateTime end = (OffsetDateTime) jdbc.args.get(jdbc.args.size() - 1);
        assertEquals(Instant.parse("2026-11-25T18:30:00Z"), start.toInstant());        // 00:00 IST on the 26th
        assertEquals(Instant.parse("2026-11-26T18:30:00Z"), end.toInstant());          // 00:00 IST on the 27th
        assertEquals(ZoneOffset.UTC, start.getOffset());
    }

    @Test
    void withoutBoundsSubmittedTodayMatchesNothingRatherThanEverything() {
        repo.list("DAILY", new Filters(null, null, null, null, null, null, null, null, true, null, null), 10);
        assertTrue(jdbc.sql.contains(" AND FALSE"));
    }

    @Test
    void pendingApprovedAndRejectedCountsUseTheListsOwnPredicateMinusTheStateItself() {
        Filters f = page("2026-11-01", "2026-11-25", "alpha");
        repo.counts("DAILY", f);
        String countPredicate = predicate(jdbc.sql);
        List<Object> countArgs = jdbc.args;
        assertTrue(jdbc.sql.contains("GROUP BY 1"));   // by the bucket expression: the same one the list rows and the state filter use
        assertTrue(jdbc.sql.contains(AdminStatusReportRepository.BUCKET));

        for (String shown : new String[]{"PENDING", "PENDING_TL", "PENDING_PM", "ESCALATED", "APPROVED", "REJECTED"}) {
            repo.list("DAILY", new Filters(10L, 7L, 4L, 3L, shown, "2026-11-01", "2026-11-25", "alpha"), 100);
            // the state is a fixed predicate in the SQL (never a request value), added on top of the very same filters the counts use
            String statePredicate = " AND " + AdminStatusReportRepository.statePredicate(shown);
            assertTrue(predicate(jdbc.sql).contains(statePredicate), shown + ": the state is a fixed predicate in the SQL");
            assertEquals(countPredicate, predicate(jdbc.sql).replace(statePredicate, ""), shown + ": same predicate apart from the state");
            assertEquals(countArgs, jdbc.args, shown + ": same arguments, none for the state");
        }
        // the date range is the report's own day, as in the chips
        assertTrue(countPredicate.contains("r.period_date >= ?") && countPredicate.contains("r.period_date <= ?"));
    }

    @Test
    void everyQueryStartsFromLiveNonDraftDailyReportsSoADraftOrASupersededReportCanNeverBeCounted() {
        repo.countSubmittedToday("DAILY", page(null, null, null).forSubmittedToday(TODAY));
        assertTrue(jdbc.sql.contains(LIVE), jdbc.sql);
        repo.counts("DAILY", page(null, null, null));
        assertTrue(jdbc.sql.contains(LIVE), jdbc.sql);
        repo.list("DAILY", page(null, null, null), 10);
        assertTrue(jdbc.sql.contains(LIVE), jdbc.sql);
        repo.projectIdsWithFiledDailyOn(LocalDate.of(2026, 11, 26));
        assertTrue(jdbc.sql.contains(LIVE), jdbc.sql);
        assertTrue(jdbc.sql.contains("r.period_date = ?"));
        assertEquals(List.of(LocalDate.of(2026, 11, 26)), jdbc.args);
        assertFalse(jdbc.sql.contains("'DRAFT'"));
    }

    @Test
    void missingCandidatesHonourProjectPocTlAndPmButIgnoreTextSearchAndAreNeverReportRows() {
        repo.missingCandidates(page("2026-11-01", "2026-11-25", "alpha"));
        assertTrue(jdbc.sql.contains("p.id = ?") && jdbc.sql.contains("p.status_report_poc_id = ?") && jdbc.sql.contains("p.lead_id = ?") && jdbc.sql.contains("p.pm_id = ?"));
        assertEquals(List.of(10L, 7L, 4L, 3L), jdbc.args);                              // no date range, no search text
        assertFalse(jdbc.sql.toUpperCase().contains("LIKE"));
        assertFalse(jdbc.sql.contains("status_report r"), "a missing report has no row: candidates come from projects");
        assertTrue(jdbc.sql.contains("p.status_report_poc_id IS NOT NULL"));
    }
}
