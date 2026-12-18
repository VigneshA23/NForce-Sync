package com.nforceone.sync.eod;

import com.nforceone.sync.approval2.EodProjectApproval;
import com.nforceone.sync.approval2.EodProjectApprovalRepository;
import com.nforceone.sync.auth.AuditLog;
import com.nforceone.sync.auth.AuditLogRepository;
import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** SYNC-923 (EOD flow): a rejected EOD must be changed before it is submitted again. */
class EodRejectedResubmitTest {

    EodProjectApprovalRepository pieces = mock(EodProjectApprovalRepository.class);
    AuditLogRepository audit = mock(AuditLogRepository.class);
    EodLogLineRepository logLines = mock(EodLogLineRepository.class);
    EodService service = new EodService(null, null, null, null, null, null, null, null, null, null,
            null, null, pieces, null, null, null, audit, logLines, mock(BenchModePolicy.class));

    static EodEntry entry(String description, String hours) {
        EodEntry e = new EodEntry();
        e.setId(7L);
        e.setDayType(EodEntry.DayType.WORKING_DAY);
        Project p = new Project();
        p.setId(3L);
        EodTask t = new EodTask();
        t.setProject(p);
        t.setDescription(description);
        t.setHours(new BigDecimal(hours));
        t.setTaskStatus(EodTask.TaskStatus.COMPLETED);
        e.getTasks().add(t);
        return e;
    }

    String fp(EodEntry e) { return EodContent.fingerprint(e, List.of()); }

    void rejectedWith(String fingerprint) {
        EodProjectApproval piece = new EodProjectApproval();
        piece.setStatus(EodProjectApproval.Status.REJECTED);
        when(pieces.findByEodEntryId(7L)).thenReturn(List.of(piece));
        AuditLog log = new AuditLog();      // stored as JSON: the column is jsonb
        log.setAfterValue(fingerprint == null ? null : EodContent.toAudit(fingerprint));
        when(audit.findTopByEntityTypeAndEntityIdAndActionOrderByOccurredAtDescIdDesc(eq(EodContent.AUDIT_ENTITY), eq(7L), eq(EodContent.AUDIT_ACTION)))
                .thenReturn(Optional.ofNullable(fingerprint == null ? null : log));
    }

    void check(EodEntry e) { ReflectionTestUtils.invokeMethod(service, "requireChangedSinceRejection", e); }

    @Test
    void anUnchangedRejectedEntryIsRefusedWithTheMessage() {
        rejectedWith(fp(entry("Built the form", "4")));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> check(entry("Built the form", "4")));
        assertEquals(409, ex.getStatusCode().value());
        assertEquals(EodContent.MESSAGE, ex.getReason());
    }

    @Test
    void anyEditLetsItThrough() {
        rejectedWith(fp(entry("Built the form", "4")));
        check(entry("Built the form and tests", "4"));
        check(entry("Built the form", "4.5"));
    }

    @Test
    void whitespaceAndTrailingZerosAreNotAChange() {
        rejectedWith(fp(entry("Built the form", "4")));
        assertThrows(ResponseStatusException.class, () -> check(entry("  Built the form ", "4.00")));
    }

    @Test
    void anEntryThatWasNotRejectedIsNeverChecked() {
        when(pieces.findByEodEntryId(7L)).thenReturn(List.of());
        check(entry("Built the form", "4"));
    }

    @Test
    void anEntryRejectedBeforeFingerprintsExistedStillResubmits() {
        rejectedWith(null);
        check(entry("Built the form", "4"));
    }

    @Test
    void whatIsStoredIsValidJsonThatRoundTripsEvenWhenTheDatabaseRespacesIt() {
        String f = fp(entry("a", "4"));
        String stored = EodContent.toAudit(f);
        assertEquals(f, EodContent.fromAudit(stored));
        assertEquals(f, EodContent.fromAudit(stored.replace(":", " : ")));     // jsonb normalises spacing
        assertEquals(null, EodContent.fromAudit(f));                          // a bare string is not what we store
    }

    @Test
    void theFingerprintSeesEveryEditableField() {
        String base = fp(entry("a", "4"));
        EodEntry other = entry("a", "4");
        other.setRemarks("x");
        assertNotEquals(base, fp(other));
        other = entry("a", "4");
        other.setNextDayPlan("x");
        assertNotEquals(base, fp(other));
        other = entry("a", "4");
        other.setDayType(EodEntry.DayType.LEAVE);
        assertNotEquals(base, fp(other));
        assertEquals(base, fp(entry("a", "4")));
    }
}
