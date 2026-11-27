package com.nforceone.sync.statusreport;

/**
 * Why a Status Report POC changed — written into the audit entry's after_value. One shared enum for every writer:
 * MANUAL is the Project Manager's own change; the rest are the automatic clears (Story 3) so the audit trail says which
 * rule fired.
 */
public enum PocChangeReason {
    MANUAL,
    ALLOCATION_REMOVED,
    ALLOCATION_ENDED,
    USER_DEACTIVATED,
    USER_DELETED,
    PROJECT_CLOSED,
    NOT_ALLOCATED
}
