-- ROLLBACK for V122 (status_report period_start). NOT a Flyway migration: the name has no V prefix and the file lives in db-proposed,
-- which Flyway never reads. Run it by hand with psql, as ONE transaction:   psql -v ON_ERROR_STOP=1 -1 -f ROLLBACK_V122__status_report_period_start.sql
--
-- VALID ONLY BEFORE ANY WEEKLY ROW EXISTS. The first statement refuses to run otherwise, because dropping the new index and column
-- would make weekly rows indistinguishable from daily ones (and could break the old one-per-day index).
--
-- It touches only status_report, in the reverse of V122's order (old index back first, then the new objects go), and finally removes
-- V122's own row from flyway_schema_history so Flyway treats V122 as not applied. That last statement is the only one outside status_report;
-- it is separate on purpose (see the marker below) and is needed because Flyway would otherwise believe V122 is still in place.
-- Afterwards move V122__status_report_period_start.sql back out of db/migration, and run a backend built BEFORE the period_start change.

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM status_report WHERE report_type = 'WEEKLY') THEN
        RAISE EXCEPTION 'ROLLBACK REFUSED: WEEKLY status_report rows exist. This rollback is only valid before any weekly row exists.';
    END IF;
END $$;

-- 1. Restore the old one-live-report-per-project-per-day index FIRST (fails loudly if live duplicates (project_id, period_date) exist).
CREATE UNIQUE INDEX uq_status_report_live_day
    ON status_report (project_id, period_date)
    WHERE superseded_at IS NULL AND period_date IS NOT NULL;

-- 2. Drop what V122 added, newest first.
DROP INDEX idx_status_report_admin_list;
DROP INDEX uq_status_report_live_period;
ALTER TABLE status_report
    DROP CONSTRAINT status_report_period_shape,
    DROP CONSTRAINT status_report_period_start_required,
    DROP CONSTRAINT status_report_type_values;
ALTER TABLE status_report DROP COLUMN period_start;

-- 3. ---- flyway_schema_history (the only statement outside status_report) ----
DELETE FROM flyway_schema_history WHERE version = '122' AND success;
