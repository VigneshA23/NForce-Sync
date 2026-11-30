-- V121 (PROPOSED, not applied): native Status Report, Phase 1 = the Daily Report, plus the admin "excuse" table.
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration. It needs the team's agreement before it is applied to the
-- shared database, and it must be applied BEFORE the backend that uses it. That backend reaches these tables through plain JDBC
-- only (no JPA entity), so a backend running without V121 breaks nothing else; the Status Report endpoints answer a clear 503.
--
-- Version check done when this was written: highest in backend/src/main/resources/db/migration = V119 (status_report_poc),
-- highest in backend/db-proposed = V120 (status_report_poc_nudge). Re-check both AND the database's own history first:
--   SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
--
-- Design notes
--  * The DB keeps only what protects the data (CHECKs: state values, counts >= 0, critical/high <= open, the two test-row rules,
--    period_date required once a report leaves DRAFT). The full required-field list lives in the service validator, so a draft
--    can be saved half-filled.
--  * One LIVE report per project per day: a partial unique index on (project_id, period_date) WHERE superseded_at IS NULL.
--    An orphaned Draft / Sent-back report (left by a previous POC) is SUPERSEDED, never deleted, when the current POC files that
--    day again: it keeps its original owner and stays readable.
--  * Reports keep their original owner (owner_id never changes; RESTRICT because users are soft-deleted, never hard-deleted).
--  * Dates are business-day DATEs chosen by the caller and checked in Java against BusinessClock. No CURRENT_DATE anywhere.
--  * On Hold periods: nobody can file while a project is not ACTIVE, so those days become gaps ("missed"). The excuse table
--    below is how an Admin or Super Admin clears them.

CREATE TABLE status_report (
    id                BIGSERIAL PRIMARY KEY,
    project_id        BIGINT      NOT NULL REFERENCES project (id)  ON DELETE RESTRICT,
    owner_id          BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    report_type       TEXT        NOT NULL DEFAULT 'DAILY',
    state             TEXT        NOT NULL DEFAULT 'DRAFT'
                      CONSTRAINT status_report_state_values CHECK (state IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'SENT_BACK')),
    period_date       DATE        NULL,
    title             TEXT        NULL,
    sprint_number     INTEGER     NULL,
    sprint_start      DATE        NULL,
    sprint_end        DATE        NULL,
    prepared_by       TEXT        NULL,
    reviewed_by_text  TEXT        NULL,
    day_status        TEXT        NULL,
    summary           TEXT        NULL,
    scope_text        TEXT        NULL,
    dev_summary       TEXT        NULL,
    qa_summary        TEXT        NULL,
    defects_raised    INTEGER     NULL CONSTRAINT status_report_defects_raised_nonneg    CHECK (defects_raised    >= 0),
    defects_closed    INTEGER     NULL CONSTRAINT status_report_defects_closed_nonneg    CHECK (defects_closed    >= 0),
    defects_open      INTEGER     NULL CONSTRAINT status_report_defects_open_nonneg      CHECK (defects_open      >= 0),
    defects_crit_high INTEGER     NULL CONSTRAINT status_report_defects_crit_high_nonneg CHECK (defects_crit_high >= 0),
    defects_comments  TEXT        NULL,
    content_hash      TEXT        NULL,
    submitted_at      TIMESTAMPTZ NULL,
    decided_at        TIMESTAMPTZ NULL,
    decided_by        BIGINT      NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    review_comment    TEXT        NULL,
    superseded_at     TIMESTAMPTZ NULL,
    version           INTEGER     NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT status_report_period_required CHECK (state = 'DRAFT' OR period_date IS NOT NULL),
    CONSTRAINT status_report_crit_high_le_open CHECK (defects_crit_high <= defects_open)
);

-- one live report per project per day (a NULL period_date, a draft with no date yet, is never in the index)
CREATE UNIQUE INDEX uq_status_report_live_day
    ON status_report (project_id, period_date)
    WHERE superseded_at IS NULL AND period_date IS NOT NULL;
CREATE INDEX idx_status_report_owner         ON status_report (owner_id, state, updated_at DESC);
CREATE INDEX idx_status_report_project_state ON status_report (project_id, state) WHERE superseded_at IS NULL;
CREATE INDEX idx_status_report_content       ON status_report (project_id, content_hash) WHERE content_hash IS NOT NULL;

CREATE TABLE status_report_test_row (
    report_id BIGINT  NOT NULL REFERENCES status_report (id) ON DELETE CASCADE,
    row_no    INTEGER NOT NULL,
    module    TEXT    NULL,
    planned   INTEGER NULL CONSTRAINT status_report_test_planned_nonneg  CHECK (planned  >= 0),
    executed  INTEGER NULL CONSTRAINT status_report_test_executed_nonneg CHECK (executed >= 0),
    passed    INTEGER NULL CONSTRAINT status_report_test_passed_nonneg   CHECK (passed   >= 0),
    failed    INTEGER NULL CONSTRAINT status_report_test_failed_nonneg   CHECK (failed   >= 0),
    blocked   INTEGER NULL CONSTRAINT status_report_test_blocked_nonneg  CHECK (blocked  >= 0),
    remarks   TEXT    NULL,
    PRIMARY KEY (report_id, row_no),
    CONSTRAINT status_report_test_executed_le_planned CHECK (executed <= planned),
    CONSTRAINT status_report_test_outcomes_le_executed CHECK (passed + failed + blocked <= executed)
);

CREATE TABLE status_report_blocker (
    report_id BIGINT  NOT NULL REFERENCES status_report (id) ON DELETE CASCADE,
    row_no    INTEGER NOT NULL,
    blocker   TEXT    NULL,
    owner_text TEXT   NULL,
    raised_on DATE    NULL,
    status    TEXT    NULL,
    notes     TEXT    NULL,
    PRIMARY KEY (report_id, row_no)
);

CREATE TABLE status_report_plan_item (
    report_id BIGINT  NOT NULL REFERENCES status_report (id) ON DELETE CASCADE,
    row_no    INTEGER NOT NULL,
    item_text TEXT    NOT NULL,
    PRIMARY KEY (report_id, row_no)
);

-- Audit trail for reports AND excuses. report_id is NULL for an excuse; the row outlives a deleted draft.
-- capacity: 'pm' (the project's own PM) or 'admin_override' (an Admin / Super Admin acting on a project they do not manage).
CREATE TABLE status_report_event (
    id         BIGSERIAL PRIMARY KEY,
    project_id BIGINT      NOT NULL REFERENCES project (id)  ON DELETE RESTRICT,
    report_id  BIGINT      NULL     REFERENCES status_report (id) ON DELETE SET NULL,
    actor_id   BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    action     TEXT        NOT NULL,
    capacity   TEXT        NULL,
    detail     TEXT        NULL,
    at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_status_report_event_report  ON status_report_event (report_id) WHERE report_id IS NOT NULL;
CREATE INDEX idx_status_report_event_project ON status_report_event (project_id, at DESC);

-- One row per project and day: an Admin or Super Admin excuses a missed day (for example while the project was On Hold), with a
-- required reason. Only those two roles may write it: enforced by the endpoint (P2), and every write also adds an event row.
CREATE TABLE status_report_excuse (
    project_id   BIGINT      NOT NULL REFERENCES project (id)  ON DELETE CASCADE,
    excused_date DATE        NOT NULL,
    reason       TEXT        NOT NULL CONSTRAINT status_report_excuse_reason_present CHECK (length(btrim(reason)) > 0),
    excused_by   BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (project_id, excused_date)
);
