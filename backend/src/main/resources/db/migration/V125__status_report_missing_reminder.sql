-- V125: the once-per-project-per-day lock behind "Remind" on the Missing status reports tab (SYNC-752).
--
-- Numbering: the shared database's flyway_schema_history topped out at V124 (status_report_version, from the NForce-Sync-dev checkout)
-- when this was written. Additive only (one new table, read and written through plain JDBC, no entity), so the database can be migrated
-- before the backend that uses it; without the table, Remind answers a clear 503 and the Missing tab still lists gaps.
--
-- A POC may be reminded ONCE per project per business day, by anyone: a row (project_id, remind_date) means "already reminded today".
-- The reminder inserts the row with ON CONFLICT DO NOTHING in the same transaction as the notification and the audit event, and sends
-- only if a row was inserted. remind_date is the BUSINESS date (BusinessClock), never CURRENT_DATE. dates = the missing days named.
-- Both foreign keys that name a person cascade.
-- Rollback: DROP TABLE status_report_missing_reminder;  (also delete its row from flyway_schema_history)
CREATE TABLE status_report_missing_reminder (
    project_id  BIGINT      NOT NULL REFERENCES project (id)  ON DELETE CASCADE,
    remind_date DATE        NOT NULL,
    poc_id      BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    sent_by     BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    sent_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    dates       TEXT        NOT NULL,
    PRIMARY KEY (project_id, remind_date)
);
