---
# Nforce Sync Backend — Context

## Tech stack

Spring Boot 4.1.0 (not 3.5 as originally planned — drifted during dependency additions, kept
deliberately since auth was built and tested on it) · Java 17 · PostgreSQL 16 · Flyway owns
schema · Hibernate (ddl-auto: none — corrected 2026-09-24; this file previously said "validate",
which is wrong and was never true in `application.yml`. Entity/DB drift does NOT stop the app
booting — it fails at runtime instead, so the "down app looks like an API bug" gotcha below is
about a DIFFERENT boot-time failure class, not schema drift)

Spring Boot 4.1.0 brings:
- Spring Security 7 — breaking API changes vs 6.x: DaoAuthenticationProvider requires
  UserDetailsService as constructor arg (no no-arg constructor), requestMatchers() without
  HttpMethod constraint for permitAll() (method-constrained form has path-matching regression).
- Jackson 3 — package renamed from com.fasterxml.jackson.* to tools.jackson.*. JacksonException
  is now RuntimeException (was checked IOException). Java time support built into jackson-databind
  (no JavaTimeModule registration needed). JacksonAutoConfiguration does not fire under
  spring-boot-starter-webmvc — ObjectMapper is declared as an explicit @Bean in GlobalExceptionHandler.

⚠ Juniors and Claude Code may see Spring Boot 3.5 / Security 6 / Jackson 2 examples online.
  Verify against actual 4.1 / Security 7 / Jackson 3 APIs when something looks off, especially:
  requestMatchers(), filter registration (@Component vs @Bean), DaoAuthenticationProvider
  constructor, and any import starting with com.fasterxml.jackson (wrong in this project).

Package: com.nforceone.sync — modular monolith, module-by-feature.
DB user is the local Mac username, trust auth, empty password (local dev only).

## Authentication model (build this now — email + password + JWT)
- Login: email + password. Bcrypt hashed, never plain text. Company-domain emails only (@nforceone.com).
- On login: issue a signed JWT (8-hour expiry), stateless, validated on every request.
- New users are created ONLY by a Super Admin (no public signup endpoint for now — email verification comes later).
- Password reset: single-use link, 1-hour validity, generic "if that email exists" response (build the endpoint shape now, email delivery can be stubbed).
- Deactivation not deletion: deactivated users are blocked from login but retain their row.
- Roles (4, final): EMPLOYEE, PM, ADMIN, SUPERADMIN. Team Lead = per-project assignment (`project.lead_id`) and Project Manager = per-project assignment (`project.pm_id`) — any active Employee- or PM-role user may hold either, on different projects (never both on the same one). PM scope lives in `PmScopeService` (one definition for the six Projects pages, their badges and access checks); PM is read-only on blockers/clarifications by CAPACITY (`PmReadOnlyPolicy`), not by role. Reporting Manager = manager_id FK relationship, not a role.
- Authorization enforced SERVER-SIDE on every request — never trust the frontend alone.
- Before any non-local deployment, set a real JWT_SECRET environment variable — application.yml's current value is an intentionally obvious dev-only placeholder and must never be used outside local development.

## Flyway: the DB is AHEAD of this repo ⚠
- `validate-on-migrate: false`, so Flyway will NOT warn when the database sits at a higher
  version than the repo's files.
- V21–V24 were applied to the shared Neon DB from a working copy whose `.sql` files were never
  committed. Treat `flyway_schema_history` as the source of truth, NOT `db/migration/`.
- ALWAYS check before adding a migration, and number ABOVE the top version:
  `SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;`
- Flyway silently SKIPS any local file at/below the recorded version; the app then dies with
  `SchemaManagementException: missing column`. That's a skipped migration, not a code bug.
- Flyway expands `${...}` as a placeholder EVEN INSIDE `--` comments — never put `${}` (e.g. a JS
  template literal) in a migration comment; it fails to parse before touching the DB.
- Never trust a version number written in this file; the top version moves with every branch. Before adding a
  migration, run the `flyway_schema_history` query above and number ABOVE both the database's top version and the
  highest file in `backend/src/main/resources/db/migration/` and `backend/db-proposed/` (proposed-but-unapplied
  files count). `status-app/db-proposed/` has its own separate numbering (currently V10, V11) and is not part of the
  Sync migration sequence.
