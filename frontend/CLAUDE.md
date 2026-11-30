---
# Nforce Sync — Build Context

## Product
Internal platform for NForce One (~150 users, 4 roles).
Employee submits End-of-Day report → manager approves → utilization auto-computes from APPROVED hours only → dashboards.

## THE SPINE — never violate
Utilization % = (Approved productive hours ÷ Available working hours) × 100
- ONLY approved hours count. Submitted ≠ counted.
- Available hours EXCLUDE weekends, company holidays, approved leave.
- available = 0 → show "N/A". NEVER 0%. Null and zero are different states.
- Daily snapshot. Never retroactively recalculated.
- Config changes are FORWARD-ONLY. Past periods never re-flagged.
- Read-only after submit. Every state change audited.

## SINGLE SOURCE OF TRUTH
All thresholds live ONLY in src/lib/rules.ts. Never hardcode a threshold anywhere.
- under-utilized: < 60% | healthy: 60–100% | over-utilized: > 100%
- Allocations carry a percentage (V61; 10-100 in steps of 10, summing to at most 100 per employee over any
  period). The old "BENCH = exactly 0% allocation" definition is not expressible; bench is a mode
  (`eod_entry.bench_mode`, V117), and `benchAllocation`/`isBench`/`allocationLabel` stay removed from rules.ts.
  The utilization thresholds above are UNAFFECTED — utilization is computed from approved EOD
  hours ÷ available hours and does not read the allocation percentage.

## Design language — dark control-room
Calm charcoal shell so COLOUR CARRIES MEANING, not decoration.
Crimson reserved for brand moments + primary actions ONLY. Never decorative.

--shell #0E0F12 | --panel #16181D | --raised #1E2128 | --raised2 #262A32
--line #2A2E37 | --line2 #353A45
--brand #B11116 | --brand-bright #E4373D | --brand-deep #7A0C10
--txt #E8EAED | --txt-mut #9BA1AC | --txt-dim #6B7280
--ok #2FB67C | --warn #E0A93B | --risk #E4373D | --info #4C8DD6

Fonts: Inter (headings, body/UI, KPI value labels) · JetBrains Mono (hours, %, timestamps — tabular-nums so columns align)

