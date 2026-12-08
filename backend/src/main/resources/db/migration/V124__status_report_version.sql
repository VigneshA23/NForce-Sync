-- V124: keep the earlier versions of a Status Report that was rejected and sent again (SYNC-715).
--
-- Numbering: the shared database's flyway_schema_history topped out at V123 (status_report_tl_escalation_sprint) when this was written,
-- and nothing was pending. Flyway refuses a pending migration numbered below the highest applied one, and two files with one version
-- stop it outright. The backend does not depend on this table: without it a rejection still works, there are simply no earlier
-- versions (the version count stays 1, the list is empty).
--
-- Additive only (one new table): code that does not know about it keeps working, so the database can be migrated before the new
-- backend is deployed.
--
-- Rollback (only if nothing depends on it; Flyway does not undo a migration, so also remove this version's row from
-- flyway_schema_history or fix forward with a later version that does the same):
--   DROP TABLE status_report_version;

-- One row per rejection of a report: the content AS IT WAS REJECTED, with the rejection comment. The report row itself keeps only the
-- newest content, so nothing here is ever overwritten; version_no counts from 1 for each report. Shown to people as "Superseded".
-- body_json is the report body (the same shape the report endpoints serve), because a report's content is spread over four tables.
CREATE TABLE status_report_version (
    id             BIGSERIAL   PRIMARY KEY,
    report_id      BIGINT      NOT NULL REFERENCES status_report (id) ON DELETE CASCADE,
    version_no     INTEGER     NOT NULL CONSTRAINT status_report_version_no_positive CHECK (version_no >= 1),
    title          TEXT        NULL,
    body_json      JSONB       NOT NULL,
    submitted_at   TIMESTAMPTZ NULL,
    decided_at     TIMESTAMPTZ NULL,
    decided_by     BIGINT      NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    review_comment TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_status_report_version UNIQUE (report_id, version_no)
);