- **Fresh DB — resolved.** `beforeMigrate.sql` Flyway SQL callback (runs before any migration) now creates `business_rule_config` if absent. Any new environment provisioned from V1 will apply the callback first, so V33 ALTER never fails on a missing table.
- An earlier, uncommitted Cerebras-based assistant prototype had applied `assistant_conversation`,
  `assistant_message` and `assistant_knowledge` out-of-band (V78–V81). **These are gone** — V91
  dropped them. The AI assistant's real schema is the `ai_*` tables from V91–V95
  (`docs/ai-assistant/architecture.md` has the full list). If you see `assistant_*` mentioned in
  old notes or a stale IDE autocomplete, it no longer exists.

## Debugging gotchas
- `ddl-auto: none` → Hibernate does NOT check the schema at boot. Entity/DB drift (`wrong column
  type` / `missing column`) fails at query time, not startup, and looks like a plain API bug.
  Read the actual SQL exception, not the boot log, when a working endpoint suddenly 500s.
- `{"error":"Unauthorized"}` is SecurityConfig's entry point, NOT necessarily an auth failure —
  a controller exception forwarded to `/error` surfaces this way. Genuine bad credentials return
  `{"error":"Invalid email or password"}`. Check the server log for the real exception.
- `open-in-view: false` — lazy associations fail outside a transaction. DTO mappers that touch
  them (e.g. `UserDto.from` → `getManager()`) must run inside one.
- INACTIVE users get the same generic "Invalid email or password" as a wrong password
  (deliberate, prevents enumeration) — don't chase it as a bug.

## Local workflow
- Verify: `./mvnw.cmd -o compile` — the real check. Java language-server diagnostics go stale
  after adding nested enums or record components; trust the compiler, not the squiggles.
- Run: `./mvnw.cmd spring-boot:run`; restart for ANY entity/endpoint/migration change.
  Backgrounded from a tool shell it gets reaped — run it in your own terminal.
- Inspect the DB: credentials in `application-local.yml` (gitignored). `application.yml` now uses env var placeholders (`${SPRING_DATASOURCE_URL}` etc.) — no real credentials in tracked files.
- Test logins (all `ChangeMe123!`, all `@nforceone.com`): `superadmin@` · `projectmanager@` (PM) · `employee@` (EMPLOYEE). Also sample accounts: `sampleemployee@`, `samplepm@`, `sampleadmin2@`, `sampletopadmin@`.

## Rules for every module
- Flyway owns schema. Two underscores: V2__name.sql
- Never edit user data directly in Neon's table view — always via a Flyway migration file, so changes are tracked in git and don't silently conflict with what the app expects.
- Never expose entities from controllers. DTOs only. NEVER include password hash in any DTO.
- Constructor injection, not field @Autowired.
- Validate all request DTOs with jakarta.validation.
- Every user create/deactivate/role-change writes an audit_log row.


## Auth tables (V2 migration)
- app_user: id (BIGSERIAL PK), full_name, email (UNIQUE), password_hash, role (CHECK 8 values),
  employee_code — NO LONGER an identity column: since V21/V24 it is a manually-entered VARCHAR
  business ID, format 'NF-' + 8 digits (e.g. NF-20240069), NOT NULL UNIQUE with a format CHECK.
  status (ACTIVE/INACTIVE), created_at,
  created_by (FK self), manager_id (FK self, added V3 — Team Lead for this employee)
- password_reset_token: id, user_id (FK app_user), token (UNIQUE), expires_at, used (BOOLEAN)
- audit_log: id, entity_type, entity_id, action, actor_id (FK app_user), before_value (JSONB), after_value (JSONB), occurred_at
- Seed: superadmin@nforceone.com / ChangeMe123! (bcrypt) as SUPERADMIN

## Project & allocation tables (V3 migration)
- project: id, code (UNIQUE), name, client, project_type_id (FK project_type),
  status (ACTIVE/INACTIVE/COMPLETED/ON_HOLD), pm_id (FK app_user), start_date, end_date, created_at
  billing_model / billing_model_id and the Billing Model org master (V49/V53) were dropped
  entirely, along with project_type.billable_allowed, when the Billable/Non-Billable
  classification was removed application-wide — see the Vxx migrations after V66.
