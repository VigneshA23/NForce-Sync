-- LOCAL DEV SEED for clicking through the Status Report POC settings page. NOT a migration: Flyway never sees this file.
--
-- RUN IT YOURSELF, against a LOCAL database only, e.g.
--     psql -h localhost -U <your user> -d nforce_dev -f backend/dev-seed/local-poc-clickthrough-seed.sql
-- It REFUSES (raises an error, writes nothing) unless current_database() ends in _test or _dev, so it cannot be pointed
-- at a shared or hosted database by accident. It is idempotent: running it twice creates nothing the second time.
--
-- What it creates (every address is @example.test, every name is a placeholder, no real people):
--   dev.pm@example.test          PM role        Project Manager of DEV-POC-A and DEV-POC-B   <- sign in as this one
--   dev.emp.a@example.test       EMPLOYEE       allocated to DEV-POC-A today (open-ended)    \ the two people the
--   dev.emp.b@example.test       EMPLOYEE       allocated to DEV-POC-A today (open-ended)    / selector should list
--   dev.emp.inactive@example.test EMPLOYEE      INACTIVE, allocated to DEV-POC-A             -> must NOT be offered
--   dev.emp.other@example.test   EMPLOYEE       allocated ONLY to DEV-POC-B                  -> must NOT be offered on A
--   dev.lead@example.test        EMPLOYEE       Team Lead of both projects (a project needs a lead; not allocated)
--   projects DEV-POC-A and DEV-POC-B, both ACTIVE, type "Internal" (no client needed)
--
-- SIGN-IN PASSWORD for all six accounts (dev-only, documented on purpose):   DevOnly-Local-1!
-- It is stored as a bcrypt hash (pgcrypto, cost 10), the same format the application writes.
--
-- Needs: the schema already built (including V119 if you want to SAVE a POC), and the pgcrypto extension
-- (ships with PostgreSQL; this script runs CREATE EXTENSION IF NOT EXISTS pgcrypto, which a database owner may do).
--
-- To remove everything again, see the commented block at the bottom.

DO $seed$
DECLARE
    dev_password CONSTANT text := 'DevOnly-Local-1!';
    type_id   bigint;
    pm_id     bigint;
    lead_id   bigint;
    emp_a     bigint;
    emp_b     bigint;
    emp_off   bigint;
    emp_other bigint;
    proj_a    bigint;
    proj_b    bigint;
