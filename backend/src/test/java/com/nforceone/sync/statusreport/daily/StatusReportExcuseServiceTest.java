package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Board;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ExcuseRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Admin / Super Admin excuses: who, what is accepted, what it unblocks, and the audit rows. */
class StatusReportExcuseServiceTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    private static String code(Executable e) {
        return ((StatusReportRejection) assertThrows(StatusReportRejection.class, e)).getCode();
    }

    /** The first rule code of a 409 rules rejection (getCode() is "RULES"). */
    private static String ruleCode(Executable e) {
        StatusReportRejection r = (StatusReportRejection) assertThrows(StatusReportRejection.class, e);
        assertEquals("RULES", r.getCode());
        return ((DailyReportRules.RuleIssue) r.getRules().get(0)).code();
    }

    private static ExcuseRequest req(long project, String date, String reason) {
        return new ExcuseRequest(project, date, reason);
    }

    private String day(Board b, int d) {
        return b.projects().get(0).days().stream().filter(x -> x.date().equals(LocalDate.of(2026, 11, d))).findFirst().orElseThrow().status();
    }

    @Test
    void onlyAnActiveAdminOrSuperAdminMayExcuseUnexcuseOrList() {
        for (AppUser no : new AppUser[]{w.pm1, w.lead1, w.a, w.b, w.pm2}) {
            assertStatus(403, () -> w.excuses.excuse(no.getEmail(), req(10, "2026-11-23", "On Hold")));
            assertStatus(403, () -> w.excuses.unexcuse(no.getEmail(), 10, "2026-11-23"));
            assertStatus(403, () -> w.excuses.list(no.getEmail(), 10, null, null));
        }
        w.admin.setStatus(AppUser.Status.INACTIVE);
        assertStatus(403, () -> w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "x")));
        w.admin.setStatus(AppUser.Status.ACTIVE);
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "On Hold"));
        w.excuses.excuse(w.superAdmin.getEmail(), req(10, "2026-11-24", "On Hold"));
        assertEquals(2, w.store.excuseRows.size());
    }

    @Test
    void aReasonIsRequiredAndBoundedAndTheDateMustBeRealPastOrTodayAndInsideTheWindow() {
        String a = w.admin.getEmail();
        for (String bad : new String[]{null, "", "   "}) assertEquals("REASON_REQUIRED", code(() -> w.excuses.excuse(a, req(10, "2026-11-23", bad))));
        assertEquals("REASON_TOO_LONG", code(() -> w.excuses.excuse(a, req(10, "2026-11-23", "x".repeat(501)))));
        assertEquals("REASON_INVALID", code(() -> w.excuses.excuse(a, req(10, "2026-11-23", "ba\u0000d")))); // (a NUL at either end is trimmed away, never stored)
        assertEquals("INVALID_DATE", code(() -> w.excuses.excuse(a, req(10, "2026-02-30", "r"))));
        assertEquals("INVALID_DATE", code(() -> w.excuses.excuse(a, req(10, null, "r"))));
        assertEquals("FUTURE_DATE", code(() -> w.excuses.excuse(a, req(10, "2026-11-27", "r"))));
        assertEquals("OUTSIDE_WINDOW", code(() -> w.excuses.excuse(a, req(10, "2026-11-20", "r")))); // P1 owes nothing before 23 Nov
        assertEquals("PROJECT_REQUIRED", code(() -> w.excuses.excuse(a, new ExcuseRequest(null, "2026-11-23", "r"))));
        assertStatus(404, () -> w.excuses.excuse(a, req(999, "2026-11-23", "r")));
        assertEquals(0, w.store.excuseRows.size());
        w.excuses.excuse(a, req(10, "2026-11-26", "today is allowed")); // not the future
        assertEquals("ALREADY_EXCUSED", code(() -> w.excuses.excuse(a, req(10, "2026-11-26", "again"))));
        assertEquals(409, ((StatusReportRejection) assertThrows(StatusReportRejection.class, () -> w.excuses.excuse(a, req(10, "2026-11-26", "again")))).getStatusCode().value());
    }

    @Test
    void anExcuseWritesAnAuditEventAndSoDoesTakingItBack() {
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "  On Hold for a week  "));
        assertTrue(w.store.events.contains("EXCUSE:10:null:" + w.admin.getId() + ":admin_override:2026-11-23: On Hold for a week"));
        assertEquals("On Hold for a week", w.excuses.list(w.admin.getEmail(), 10, null, null).get(0).reason());
        w.excuses.unexcuse(w.superAdmin.getEmail(), 10, "2026-11-23");
        assertTrue(w.store.events.contains("UNEXCUSE:10:null:" + w.superAdmin.getId() + ":admin_override:2026-11-23 (was: On Hold for a week)"));
        assertStatus(404, () -> w.excuses.unexcuse(w.admin.getEmail(), 10, "2026-11-23")); // nothing left to take back
        assertEquals(List.of(), w.excuses.list(w.admin.getEmail(), 10, null, null));
    }

    @Test
    void anExcusedDayShowsAsExcusedStopsBlockingAndBlocksAgainWhenTakenBack() {
        // 23 Nov is missing: the 24th cannot be filed
        assertEquals("missed_days", ruleCode(() -> w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24"))));
        assertEquals("missed", day(w.service.board(w.a.getEmail(), null), 23));

        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "Project was On Hold"));
        Board board = w.service.board(w.a.getEmail(), null);
        assertEquals("excused", day(board, 23));
        assertEquals(2, board.projects().get(0).missing().size()); // 24 and 25 are still owed
        assertEquals(LocalDate.of(2026, 11, 24), board.projects().get(0).nextRequired());
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-24")).id(); // now allowed
        w.service.submit(w.a.getEmail(), id);
        assertEquals("SUBMITTED", w.store.recs.get(id).state);

        w.excuses.unexcuse(w.admin.getEmail(), 10, "2026-11-23");
        assertEquals("missed", day(w.service.board(w.a.getEmail(), null), 23));
        assertEquals("missed_days", ruleCode(() -> w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-25"))));
    }

    @Test
    void anOnHoldGapIsClearedByExcusingItsDays() {
        w.p1.setStatus(Project.Status.ON_HOLD); // nobody can file while On Hold
        assertStatus(403, () -> w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-23")));
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "On Hold"));
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-24", "On Hold"));
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-25", "On Hold"));
        w.p1.setStatus(Project.Status.ACTIVE);
        long id = w.service.create(w.a.getEmail(), DailyFixtures.valid(10L, "2026-11-26")).id(); // today needs nothing before it
        assertTrue(id > 0);
    }

    @Test
    void theExcuseDateRulesUseTheBusinessDayAt0030Ist() {
        StatusReportWorld after = new StatusReportWorld(Instant.parse("2026-11-25T19:00:00Z")); // 00:30 IST on the 26th
        assertEquals(LocalDate.of(2026, 11, 26), after.excuses.excuse(after.admin.getEmail(), req(40, "2026-11-26", "today")).date());
        StatusReportWorld before = new StatusReportWorld(Instant.parse("2026-11-25T18:29:00Z")); // 23:59 IST on the 25th
        assertEquals("FUTURE_DATE", code(() -> before.excuses.excuse(before.admin.getEmail(), req(40, "2026-11-26", "tomorrow"))));
    }

    @Test
    void theObligationStartIsTheLaterOfProjectStartAndCutoverAndTodayWithNeither() {
        // unset cutover + a project start: the start (23 Nov)
        assertEquals("OUTSIDE_WINDOW", code(() -> w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-22", "r"))));
        w.excuses.excuse(w.admin.getEmail(), req(10, "2026-11-23", "r"));
        // a later cutover wins
        StatusReportWorld late = new StatusReportWorld();
        late.cutover = "2026-11-25";
        late.at(StatusReportWorld.TEN_THIRTY_IST_26_NOV);
        assertEquals("OUTSIDE_WINDOW", code(() -> late.excuses.excuse(late.admin.getEmail(), req(10, "2026-11-24", "r"))));
        late.excuses.excuse(late.admin.getEmail(), req(10, "2026-11-25", "r"));
        // an earlier cutover loses to the project start
        StatusReportWorld early = new StatusReportWorld();
        early.cutover = "2026-11-01";
        early.at(StatusReportWorld.TEN_THIRTY_IST_26_NOV);
        assertEquals("OUTSIDE_WINDOW", code(() -> early.excuses.excuse(early.admin.getEmail(), req(10, "2026-11-22", "r"))));
        // neither: today
        early.p1.setStartDate(null);
        early.cutover = "";
        early.at(StatusReportWorld.TEN_THIRTY_IST_26_NOV);
        assertEquals("OUTSIDE_WINDOW", code(() -> early.excuses.excuse(early.admin.getEmail(), req(10, "2026-11-25", "r"))));
        early.excuses.excuse(early.admin.getEmail(), req(10, "2026-11-26", "r"));
    }
}