- allocation: id, employee_id (FK app_user), project_id (FK project), effective_from DATE,
  effective_to DATE NULL (null = open-ended), allocation_pct SMALLINT NOT NULL 1-100 (V61; the service accepts
  only 10-100 in steps of 10), created_at
  A planned share of one employee's time on one project for a period. There is no PRIMARY/SECONDARY type
  (V25 added `allocation_type`, V29 dropped it for good). Windows are inclusive at both ends. An employee's
  overlapping allocations across all projects may not sum above 100% (`AllocationService.requireWithinCapacity`,
  400). One employee may not hold two overlapping rows on the same project: `requireNoOverlap` answers 409 and the
  V54 constraint `allocation_no_overlap` (`EXCLUDE USING gist (employee_id WITH =, project_id WITH =,
  daterange(effective_from, effective_to, '[]') WITH &&)`) is the backstop. A row ending on day D and one starting
  on D+1 can coexist (leaving and rejoining is two rows); a row ending and one starting on the same day overlap and
  are refused.
- task_category: id, name, is_productive BOOLEAN, active BOOLEAN, scope VARCHAR(20) NOT NULL DEFAULT 'EMPLOYEE' (CHECK scope IN ('EMPLOYEE','MANAGEMENT'))
  Seeded with 19 EMPLOYEE-scope PRD categories. NOT productive: "Leave", "Bench Activity". All others productive.
  "Leave / Holiday" was renamed to "Leave" in V35 (same id 19, no rows repointed) once Holiday
  became a day type rather than a category. is_billable_default was dropped with the
  Billable/Non-Billable classification removal (it was write-only, never read).
  V110 added scope column and 12 MANAGEMENT-scope categories (Meetings and Calls, Reviews and
  Approvals, Planning and Strategy, People and 1:1s, Hiring and Interviews, Client and Stakeholder,
  Reporting and Analysis, Administration, Escalations and Issue Resolution, Documentation, Training
  and Mentoring, Travel). Unique index is now per-scope: (scope, lower(btrim(name))).
  GET /api/task-categories?scope=EMPLOYEE (default) — employee Submit EOD never receives MANAGEMENT
  categories. DailyLogForm calls ?scope=MANAGEMENT explicitly.
- Early seed (now superseded): Priya Nair (id=2) set as manager_id for employees id=3,4,5

## EOD tables (V4 migration)
- eod_entry: id, employee_id FK, entry_date DATE, status (DRAFT/SUBMITTED/APPROVED/REJECTED/CHANGES_REQUESTED/MISSED),
  day_type (WORKING_DAY/LEAVE/HOLIDAY, added V35, DEFAULT 'WORKING_DAY'),
  time_adjustment_type (LATE_ARRIVAL/INTERVENING/EARLY_LEAVE NULL) + time_adjustment_minutes INT NULL,
  is_overtime BOOLEAN DEFAULT FALSE + overtime_hours NUMERIC(5,2) NULL   (all added V36),
  work_location, next_day_plan, remarks, submitted_at, created_at, updated_at
  UNIQUE (employee_id, entry_date)
- eod_task: id, eod_entry_id FK ON DELETE CASCADE, project_id FK NULL, task_category_id FK NULL,
  description, hours NUMERIC(5,2), task_status (COMPLETED/IN_PROGRESS/BLOCKED/NOT_STARTED),
  blocker_reason, support_needed
  CHECK: blocked tasks must have blocker_reason
  is_billable and billable_decided (V52/V56/V64) were dropped with the Billable/Non-Billable
  classification removal, along with the approval gate that used to require a per-task billable
  decision before an entry could be approved.
- eod_log_line (V110): id BIGSERIAL PK, entry_id BIGINT FK eod_entry ON DELETE CASCADE,
  category_id BIGINT FK task_category, hours NUMERIC(5,2) NOT NULL CHECK (>0 AND <=24),
  description TEXT NOT NULL, sort_order INT NOT NULL DEFAULT 0.
  Used ONLY for PLAIN_LOG entries. eod_task rows are NOT used for PLAIN_LOG (would corrupt
  EodByEmployeeReportService which iterates entry.getTasks() without PLAIN_LOG filter).
  logTotalHours on eod_entry is computed server-side as SUM(eod_log_line.hours) — client never
  sends it. Empty logLines = leave day (auto-approved). Legacy PLAIN_LOG entries (pre-V110) have
  no rows here; frontend shows a synthetic "Summary" row from logSummary/logTotalHours.
