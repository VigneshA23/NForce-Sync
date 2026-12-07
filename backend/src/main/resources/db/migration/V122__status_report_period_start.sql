-- V122 (PROPOSED, not applied): Weekly Status Reports in the SAME table as the Daily Report. Adds period_start and the rules
-- that let a WEEKLY row sit beside DAILY rows; nothing is created for weekly, and no existing column is renamed.
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration. Apply it BEFORE the backend that writes period_start and
-- filters by report_type (that backend needs the column; the old backend keeps working after it, see "Old code" below).
--
-- Version check (do this first, and paste the answer into the review):
--   SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
-- When this was written: db/migration holds V121 (status_report_daily) as its highest file, and this file is the only one in
-- db-proposed. V122 is correct only if the database's own history tops out at V121 with success = true. If it is higher (or V121
-- is missing / failed), renumber this file; the test harness (PocItDatabase) adds it after V121 and skips it once db/migration has a V122.
--
-- Decisions it implements: uniqueness is (project_id, report_type, period_start) WHERE superseded_at IS NULL AND period_start IS NOT
-- NULL, replacing uq_status_report_live_day in this same migration. Isolation of the two types is done in CODE (every Daily query in
-- JdbcStatusReportStore filters report_type = 'DAILY'), not by a trigger.
--
-- Column mapping (nothing else about status_report changes):
--   report_type   already TEXT NOT NULL DEFAULT 'DAILY'; gains a CHECK (DAILY | WEEKLY). Every existing row is DAILY.
--   period_date   KEPT as the period END: the work date for DAILY, the week-ending FRIDAY for WEEKLY. Not renamed: every
--                 existing query reads it.
--   period_start  NEW. DAILY = period_date. WEEKLY = the Monday of that week (period_date - 4).
--   state, decided_by, decided_at, review_comment, submitted_at, version, superseded_at: unchanged and shared by both types.
--
-- Old code: before the new backend ships, an old backend inserts a row WITHOUT period_start. The CHECKs below allow that only
-- for a DRAFT, so an old backend can still save drafts but cannot SUBMIT (period_start required once a report leaves DRAFT).
-- Deploy the new backend together with, or immediately after, this migration. Both writes in JdbcStatusReportStore set it.

-- 1. report_type: only the two known values.
ALTER TABLE status_report
    ADD CONSTRAINT status_report_type_values CHECK (report_type IN ('DAILY', 'WEEKLY'));

-- 2. period_start, nullable because a draft has no date yet (period_date is nullable for the same reason).
ALTER TABLE status_report
    ADD COLUMN period_start DATE NULL;

-- 3. Backfill: every row that exists today is DAILY, so its period is the one work date.
UPDATE status_report SET period_start = period_date WHERE period_start IS NULL AND period_date IS NOT NULL;

-- 4. The period rules, in the database as well as in the service.
ALTER TABLE status_report
    ADD CONSTRAINT status_report_period_start_required CHECK (state = 'DRAFT' OR period_start IS NOT NULL),
    ADD CONSTRAINT status_report_period_shape CHECK (
        period_start IS NULL OR period_date IS NULL
        OR (report_type = 'DAILY'  AND period_start = period_date)
        OR (report_type = 'WEEKLY' AND EXTRACT(ISODOW FROM period_date) = 5 AND period_start = period_date - 4));

-- 5. One LIVE report per project, type and period start. The old index was (project_id, period_date): with period_date now the
--    Friday of a week, it would make a weekly report clash with that Friday's daily report. It is per PROJECT, not per user, as
--    before: two people cannot both hold the live report for one project and period (the older owner's draft is superseded).
--    The new index is created FIRST and the old one dropped second, all inside this one transaction (Flyway runs a versioned PostgreSQL
--    migration as a single transaction; there is no CONCURRENTLY and no explicit BEGIN / COMMIT here). If the new index cannot be built,
--    the whole migration rolls back and the old index is untouched.
CREATE UNIQUE INDEX uq_status_report_live_period
    ON status_report (project_id, report_type, period_start)
    WHERE superseded_at IS NULL AND period_start IS NOT NULL;
DROP INDEX uq_status_report_live_day;

-- 6. The admin list: newest first, per type, then project and state. Drafts are never listed, so they are not in the index.
CREATE INDEX idx_status_report_admin_list
    ON status_report (report_type, period_date DESC, project_id, state)
    WHERE superseded_at IS NULL AND state <> 'DRAFT';
