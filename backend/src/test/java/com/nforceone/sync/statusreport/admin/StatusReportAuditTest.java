package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Entry;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Filters;
import com.nforceone.sync.statusreport.admin.StatusReportAuditDtos.Summary;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Status Report Audit page's server side, without a database: who may call it, that it can only read, and the paging / filter rules. */
class StatusReportAuditTest {

    StatusReportAuditRepository repo = mock(StatusReportAuditRepository.class);
    StatusReportStore store = mock(StatusReportStore.class);
    StatusReportAuditService service = new StatusReportAuditService(repo, store);

    static Entry entry(String id, String action) {
        return new Entry(id, Instant.parse("2026-12-07T14:13:00Z"), action, "SUBMIT", 4L, "Alpha Platform", 21L, "DAILY",
                java.time.LocalDate.of(2026, 12, 7), java.time.LocalDate.of(2026, 12, 7), 9L, "Olu Poc", "Employee", "Daily report");
    }

    @Test
    void onlyAdminAndSuperAdminMayCallIt() {
        PreAuthorize guard = StatusReportAuditController.class.getAnnotation(PreAuthorize.class);
        assertThat(guard).isNotNull();
        assertThat(guard.value()).isEqualTo("hasAnyRole('ADMIN','SUPERADMIN')");
    }

    @Test
    void theApiCanOnlyReadSoAnEntryCannotBeEditedOrRemoved() {
        for (Method m : StatusReportAuditController.class.getDeclaredMethods()) {
            assertThat(m.isAnnotationPresent(PostMapping.class) || m.isAnnotationPresent(PutMapping.class)
                    || m.isAnnotationPresent(PatchMapping.class) || m.isAnnotationPresent(DeleteMapping.class)).as(m.getName()).isFalse();
            assertThat(m.isAnnotationPresent(GetMapping.class)).as(m.getName()).isTrue();
        }
    }

    @Test
    void theSchemaIsCheckedFirstSoAMissingTableIsTheUsual503NotAnSqlError() {
        when(repo.count(any())).thenReturn(0);
        service.list(null, 0, 8, true);
        verify(store).requireSchema();
        service.summary(null);
        verify(store, org.mockito.Mockito.times(2)).requireSchema();
    }

    @Test
    void anUnknownActionOrAReversedDateRangeIsA400AndNothingIsQueried() {
        assertThatThrownBy(() -> service.list(new Filters(null, "DROP TABLE", null, null, null), 0, 8, true))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        Instant a = Instant.parse("2026-12-01T00:00:00Z");
        Instant b = Instant.parse("2026-12-07T00:00:00Z");
        assertThatThrownBy(() -> service.summary(new Filters(null, null, null, b, a)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(repo, never()).count(any());
        verify(repo, never()).summary(any());
    }

    @Test
    void everyDocumentedActionIsAcceptedAsAFilter() {
        when(repo.count(any())).thenReturn(0);
        for (String action : StatusReportAuditDtos.ACTIONS) service.list(new Filters(null, action, null, null, null), 0, 8, true);
        assertThat(StatusReportAuditDtos.ACTIONS).containsExactly("POC_ASSIGNED", "CREATE", "CLONE", "SUBMIT", "RESUBMIT", "APPROVE", "REJECT", "ESCALATE", "WITHDRAW", "CLARIFICATION", "OTHER");
    }

    @Test
    void theTypeFilterAcceptsStatusReportAndEodAndRefusesAnythingElse() {   // SYNC-931
        when(repo.count(any())).thenReturn(0);
        for (String type : StatusReportAuditDtos.TYPES) service.list(new Filters(null, null, null, null, null, type), 0, 8, true);
        assertThat(StatusReportAuditDtos.TYPES).containsExactly("STATUS_REPORT", "EOD");
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.list(new Filters(null, null, null, null, null, "BLOCKER"), 0, 8, true));
    }

    @Test
    void pagingIsClampedAndTheTotalsAddUp() {
        when(repo.count(any())).thenReturn(19);
        when(repo.page(any(), anyBoolean(), anyInt(), anyInt())).thenReturn(List.of(entry("E1", "SUBMIT")));
        var p = service.list(null, 2, 8, true);
        assertThat(p.totalElements()).isEqualTo(19);
        assertThat(p.totalPages()).isEqualTo(3);
        assertThat(p.number()).isEqualTo(2);
        assertThat(p.size()).isEqualTo(8);
        verify(repo).page(any(), org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq(16), org.mockito.ArgumentMatchers.eq(8));

        service.list(null, -5, 100000, false);   // a silly page / size is pulled back into range
        verify(repo).page(any(), org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(StatusReportAuditService.MAX_PAGE_SIZE));
    }

    @Test
    void noEntriesMeansNoPageQueryAndNoPages() {
        when(repo.count(any())).thenReturn(0);
        var p = service.list(null, 0, 8, true);
        assertThat(p.content()).isEmpty();
        assertThat(p.totalPages()).isZero();
        verify(repo, never()).page(any(), anyBoolean(), anyInt(), anyInt());
    }

    @Test
    void theSummaryIsPassedThroughUnchanged() {
        Summary s = new Summary(13, 1, 1, 1, 4, 1, 2, 1, 1, 1);
        when(repo.summary(any())).thenReturn(s);
        assertThat(service.summary(null)).isEqualTo(s);
        assertThat(s.total()).isEqualTo(s.pocAssigned() + s.created() + s.cloned() + s.submitted() + s.withdrawn() + s.approved() + s.rejected() + s.escalated() + s.other());
    }
}