## THE LOGO — important
File: src/assets/nforce-logo.png (512×512 PNG, black circular badge, white NF monogram, pure-red slash).
Its background is HARD BLACK (#000000) but our shell is #0E0F12 — so it renders as a visible dark disc with a seam. Never place it raw on the shell.
ALWAYS wrap it in a <BrandMark> component: circular container, 1px rgba(228,55,61,.25) ring, subtle radial crimson glow behind, slight inner shadow. The black must read as intentional depth, not a mismatched cut-out.
The logo's red is pure #FF0000 — do NOT sample it for UI. UI crimson stays #B11116/#E4373D (deliberately calmer on dark).

## Styling convention — inline styles, NOT Tailwind
Tailwind is configured (`@tailwind` directives in index.css) but pages and components style with
inline `style={{}}` objects using the CSS custom properties above (`var(--txt)`, `var(--panel)`).
Match that; don't introduce Tailwind utility classes into existing components.

## Dialogs — one shared component
`src/components/Modal.tsx` is the ONLY dialog implementation; every modal in every role renders
through it, so fix layout/behaviour there once rather than per page. It caps height to the
viewport, scrolls its body internally, and locks background scroll while open.

## framer-motion owns `transform` ⚠
Never centre a `motion.div` with `transform: translate(-50%,-50%)` while animating `scale`/`y`.
framer-motion rebuilds `transform` from its own state and writes `transform: none` once the enter
animation settles, silently destroying the centring (symptom: dialog sits down-and-right, bottom
off-screen, worse at higher zoom). Centre with a `position: fixed; inset: 0` flex wrapper — see Modal.tsx.

## Typecheck / build
- `npm run build` = `tsc -b && vite build` — the single gate for typecheck + build.
- tsconfig.json is solution-style (project references only): `tsc --noEmit -p tsconfig.json`
  silently does NOTHING. Use `npx tsc -b`.
- The page scrolls on the DOCUMENT — Shell's `<main>` sets no overflow. Relevant for scroll locking.
- ⚠ `employeeCode` is mid-migration: the backend now returns a STRING (`NF-########`) but several
  `api/*.ts` types still declare `number`. Don't re-add an `NF-` display prefix — the stored value
  already carries it.

## Non-negotiable UI rules
1. Utilization ALWAYS = number + bar. Never colour alone.
2. Every UtilBar etches threshold ticks at 60% and 100% into the track. The legend IS the component.
3. NEVER the same colour for opposite states. Bench ≠ over-allocated visually.
4. Weekday-only charts. Never plot Sat/Sun utilization.
5. focus-visible ring on EVERY interactive element.
6. Every data view: loading skeleton + empty state + error state.
7. Dates DERIVE from a function. Never hardcode day strings.
8. Respect prefers-reduced-motion.

## Authentication model (CONFIRMED — email + password NOW, SSO later)

### Phase 1 — email + password + JWT
- Login: email + password. Passwords hashed with bcrypt, never stored plain. Company-domain emails only (@nforceone.com).
- On login: issue a signed JWT, 8-hour expiry; stateless, validated every request; role/team changes take effect immediately.
- Account creation: new users sign up with a company-domain email and MUST verify via a time-limited link before first login. New signups ALWAYS start as a base Employee — only a Super Admin promotes/assigns roles. No self-assigned elevated access.
- Password reset: single-use link, valid 1 hour. The forgot-password screen NEVER reveals whether an email is registered (no user enumeration). Super Admins can also reset a user's password directly.
- Deactivation, not deletion: deactivated accounts are blocked immediately but retained for historical/audit records.

### Phase 2/3 — Microsoft SSO (additional path, not replacement)
- Added as an ADDITIONAL sign-in option ("Continue with Microsoft SSO") alongside existing email+password.
- SSO users authenticate on Microsoft's page; our app never sees or stores their Microsoft password.
- The login screen will show both paths: SSO button (primary) + credentials form (fallback).
- Implementation depends on company Azure AD configuration — coordinate with IT when ready.

## Roles — 4 roles, enforced server-side
employee, pm, admin, superadmin.
Team Lead is not a role — it is a project assignment capability (any active non-PM user assigned as project.lead_id). Reporting Manager is a hierarchical relationship (manager_id FK), not a role. Super Admin performs system config and org-wide oversight. Admin performs user administration (CRUD, audit log). Enforce access on the SERVER for every request, not just in the UI. One role per user. Restricted route → "Not authorized".

## Admin creates users (User Management screen — backend phase)
Super Admin creates an employee by entering: full name, company email, initial password, role (one of the 8), and an auto-incrementing employee ID. Created users are persisted in the database and can then log in. This is a BACKEND feature (DB + API) — the frontend User Management screen calls it.

## Login screen (current state)
Real email + password login via POST /api/auth/login. JWT stored in localStorage (key: nfsync_session). On page refresh, getMe() re-validates the token — if expired/invalid, clears state and returns to login. SSO button is visually present but INERT (disabled, cursor: not-allowed). Demo role-picker has been removed. Error messages shown verbatim from server response. Lockout at 5 consecutive failures redirects to /locked.

## Status Report POC and Project Status (menu, pages, capabilities)

- Capabilities from `/api/auth/me` (`api/auth.ts`, `ServerUserCapabilities`): `pocProjectIds`, `statusReportMenuVisible` (a PURE POC rule decided by the server)
  and `statusAppConfigured` (the Project Status connection is set up on the server). The client re-reads `/auth/me` quietly (at most once per 60 s, with a
  trailing run) on window focus / tab visible and when a `STATUS_REPORT_POC_*` notice arrives (`SessionRefresher`, `lib/sessionRefresh.ts`); the server's 403
  is always the authority, the menu only mirrors it.
- Story 1-3 pages: the PM's "Status Report POC" item (`/projects/status-report-poc`, PM role ONLY) and the project settings page
  (`/projects/:id/settings`, `ProjectSettings.tsx`: async combobox, Save/Cancel, "Clear POC" with a confirm dialog); the Admin and Super Admin
  "Status Report POC" coverage page (`/admin/status-report-poc`, read-only list + "Remind PMs"). Notification links for the POC types are offered to PM-role
  users only through the narrow allow-list `PM_OPENABLE_LINK_TYPES` in `lib/notificationLinks.ts` (four types).
- "Project Status" menu section (`lib/nav.ts`, `projectStatusSection`, last section of the menu). Hidden while `statusAppConfigured` is false and whenever it
  would be empty. Items, each with its own rule: "Status Report" (`/status-report`) when `statusReportMenuVisible`; "Report Review" (`/report-review`) for
  PM, Admin and Super Admin whatever the flag says; "Project Workspace" (`/project-workspace`) for Employee and Super Admin (the checkpoint's per-role rule,
  independent of the POC flag). It is NOT the Story 1 "Status Report POC" item; never merge or rename them. Do not derive any of these from the role alone
  except where the rule above says so.
- Route guard: the Shell allows a path only when it is one of `getNavPaths(role, capabilities)`; a blocked typed URL goes to the user's landing page or the
  ordinary NotAuthorized page. Nothing extra is needed per route.
- `pages/ProjectStatus.tsx` is only the page, the launch call (`GET /integration/status-app/launch?module=status|review|workspace`) and the unavailable
  cards (not connected; unreachable with Retry; error with Retry; 403 without Retry). It does NOT carry a theme/accent bridge or `statusAppAppearance`:
  that part of the checkpoint was deliberately left out.

## Native Status Report (Daily Report, `pages/statusReport/`, `pages/admin/StatusReportExcuses.tsx`; built P3-P5, 2026-11-26/27) — SUPERSEDES the "Project Status" menu rules above

- Nav (`lib/nav.ts`, `projectStatusSection`; each item has its own rule; the section is hidden when empty; it NO LONGER needs `statusAppConfigured` except for Project Workspace):
  - "Status Report" (`/status-report`): `pocProjectIds` not empty (a valid filing POC of any role). Independent of `statusAppConfigured`, STATUS_APP_URL and the old `statusReportMenuVisible`.
  - "Report Review" (`/report-review`): the server's `capabilities.statusReviewVisible` ONLY (Admin / Super Admin, a PM with a project, a Team Lead read-only). Not the role, not `statusAppConfigured`.
    Missing field (older server) = hidden.
  - "Project Workspace" (`/project-workspace`): still the legacy iframe (`ProjectStatus.tsx`, `StatusModule`), Employee and Super Admin AND `statusAppConfigured`. DORMANT, untouched; the old iframe Report Review
    (`ReportReviewPage` in `ProjectStatus.tsx`, module `review`) was REMOVED in P5.
  - Admin and Super Admin "Report Excuses" (`/admin/status-report-excuses`, `ADMIN_EXCUSES_PATH`) under Administration.
- Pages: `StatusReportPage` (calendar strip, list, search; `?report=ID` redirects to `/status-report/ID`), `DailyReportPage` (`/status-report/new`, `/status-report/:id`: edit / preview / submit; the
  server decides `editable` / `readOnlyReason`), `ReportReviewPage` (queue with state, project and search filters, `?report=ID` opens one; Approve and Send back with confirm dialogs, initial focus
  on Cancel, send-back comment required, max 1000; a Team Lead sees no buttons; 403 = clear message, 409 = refresh with the server's message, 422 = shown in the dialog), `StatusReportExcuses`
  (project, day, required reason max 500; remove with a confirm; the server's refusals shown as they come). All report text is rendered as plain text, never markup.
- Validator: `lib/statusReport/dailyValidator.ts` is a copy of the server's validator; `dailyValidator.test.ts` runs the SHARED cases file (`backend/src/test/resources/statusreport/daily-validator-cases.json`, also read by the
  Java suite) and pins the empty form at 25 issues (Details 8, Summary 4, Test execution 7, Defects 5, Plan 1). Change both validators together.
- Unsaved edits: `lib/useUnsavedChangesGuard.tsx` (in-app links via a confirm dialog, tab close via `beforeunload`). KNOWN LIMIT: browser Back / Forward is NOT covered. A stale-version 409 keeps the typed
  values and offers "Reload server version"; only choosing it replaces them.
- Notification links: `PM_OPENABLE_LINK_TYPES` now also holds `STATUS_REPORT_SUBMITTED` (`/report-review?report=ID`), `STATUS_REPORT_APPROVED` and `STATUS_REPORT_SENT_BACK` (`/status-report?report=ID`). A Team Lead is never sent the submitted notice.
- Tests that were changed on purpose (pinned): `lib/projectStatusNav.test.ts` (P3, P5), `pages/ProjectStatus.test.tsx`, `lib/notificationLinks.test.ts`. Dialogs animate out: assert their removal with `await waitFor`.

## Quality bar
This must look like a shipped enterprise product, not a mockup. Layered elevation, purposeful motion, real depth. Reference quality: Linear, Vercel dashboard, Stripe.
---
