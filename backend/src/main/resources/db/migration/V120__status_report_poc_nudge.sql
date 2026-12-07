-- V120 (PROPOSED, not applied): which Project Managers have already been reminded to assign a Status Report POC.
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration. It needs the team's agreement before it is applied to the
-- shared database, and it must be applied BEFORE the backend that uses it (that backend's "Remind PMs" action reads and writes
-- this table through plain JDBC only: there is no entity mapped to it, so a backend running without it breaks nothing else, and
-- the action itself answers with a clear 503 until the table exists).
--
-- Version check done when this was written: the highest version in backend/src/main/resources/db/migration was V119
-- (V119 = status_report_poc, applied) and the highest in backend/db-proposed was V118. Re-check both, and the database's own
-- flyway_schema_history, before copying it:
--   SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
--
-- A project counts as "already reminded" for a given Project Manager when a row (project_id, pm_id) exists. The reminder inserts
-- the row with ON CONFLICT DO NOTHING in the same transaction as the notification and notifies only if a row was inserted, so a
-- project's Project Manager is reminded at most once even if two admins press the button together. A project that later gets a
-- different Project Manager has no row for the new one, so that person can be reminded once too.
--
-- Both foreign keys cascade: the row means nothing once its project or its Project Manager's user row is gone.
CREATE TABLE status_report_poc_nudge (
    project_id BIGINT      NOT NULL REFERENCES project (id)  ON DELETE CASCADE,
    pm_id      BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    nudged_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (project_id, pm_id)
);
