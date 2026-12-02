-- V123 (PROPOSED, not applied): Status Report approval by the Team Lead, 48h escalation to the PM, and a per-project sprint plan.
--
-- PROPOSED ONLY: lives in backend/db-proposed, NOT in db/migration, until the team has confirmed which environments share a
-- database (aws-dev, main / Railway, local all read SPRING_DATASOURCE_URL from the environment). Moving it into db/migration makes
-- Flyway apply it at the next backend start of ANY environment pointing at that database.
--
-- Numbering: the shared database's Flyway history already holds V122 ("status report period start", the Weekly Status Report work,
-- applied 2026-12-01 from a file that is not on this branch). This file is therefore V123: Flyway refuses a pending migration numbered
-- BELOW the highest applied one, and two files with the same version stop it outright. Re-check the history right before applying:
--   SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
-- and bring V122 into this branch first, or the backend will not start against that database.
--
-- Additive only (new nullable columns, one NOT NULL column with a default, one new table): code that does not know about these
-- columns keeps working, so the database can be migrated before the new backend is deployed.
--
-- Rollback (only if nothing has written to them yet):
--   ALTER TABLE status_report DROP COLUMN approver_id, DROP COLUMN escalated_at, DROP COLUMN escalated_to_id;
--   ALTER TABLE business_rule_config DROP COLUMN status_report_escalation_sla_hours;
--   DROP TABLE project_sprint;

-- Who must decide a submitted report. Fixed at submit time: the project's TL, or the PM when the POC is the TL (or the project has
-- no TL). A later change of TL does not move a pending report.
ALTER TABLE status_report
    ADD COLUMN approver_id      BIGINT      NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    ADD COLUMN escalated_at     TIMESTAMPTZ NULL,
    ADD COLUMN escalated_to_id  BIGINT      NULL REFERENCES app_user (id) ON DELETE RESTRICT;

-- The hourly escalation job looks for reports still waiting for their first decision.
CREATE INDEX idx_status_report_pending_escalation
    ON status_report (submitted_at)
    WHERE state = 'SUBMITTED' AND escalated_at IS NULL AND superseded_at IS NULL;

-- Status Report has its own wait before escalating, so tuning the EOD value (escalation_sla_hours) never changes it.
ALTER TABLE business_rule_config
    ADD COLUMN status_report_escalation_sla_hours INTEGER NOT NULL DEFAULT 48
        CONSTRAINT business_rule_status_report_sla_check CHECK (status_report_escalation_sla_hours > 0);

-- The sprint plan of a project: typing a sprint number on the report fills the planned dates from here.
CREATE TABLE project_sprint (
    id            BIGSERIAL PRIMARY KEY,
    project_id    BIGINT      NOT NULL REFERENCES project (id)  ON DELETE CASCADE,
    sprint_number INTEGER     NOT NULL CONSTRAINT project_sprint_number_positive CHECK (sprint_number > 0),
    start_date    DATE        NOT NULL,
    end_date      DATE        NOT NULL,
    created_by    BIGINT      NULL REFERENCES app_user (id) ON DELETE SET NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT project_sprint_dates_ordered CHECK (end_date >= start_date),
    CONSTRAINT uq_project_sprint UNIQUE (project_id, sprint_number)
);
