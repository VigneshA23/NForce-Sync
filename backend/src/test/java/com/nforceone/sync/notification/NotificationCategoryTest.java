package com.nforceone.sync.notification;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NotificationCategoryTest {

    @Test
    void mapsKnownTypes() {
        assertEquals(NotificationCategory.EOD_STATUS, NotificationCategory.of("EOD_SUBMITTED"));
        assertEquals(NotificationCategory.APPROVALS, NotificationCategory.of("STATUS_REPORT_APPROVED"));
        assertEquals(NotificationCategory.APPROVALS, NotificationCategory.of("STATUS_REPORT_SENT_BACK"));
        assertEquals(NotificationCategory.PROJECT_STATUS, NotificationCategory.of("STATUS_REPORT_SUBMITTED"));
        assertEquals(NotificationCategory.REMINDERS, NotificationCategory.of("EOD_REMINDER"));
        assertEquals(NotificationCategory.CLARIFICATIONS, NotificationCategory.of("BLOCKER_REPLY"));
    }

    @Test
    void unknownAndNullTypesFallToAccountSystem() {
        assertEquals(NotificationCategory.ACCOUNT_SYSTEM, NotificationCategory.of("ACCOUNT_CREATED"));
        assertEquals(NotificationCategory.ACCOUNT_SYSTEM, NotificationCategory.of("SOMETHING_NEW"));
        assertEquals(NotificationCategory.ACCOUNT_SYSTEM, NotificationCategory.of(null));
    }

    @Test
    void typesPartitionTheMappedSet() {
        int total = 0;
        for (NotificationCategory c : NotificationCategory.values()) {
            for (String t : c.types()) assertEquals(c, NotificationCategory.of(t));
            total += c.types().size();
        }
        assertEquals(NotificationCategory.allMappedTypes().size(), total);
        assertTrue(NotificationCategory.ACCOUNT_SYSTEM.types().isEmpty());
    }

    @Test
    void parseIsForgiving() {
        assertEquals(NotificationCategory.EOD_STATUS, NotificationCategory.parse("eod-status").orElseThrow());
        assertEquals(NotificationCategory.APPROVALS, NotificationCategory.parse(" Approvals ").orElseThrow());
        assertTrue(NotificationCategory.parse("nope").isEmpty());
        assertTrue(NotificationCategory.parse("").isEmpty());
    }
}