- Status uppercase to match existing conventions (ACTIVE, SUPERADMIN pattern)
- Business rules: submitted entries are immutable; edit only allowed in REJECTED or
  CHANGES_REQUESTED status
- Day type (V35) drives validation in EodService:
  HOLIDAY  → work_location forced NULL, zero task rows persisted, all task/hours checks skipped
  LEAVE    → rows with category "Leave" have project/task_status forced to NULL/COMPLETED in
             buildTask, so a raw API call cannot set them
  The old "Leave / Holiday must have hours=0" rule is GONE — leave rows now carry real hours
  (8 full day, 4 + 4 half day).
- Time adjustment (V36) — a partial-day schedule shift on a WORKING_DAY, not an absence:
  Duration limit 30-120 min for ALL THREE types, re-validated server-side; must also not exceed
  the employee's shift length. Requires an assigned shift (app_user.shift_id) — no shift, no
  adjustment. Cleared automatically when day type is not WORKING_DAY.
  Monthly allowance = business_rule_config.{late_arrival,early_leave,intervening}_allowance
  (global, SUPERADMIN-editable). Usage is COUNTed live per calendar month, EXCLUDING DRAFT
  entries and excluding the entry being submitted (so resubmitting after a changes-request
  cannot fail against itself). No reset job — the month window does it.
  Shift duration adds 1440 when end <= start, so overnight shifts (e.g. 15:30-00:30) measure
  540 min, not -900.
- HOURS NEVER REJECT A SUBMISSION. Reference = expectedHours
  ((shiftDuration - adjustmentMinutes)/60) when an adjustment is active, else
  standard_hours_per_day. Anything above it sets is_overtime/overtime_hours for the manager
  (badge on the Approvals row). The flat cap is a reference, not a limit.
- GET /api/eod/time-adjustment-context is employee-scoped and deliberately NOT under
  /api/admin/business-rules, which is SUPERADMIN-only — an employee must be able to read their
  own shift and allowance usage.

## Utilization snapshot (V6 migration)
- util_snapshot: id, employee_id FK, snapshot_date DATE, available_hours, approved_productive_hours,
  bench_hours, idle_hours, utilization_pct NULLABLE, computed_at
  UNIQUE (employee_id, snapshot_date)
  billable_hours / non_billable_hours were dropped with the Billable/Non-Billable classification
  removal — approved_productive_hours (and everything below) is unaffected, it was never split by
  billable status in the first place.
- THE SPINE (absolute): available==0 → utilizationPct=NULL (never 0.0). 0 approved + available>0 → 0.0.
  Uncapped (>100 allowed). Only APPROVED hours count. Written on approval only, never retroactively.
- UtilizationCalculator (package-private): computeAvailableHours (weekend→0, weekday→8),
  computeUtilizationPct (null vs 0.00 distinction is THE SPINE invariant)
- recomputeForEntry wired into ApprovalService.approveEntry ONLY (not reject/requestChanges)
- AppUserRepository.findByManagerId used for team endpoint

## Approval table (V5 migration)
- approval_action: id, eod_entry_id FK, actor_id FK, action (APPROVE/REJECT/REQUEST_CHANGES),
  comment TEXT NULL, acted_at TIMESTAMPTZ
- State machine: SUBMITTED → APPROVED | REJECTED | CHANGES_REQUESTED only. Illegal transitions throw CONFLICT.
- Authorization: actor must be the employee's direct manager (manager_id FK) OR SUPERADMIN.
  No manager assigned → only SUPERADMIN can act.
- billable_override was dropped with the Billable/Non-Billable classification removal.

