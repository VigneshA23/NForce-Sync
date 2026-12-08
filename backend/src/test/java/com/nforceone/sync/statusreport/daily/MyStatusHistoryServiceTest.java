package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.views.MyStatusHistoryService;
import com.nforceone.sync.statusreport.views.MyStatusHistoryService.Filters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The POC history's access rules (own reports, projects where the caller is POC now). The SQL itself needs the database; these pin who gets in. */
class MyStatusHistoryServiceTest {

    StatusReportWorld w = new StatusReportWorld().withPocA();
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    MyStatusHistoryService service = new MyStatusHistoryService(w.users, w.store, jdbc);

    private static void assertStatus(int status, Executable e) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, e);
        assertEquals(status, ex.getStatusCode().value(), ex.getMessage());
    }

    @SuppressWarnings("unchecked")
    private void pocOf(long... projectIds) {
        List<MyStatusHistoryService.Option> opts = java.util.Arrays.stream(projectIds).mapToObj(id -> new MyStatusHistoryService.Option(id, "P" + id)).toList();
        when(jdbc.query(org.mockito.ArgumentMatchers.startsWith("SELECT p.id, p.name FROM project p WHERE p.status_report_poc_id"), any(RowMapper.class), any(Object[].class))).thenReturn(opts);
    }

    @Test
    void someoneWhoIsPocOfNothingIsRefused() {
        pocOf();
        assertStatus(403, () -> service.list(w.b.getEmail(), new Filters(null, null, null, null)));
    }

    @Test
    void aProjectTheyAreNotPocOfIs403() {
        pocOf(10L);
        assertStatus(403, () -> service.list(w.a.getEmail(), new Filters(20L, null, null, null)));
    }

    @Test
    void anUnknownOrInactiveCallerIsRefused() {
        pocOf(10L);
        assertStatus(403, () -> service.list("nobody@example.test", new Filters(null, null, null, null)));
    }

    @Test
    void badFiltersAre422() {
        pocOf(10L);
        assertStatus(422, () -> service.list(w.a.getEmail(), new Filters(null, "SUBMITTED", null, null)));   // the page's words are PENDING / REJECTED...
        assertStatus(422, () -> service.list(w.a.getEmail(), new Filters(null, null, "24-11-2026", null)));
        assertStatus(422, () -> service.list(w.a.getEmail(), new Filters(null, null, "2026-11-30", "2026-11-01")));
    }
}
