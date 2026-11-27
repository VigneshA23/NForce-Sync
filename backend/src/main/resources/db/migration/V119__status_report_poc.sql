-- V119 (PROPOSED, not applied): one Status Report POC per project.
-- Before applying: re-check flyway_schema_history (top version when last checked: 118).
-- Apply this BEFORE running a backend whose Project entity maps these columns (ddl-auto is none: a missing column
-- fails every project query at runtime). Other branches' backends are unaffected by the extra columns.
--
-- status_report_poc_id: the one user who files this project's status reports; NULL = none.
--   ON DELETE SET NULL is only a safety net: users are soft-deleted (app_user.deleted_at), never hard-deleted.
-- status_report_poc_version: optimistic lock for the POC alone (project has no updated_at and no @Version, and a
--   shared version would give false 409s on unrelated edits). Written ONLY by PocWriter's single native
--   compare-and-increment UPDATE; the entity maps both columns read-only.
ALTER TABLE project
    ADD COLUMN status_report_poc_id      BIGINT  NULL REFERENCES app_user (id) ON DELETE SET NULL,
    ADD COLUMN status_report_poc_version INTEGER NOT NULL DEFAULT 0
        CONSTRAINT project_status_report_poc_version_nonneg CHECK (status_report_poc_version >= 0);

CREATE INDEX idx_project_status_report_poc
    ON project (status_report_poc_id)
    WHERE status_report_poc_id IS NOT NULL;
