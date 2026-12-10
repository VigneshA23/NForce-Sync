-- V124 (PROPOSED, not applied): the once-per-project-per-day lock behind "Remind" on the Missing status reports tab (SYNC-752).
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration. It needs the team's agreement before it is applied to the shared
-- database, and it must be applied BEFORE the backend that sends reminders (that backend reads and writes this table through plain
-- JDBC only: there is no entity mapped to it, so a backend running without it breaks nothing else. The Missing tab itself still lists
-- gaps without it; Remind and "Send reminder to everyone" answer a clear 503 until the table exists).
--
-- Version check done when this was written: the highest version in backend/src/main/resources/db/migration was V123
-- (V123 = status_report_tl_escalation_sprint, applied) and nothing above V118 was in backend/db-proposed. Re-check both, and the
-- database's own flyway_schema_history, before copying it:
--   SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
--
-- A POC may be reminded ONCE per project per business day, by anyone: a row (project_id, remind_date) means "already reminded today".
-- The reminder inserts the row with ON CONFLICT DO NOTHING in the same transaction as the notification and the audit event, and sends
-- only if a row was inserted, so two people pressing Remind (or "Send reminder to everyone") together cannot remind the same project
-- twice. remind_date is the BUSINESS date (BusinessClock), never the database's CURRENT_DATE. The page shows "Reminded" with sent_at.
-- {@code dates} is the list of missing days the reminder named (for the record; the audit trail carries the same text).
--
-- Both foreign keys that name a person cascade (the row means nothing once the project or that user row is gone).
-- Rollback: DROP TABLE status_report_missing_reminder;  (nothing else refers to it)
CREATE TABLE status_report_missing_reminder (
    project_id  BIGINT      NOT NULL REFERENCES project (id)  ON DELETE CASCADE,
    remind_date DATE        NOT NULL,
    poc_id      BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    sent_by     BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    sent_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    dates       TEXT        NOT NULL,
    PRIMARY KEY (project_id, remind_date)
);