## Module structure (module-by-feature)
```
com.nforceone.sync/
  config/          — SecurityConfig, CorsConfig, GlobalExceptionHandler
  auth/            — AppUser, PasswordResetToken, AuditLog, repositories, AuthController,
                     JwtService, UserDetailsServiceImpl, DTOs
  admin/           — UserController, UserService, AdminStatsController, AuditLogController,
                     RolesController, AuditLogSpecs, DTOs
  project/         — Project, Allocation, TaskCategory entities + repositories (no controllers yet)
  eod/             — EodEntry, EodTask entities, EodEntryRepository, EodService, EodController, DTOs
                     POST /api/eod/draft  POST /api/eod/{id}/submit
                     GET  /api/eod        GET  /api/eod/{id}
                     Employees see own entries; PM/ADMIN/SUPERADMIN can see others'
  approval/        — ApprovalAction entity, ApprovalService, ApprovalController, DTOs
                     GET  /api/approvals/pending
                     POST /api/approvals/{entryId}/approve
                     POST /api/approvals/{entryId}/reject
                     POST /api/approvals/{entryId}/request-changes
                     POST /api/approvals/batch-approve
  utilization/     — UtilSnapshot entity, UtilSnapshotRepository, UtilizationService,
                     UtilizationController, UtilizationCalculator (package-private)
                     GET  /api/utilization/employee/{id}?from=&to=
                     GET  /api/utilization/team/{managerId}?date=
  employee/        — Employee entity (pre-existing, legacy)
```

## AI Support Assistant (`ai/` package, built 2026-09-24)

Authenticated, Sync-only RAG chatbot. Full docs in `docs/ai-assistant/` — this is a pointer, not
a duplicate.

- Provider: Mistral (`ministral-8b-latest` chat, `mistral-embed` 1024-dim), behind
  `LlmProvider`/`EmbeddingProvider` interfaces via JDK `HttpClient` — no new dependency.
- Storage: pgvector in `ai_knowledge_chunk` (+ `_audience`), `ai_conversation(_message)`,
  `ai_interaction_log`, `ai_rate_limit_settings`, `ai_billing_settings` — V91–V95, see the Flyway
  section above. No JPA entity for the chunk table; it's raw `JdbcTemplate`
  (`ai/index/PgVectorKnowledgeIndexRepository`) on purpose.
- Knowledge is authored YAML under `backend/src/main/resources/ai-knowledge/`, never derived from
  this file or the prototype HTML — see `docs/ai-assistant/knowledge-authoring.md`. Re-index via
  `POST /api/ai-assistant/admin/reindex` (SUPERADMIN) after any knowledge change; nothing
  re-indexes automatically on startup.
- Navigation the model returns is always a `pageId`, never a raw route — validated server-side
  against `ai-knowledge/pages/registry.yaml` (`ai/navigation/`), then resolved to a real route on
  the frontend (`frontend/src/lib/ai/pageTargets.ts`), re-checked against the live `nav.ts` both
  times. The model can never hand back a URL directly.
- Config lives under `app.ai.*` in `application.yml`
  (`ai/config/AiProperties`, `@ConfigurationProperties` — new pattern for this codebase, everything
  else here still uses `@Value`). Key goes in the gitignored `application-local.yml` under
  `app.ai.mistral.api-key`, or `MISTRAL_API_KEY` env — never committed, never logged.
  `app.ai.enabled=false` (or a blank key) disables the feature; the rest of Sync is unaffected and
  `/api/ai-assistant/health` reports `enabled:false` rather than the app failing to boot.
- All reads are self-scoped by construction (`ai/data/*DataProviders` pass only the caller's own
  `userId`/email into existing services) — see `docs/ai-assistant/live-data.md` and the
  `DataProviderSafetyTest` Mockito verification for why this is a structural guarantee, not a
  convention.
- The assistant only ever writes to its own `ai_*` tables (plus `audit_log` on a SUPERADMIN
  settings change) — never to EOD, approval, project, or user data. `ai/action/` is a fully inert
  framework (10 classes) kept for future write-actions but currently wired to do nothing; see
  `docs/ai-assistant/action-execution.md`.
- Live eval harness (`AiEvaluationHarness`) is real-HTTP, costs real API calls, and is deliberately
  excluded from `mvn test` — its name doesn't end in `Test`/`Tests`, so Surefire's default
  discovery never picks it up. Run it explicitly:
  `mvn test -Dtest=AiEvaluationHarness -DfailIfNoSpecifiedTests=false` with `AI_EVAL_BASE_URL` and
  `AI_EVAL_<ROLE>=email:password` env vars set — see `docs/ai-assistant/operations.md`.

## Seed super admin credentials (local dev only)
email: superadmin@nforceone.com
password: ChangeMe123!   ← change on first login
---