BEGIN
    -- 0. the guard: nothing is written before this passes
    IF current_database() !~ '(_test|_dev)$' THEN
        RAISE EXCEPTION 'Refusing to seed: current_database() is "%", which does not end in _test or _dev. This script is for local dev databases only.',
            current_database();
    END IF;
    IF to_regclass('app_user') IS NULL OR to_regclass('project') IS NULL OR to_regclass('allocation') IS NULL THEN
        RAISE EXCEPTION 'The schema is not built yet (app_user / project / allocation missing). Build it first, then run this.';
    END IF;

    CREATE EXTENSION IF NOT EXISTS pgcrypto;

    SELECT id INTO type_id FROM project_type WHERE requires_client = FALSE ORDER BY id LIMIT 1;
    IF type_id IS NULL THEN
        RAISE EXCEPTION 'No project type that does not require a client was found (the "Internal" type is seeded by migration V51).';
    END IF;

    -- 1. users (employee codes use the NF-9xxxxxxx range so they cannot clash with real ones)
    INSERT INTO app_user (full_name, email, password_hash, role, status, employee_code, created_at, must_change_password)
    SELECT v.full_name, v.email, crypt(dev_password, gen_salt('bf', 10)), v.role, v.status, v.code, NOW(), FALSE
    FROM (VALUES
        ('Dev Project Manager',   'dev.pm@example.test',           'PM',       'ACTIVE',   'NF-99000001'),
        ('Dev Team Lead',         'dev.lead@example.test',         'EMPLOYEE', 'ACTIVE',   'NF-99000002'),
        ('Dev Employee A',        'dev.emp.a@example.test',        'EMPLOYEE', 'ACTIVE',   'NF-99000003'),
        ('Dev Employee B',        'dev.emp.b@example.test',        'EMPLOYEE', 'ACTIVE',   'NF-99000004'),
        ('Dev Employee Inactive', 'dev.emp.inactive@example.test', 'EMPLOYEE', 'INACTIVE', 'NF-99000005'),
        ('Dev Employee Other',    'dev.emp.other@example.test',    'EMPLOYEE', 'ACTIVE',   'NF-99000006')
    ) AS v(full_name, email, role, status, code)
    WHERE NOT EXISTS (SELECT 1 FROM app_user u WHERE u.email = v.email);

    SELECT id INTO pm_id     FROM app_user WHERE email = 'dev.pm@example.test';
    SELECT id INTO lead_id   FROM app_user WHERE email = 'dev.lead@example.test';
    SELECT id INTO emp_a     FROM app_user WHERE email = 'dev.emp.a@example.test';
    SELECT id INTO emp_b     FROM app_user WHERE email = 'dev.emp.b@example.test';
    SELECT id INTO emp_off   FROM app_user WHERE email = 'dev.emp.inactive@example.test';
    SELECT id INTO emp_other FROM app_user WHERE email = 'dev.emp.other@example.test';

    -- 2. projects: the PM above is each one's Project Manager (pm_id)
    INSERT INTO project (code, name, project_type_id, status, lead_id, pm_id, start_date, created_at)
    SELECT v.code, v.name, type_id, 'ACTIVE', lead_id, pm_id, CURRENT_DATE - 60, NOW()
    FROM (VALUES ('DEV-POC-A', 'Dev POC Project A'), ('DEV-POC-B', 'Dev POC Project B')) AS v(code, name)
    WHERE NOT EXISTS (SELECT 1 FROM project p WHERE p.code = v.code);

    SELECT id INTO proj_a FROM project WHERE code = 'DEV-POC-A';
    SELECT id INTO proj_b FROM project WHERE code = 'DEV-POC-B';

    -- 3. allocations: started 30 days ago, open-ended (effective_to NULL), so they cover today and every day after
    INSERT INTO allocation (employee_id, project_id, allocation_pct, effective_from, effective_to, created_at)
    SELECT v.emp, v.proj, v.pct, CURRENT_DATE - 30, NULL, NOW()
    FROM (VALUES
        (emp_a,     proj_a, 50),
        (emp_b,     proj_a, 50),
        (emp_off,   proj_a, 50),   -- inactive: allocated, but must not be selectable
        (emp_other, proj_b, 100)   -- allocated to ANOTHER project only: must not be selectable on A
    ) AS v(emp, proj, pct)
    WHERE NOT EXISTS (SELECT 1 FROM allocation a WHERE a.employee_id = v.emp AND a.project_id = v.proj);

    RAISE NOTICE 'Dev seed ready in database "%". Sign in as dev.pm@example.test / %, open Project Dashboard, then Settings on DEV-POC-A.',
        current_database(), dev_password;
END
$seed$;

-- ---------------------------------------------------------------------------------------------------------------------
-- UNDO (optional; run by hand in the same _dev/_test database). Removes only what this script created, by its fixed
-- codes and addresses. Delete the audit rows and POC first if you saved one while clicking through.
--
-- DELETE FROM audit_log  WHERE entity_type = 'PROJECT' AND entity_id IN (SELECT id FROM project WHERE code IN ('DEV-POC-A', 'DEV-POC-B'));
-- DELETE FROM allocation WHERE project_id IN (SELECT id FROM project WHERE code IN ('DEV-POC-A', 'DEV-POC-B'));
-- DELETE FROM project    WHERE code IN ('DEV-POC-A', 'DEV-POC-B');
-- DELETE FROM app_user   WHERE email LIKE 'dev.%@example.test';
-- ---------------------------------------------------------------------------------------------------------------------
