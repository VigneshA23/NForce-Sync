package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.StatusReportStore.VersionRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SYNC-923: a rejected report cannot go back for approval with the content that was rejected. */
class RejectedContentTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static DailyReportBody body(String summary, String scope) {
        return new DailyReportBody(7L, "3", "2026-11-23", "2026-12-04", "2026-11-25", "Poc One", "Lead One", "On track",
                summary, scope, "dev", "qa", null, null, null, List.of("next"), null);
    }

    private InMemoryStatusReportStore storeWithRejected(DailyReportBody rejected) throws Exception {
        InMemoryStatusReportStore store = new InMemoryStatusReportStore();
        store.versionRows.put(1L, List.of(new VersionRecord(1, "Daily - P - 25-11-2026", MAPPER.writeValueAsString(rejected),
                Instant.EPOCH, Instant.EPOCH, 5L, "Lead One", "Please add detail")));
        return store;
    }

    @Test
    void theSameContentAsTheRejectedVersionIsUnchanged() throws Exception {
        InMemoryStatusReportStore store = storeWithRejected(body("Did the thing", "Scope A"));
        assertTrue(RejectedContent.unchangedSinceRejection(store, 1L, body("Did the thing", "Scope A")));
    }

    @Test
    void cosmeticWhitespaceIsNotAChange() throws Exception {
        InMemoryStatusReportStore store = storeWithRejected(body("Did the thing", "Scope A"));
        assertTrue(RejectedContent.unchangedSinceRejection(store, 1L, body("  Did   the thing ", "Scope A")));
    }

    @Test
    void anyEditedFieldIsAChange() throws Exception {
        InMemoryStatusReportStore store = storeWithRejected(body("Did the thing", "Scope A"));
        assertFalse(RejectedContent.unchangedSinceRejection(store, 1L, body("Did the thing, and more", "Scope A")));
        assertFalse(RejectedContent.unchangedSinceRejection(store, 1L, body("Did the thing", "Scope B")));
    }

    @Test
    void theLatestRejectionIsTheOneComparedWith() throws Exception {
        InMemoryStatusReportStore store = storeWithRejected(body("First attempt", "Scope A"));
        store.versionRows.put(1L, List.of(store.versionRows.get(1L).get(0),
                new VersionRecord(2, "t", MAPPER.writeValueAsString(body("Second attempt", "Scope A")), Instant.EPOCH, Instant.EPOCH, 5L, "Lead One", "again")));
        assertFalse(RejectedContent.unchangedSinceRejection(store, 1L, body("First attempt", "Scope A")));
        assertTrue(RejectedContent.unchangedSinceRejection(store, 1L, body("Second attempt", "Scope A")));
    }

    @Test
    void withNoKeptVersionNothingIsBlocked() {
        assertFalse(RejectedContent.unchangedSinceRejection(new InMemoryStatusReportStore(), 1L, body("x", "y")));
    }
}
