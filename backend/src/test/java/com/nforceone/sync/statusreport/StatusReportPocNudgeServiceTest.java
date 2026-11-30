package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.notification.NotificationService;
import com.nforceone.sync.statusreport.dto.MissingPocProjectDto;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * "Remind PMs": who is reminded, when a project counts as already reminded, the exact notice, and what happens when the reminder
 * table (proposed V120) is not there. JDBC and the notification service are mocks; the real SQL, the race between two admins and
 * the rollback are the database-backed tests'.
 */
class StatusReportPocNudgeServiceTest {

    static final String INSERT = "INSERT INTO status_report_poc_nudge";

    StatusReportPocAdminService coverage = mock(StatusReportPocAdminService.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    NotificationService notifications = mock(NotificationService.class);
    AppUserRepository users = mock(AppUserRepository.class);
    StatusReportPocNudgeService service = new StatusReportPocNudgeService(coverage, jdbc, notifications, users);

    StatusReportPocNudgeServiceTest() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);          // the V120 table exists
    }

    static MissingPocProjectDto row(long id, String code, String name, Long pmId) {
        return new MissingPocProjectDto(id, code, name, "ACTIVE", pmId, pmId == null ? null : "PM " + pmId, "NO_POC", null);
    }

    AppUser pm(long id, AppUser.Role role, AppUser.Status status) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setRole(role);
        u.setStatus(status);
        when(users.findById(id)).thenReturn(Optional.of(u));
        return u;
    }

    void insertReturns(long projectId, long pmId, int rows) {
        when(jdbc.update(startsWith(INSERT), eq(projectId), eq(pmId))).thenReturn(rows);
    }

    // ------------------------------------------------------------------------------ the notice

    @Test
    void eachListedProjectsPmGetsOneReminderWithTheExactTitleMessageAndSettingsLink() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 20L), row(2, "ONEHR", "OneHR", 21L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        pm(21, AppUser.Role.PM, AppUser.Status.ACTIVE);
        insertReturns(1, 20, 1);
        insertReturns(2, 21, 1);

        StatusReportPocNudgeService.NudgeResult result = service.remindPms();

        assertEquals(new StatusReportPocNudgeService.NudgeResult(2, 0, 0), result);
        verify(notifications).send(20L, "STATUS_REPORT_POC_NUDGE", "Assign a Status Report POC",
                "Please assign a Status Report POC for ARENA – Nforce Arena.", "/projects/1/settings");
        verify(notifications).send(21L, "STATUS_REPORT_POC_NUDGE", "Assign a Status Report POC",
                "Please assign a Status Report POC for ONEHR – OneHR.", "/projects/2/settings");
    }

    @Test
    void theLinkIsOnlyForARecipientWithTheProjectManagerRole() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 30L)));
        pm(30, AppUser.Role.ADMIN, AppUser.Status.ACTIVE);                       // pm_id is an Admin on some projects
        insertReturns(1, 30, 1);
        service.remindPms();
        verify(notifications).send(eq(30L), eq("STATUS_REPORT_POC_NUDGE"), anyString(), anyString(), eq(null));
    }

    @Test
    void theNoticeNeverMentionsAMenuOrEnforcement() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 20L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        insertReturns(1, 20, 1);
        service.remindPms();
        var message = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications).send(anyLong(), anyString(), anyString(), message.capture(), any());
        for (String banned : List.of("menu", "sidebar", "enforce", "access", "permission", "daily", "filed", "block")) {
            assertFalse(message.getValue().toLowerCase(Locale.ROOT).contains(banned), banned);
        }
        assertTrue(StatusReportPocNudgeService.TYPE.length() <= 50 && StatusReportPocNudgeService.TITLE.length() <= 200);
    }

    private static long anyLong() {
        return org.mockito.ArgumentMatchers.anyLong();
    }

    // ------------------------------------------------------------------------------ "already reminded" and the order of things

    @Test
    void theRowIsRecordedBeforeTheNoticeIsSent_andANoticeGoesOutOnlyWhenARowWasInserted() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 20L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        insertReturns(1, 20, 1);

        service.remindPms();

        InOrder order = inOrder(jdbc, notifications);
        order.verify(jdbc).update(startsWith(INSERT), eq(1L), eq(20L));
        order.verify(notifications).send(eq(20L), anyString(), anyString(), anyString(), any());
    }

    @Test
    void aProjectWhoseRowAlreadyExistsIsSkippedAsAlreadyReminded_noNotice() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 20L), row(2, "ONEHR", "OneHR", 21L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        pm(21, AppUser.Role.PM, AppUser.Status.ACTIVE);
        insertReturns(1, 20, 0);                                                // ON CONFLICT DO NOTHING: already there
        insertReturns(2, 21, 1);

        assertEquals(new StatusReportPocNudgeService.NudgeResult(1, 1, 0), service.remindPms());
        verify(notifications, never()).send(eq(20L), anyString(), anyString(), anyString(), any());
    }

    @Test
    void pressingItAgainSendsNothingNew() {
        when(coverage.missing()).thenReturn(List.of(row(1, "ARENA", "Nforce Arena", 20L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        when(jdbc.update(startsWith(INSERT), eq(1L), eq(20L))).thenReturn(1, 0);   // first press inserts, second conflicts

        assertEquals(new StatusReportPocNudgeService.NudgeResult(1, 0, 0), service.remindPms());
        assertEquals(new StatusReportPocNudgeService.NudgeResult(0, 1, 0), service.remindPms());
        verify(notifications, org.mockito.Mockito.times(1)).send(anyLong(), anyString(), anyString(), anyString(), any());
    }

    // ------------------------------------------------------------------------------ who is skipped

    @Test
    void anInactiveSoftDeletedOrMissingPmIsSkippedAndGetsNoRowAndNoNotice() {
        AppUser inactive = pm(20, AppUser.Role.PM, AppUser.Status.INACTIVE);
        AppUser deleted = pm(21, AppUser.Role.PM, AppUser.Status.ACTIVE);
        deleted.setDeletedAt(OffsetDateTime.now());
        when(users.findById(22L)).thenReturn(Optional.empty());
        when(coverage.missing()).thenReturn(List.of(
                row(1, "A", "A", inactive.getId()), row(2, "B", "B", deleted.getId()), row(3, "C", "C", 22L), row(4, "D", "D", null)));

        assertEquals(new StatusReportPocNudgeService.NudgeResult(0, 0, 4), service.remindPms());

        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(notifications);
    }

    @Test
    void theResultCountsSentAndBothKindsOfSkip() {
        when(coverage.missing()).thenReturn(List.of(row(1, "A", "A", 20L), row(2, "B", "B", 21L), row(3, "C", "C", 22L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        pm(21, AppUser.Role.PM, AppUser.Status.ACTIVE);
        pm(22, AppUser.Role.PM, AppUser.Status.INACTIVE);
        insertReturns(1, 20, 1);
        insertReturns(2, 21, 0);
        assertEquals(new StatusReportPocNudgeService.NudgeResult(1, 1, 1), service.remindPms());
    }

    @Test
    void noListedProjectsMeansNothingToDo() {
        when(coverage.missing()).thenReturn(List.of());
        assertEquals(new StatusReportPocNudgeService.NudgeResult(0, 0, 0), service.remindPms());
        verifyNoInteractions(notifications);
    }

    // ------------------------------------------------------------------------------ when V120 is not there

    @Test
    void withoutTheReminderTableItIs503WithAClearMessageAndNothingElseHappens() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);

        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> service.remindPms());

        assertEquals(503, e.getStatusCode().value());
        assertTrue(e.getReason().contains("V120"), e.getReason());
        assertTrue(e.getReason().contains("Nothing was sent"), e.getReason());
        verifyNoInteractions(coverage);
        verifyNoInteractions(notifications);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void aSqlErrorWhileCheckingOrInsertingIsTheSame503_neverARawSqlError() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class)))
                .thenThrow(new DataAccessResourceFailureException("connection lost"));
        assertEquals(503, assertThrows(ResponseStatusException.class, () -> service.remindPms()).getStatusCode().value());

        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        when(coverage.missing()).thenReturn(List.of(row(1, "A", "A", 20L)));
        pm(20, AppUser.Role.PM, AppUser.Status.ACTIVE);
        when(jdbc.update(startsWith(INSERT), eq(1L), eq(20L)))
                .thenThrow(new BadSqlGrammarException("insert", INSERT, new java.sql.SQLException("relation does not exist", "42P01")));
        assertEquals(503, assertThrows(ResponseStatusException.class, () -> service.remindPms()).getStatusCode().value());
        verifyNoInteractions(notifications);
    }

    @Test
    void theTableIsReachedByJdbcOnly_noEntityIsInvolved() throws Exception {
        for (var field : StatusReportPocNudgeService.class.getDeclaredFields()) {
            assertFalse(field.getType().getSimpleName().endsWith("Repository") && !field.getType().equals(AppUserRepository.class),
                    "no repository for the nudge table: " + field.getType());
        }
        assertEquals("status_report_poc_nudge", StatusReportPocNudgeService.TABLE);
    }

    // ------------------------------------------------------------------------------ one transaction

    @Test
    void theRowAndTheNoticeShareOneTransaction() throws Exception {
        var method = StatusReportPocNudgeService.class.getMethod("remindPms");
        Transactional tx = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);
        assertNotNull(tx, "remindPms must be @Transactional: the row and the notification commit or roll back together");
        assertFalse(tx.readOnly());
        assertEquals(org.springframework.transaction.annotation.Propagation.REQUIRED, tx.propagation());
    }
}
