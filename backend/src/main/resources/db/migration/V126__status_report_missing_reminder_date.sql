-- V126 (PROPOSED, not applied): which MISSING DAYS of a project's POC were already reminded on a given business day (SYNC-911).
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration, so Flyway does not apply it on its own. Copy it to
-- backend/src/main/resources/db/migration (it is the next number after V125) or apply it by hand once it is reviewed.
--
-- Why: V125's lock is one row per (project, business day), so the first reminder of the day, even for a single missing date, used up the
-- project's one send and every later one answered "This POC was already reminded today." A PM/TL picking different days in the Gaps calendar
-- must be able to send them one after another. This table records the MISSING DATES reminded that day: a date already in it is not sent
-- again that day; any other date can be. V125 stays as it is (it still drives the "Reminded hh:mm" badge).
--
-- Additive only (one new table, read and written through plain JDBC, no entity). Without it the backend keeps the V125 behaviour (one
-- reminder per project per day), so the table can be applied before or after the backend that uses it.
-- remind_date is the BUSINESS date (BusinessClock), never CURRENT_DATE. The foreign key cascades.
-- Rollback: DROP TABLE status_report_missing_reminder_date;  (and delete its row from flyway_schema_history if it was applied by Flyway)
CREATE TABLE status_report_missing_reminder_date (
    project_id   BIGINT      NOT NULL REFERENCES project (id) ON DELETE CASCADE,
    remind_date  DATE        NOT NULL,
    missing_date DATE        NOT NULL,
    sent_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (project_id, remind_date, missing_date)
);
