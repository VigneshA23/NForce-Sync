# Weekly Status Report: submission (Phase B) plan

**Status (2026-12-01): questions ANSWERED (see "Final answers" below) and Phase B is BUILT, uncommitted, in this order: service /
validator, weekly form, weekly calendar, review queue and notifier wording, reminders.** V122 is applied to the shared database.
NOT yet verified: `StatusReportDbTest` (written, never run: it needs a database; it will exercise the weekly SQL and V122's
constraints) and nothing has been run against the live app. See "What was built" at the end for the files, the settings and the known gaps.

Build order was: service/validator, form, weekly calendar, review queue/notifier wording, then reminders (second step).

## Story: "Strictly read-only access for reports" (2026-12-02, written in the working tree, not committed)

**This story SUPERSEDES two earlier answers below: Q3 (Admin / Super Admin may file as an override) and Q6 (4 weeks back, older = Admin override).
Where they say otherwise, this section wins.**

**Rule.** Admin and Super Admin (system roles) are read-only on Daily and Weekly reports: they view, list and download, but cannot approve,
send back (REJECTED in the admin page), edit, save, delete, submit, copy or file. Deciding rights come from the person's role ON THAT PROJECT:
the project's PM (`project.pm_id`, any system role, active) decides for that project only. The rule is ONE function,
`StatusReportPolicy.canDecide(user, project)`; the review service (Daily and Weekly share it) and the review queue's `canDecide` flag both ask
it. A Team Lead stays read-only until a Team Lead review flow exists: change `canDecide` to change that. Nobody ever decides their own report.
Enforced in the SERVICE layer, so no controller path can skip it; the UI hides buttons but is not the control.

**Who may do what (before -> after).**

| Endpoint (`/api/status-reports`, weekly under `/weekly`) | Before | After |
|---|---|---|
| `POST /` create, `POST /rules-check`, `POST /{id}/copy` | Daily: filing POC only. Weekly: POC **or any Admin / Super Admin** | Filing POC only, both types (403 otherwise) |
| `PUT /{id}` save, `DELETE /{id}`, `POST /{id}/submit` | Daily: owning filing POC. Weekly: owning POC or Admin acting as owner | Owning filing POC only, both types. Existing id: 403 for Admin / Super Admin; unknown id: 404 |
| `POST /{id}/approve`, `POST /{id}/send-back` | The project's PM (role PM) **or any Admin / Super Admin**; never the owner | The project's PM only (`pm_id`, any system role), never the owner. Admin / Super Admin: 403 unless they are that PM. Unknown id: 404 |
| `GET` board / list / one report / review queue, admin list, exports | Admin / Super Admin read everything | Unchanged |
| Excuse / un-excuse a day (`/api/admin/status-report-excuses`) | Admin / Super Admin | Unchanged (decided: excuses stay as they are) |

**Decisions taken.**
1. Only the project's PM decides; a PM who is an Admin / Super Admin decides for THAT project only. A PM of another project gets 403.
2. The Admin / Super Admin override for creating, editing, submitting and deleting is removed (Daily never had one; the Weekly one is gone).
   Project screens CAN store an Admin or Super Admin as PM: `ProjectService.resolvePm` accepts any active user of any role (only "PM and Team
   Lead must differ" is enforced), so the PM role on a project is independent of the system role.
3. **Q6 SUPERSEDED.** There is no 4-week limit any more: the POC may file any owed week from `owed-from` onward, however far back. `too_old`
   and the calendar status `missed` are gone; an old unfiled week stays `late` (fileable) and stays in "Still to file" until it is filed.
   `app.status-reports.weekly.back-weeks` is removed (a leftover value is ignored). Reminders still look only at the last two weeks.
4. **Q3 SUPERSEDED.** No Admin override filing. An Admin / Super Admin who IS the project's assigned POC still files for that project (POC is
   a project role); see open question 2.
5. No-PM fallback. When a submitted report has nobody who can decide it (no PM, PM inactive or deleted, or the PM is the one who submitted
   it) every active Admin and Super Admin (not the actor) gets an INFORMATIONAL notice, type `STATUS_REPORT_NO_PM`: "... is Pending and cannot
   be decided: project X has no active PM. Assign a PM for X." linking to `/admin/projects`, with NO decide link. The report stays Pending.
   Before, Admins got "awaiting approval" with a `/report-review` link and could decide it.
6. Frontend: Report Review and the Report pages show read-only when `canDecide` / `editable` is false (the server's answer): no Approve, Send
   back, Edit, Delete. A page-wide note says "Read-only access" when none of the queue's reports can be decided; the page stays visible for
   Admin / Super Admin. The admin Status Reports page gets a "View" link per row (opens `/report-review?report=ID[&type=weekly]`, read-only for
   them) beside the PDF / Excel downloads.

**Contradictions with earlier decisions.** (a) Q6 and Q3 above (now superseded). (b) The Phase B "Known gaps" item "an Admin can file through
the API ... UI entry point is a small follow-up" no longer applies. (c) `StatusReportPolicy` used to say "Item 11: PM or Admin decides"; now PM only.
(d) Event capacity `admin_override` is no longer written for approve / send-back / weekly filing; older rows keep it, and excuses still write it.

**Open questions (not decided, nothing invented).**
1. **Reports that nobody can decide.** If the PM submits their own report (the PM is also the POC), or the project has no PM, the report
   stays Pending for ever: Admins can no longer step in. Admins are told informationally. A Team Lead review flow, or a rule that another PM
   decides, would fix it; `canDecide` is the single place to change.
2. **"Admin cannot file", read literally.** An Admin / Super Admin who is the assigned POC keeps filing rights (POC is a project role). Read
   literally, the story would forbid that too. Confirm.
3. **Weeks before `owed-from`** remain unfileable by anyone (that was always so; no override exists to file them).
4. **Existing admin-owned weekly reports.** A Draft or Sent-back weekly report that an Admin filed under the old override is now an orphan
   the next POC filing supersedes; it can no longer be edited or submitted by that Admin (403). Check the database for any before go-live.

## Final answers (decided)

All defaults in the answer sheet at the end, with these changes:

- **Q1** The "late" label appears on the **submission side only** (the Status Report page and calendar). It is NOT added to the admin
  Status Reports list or its exports.
- **Q2(b) DECIDED.** The stored weekly period stays Monday to Friday (`period_start = period_date - 4`, V122 CHECK unchanged). Holidays
  and excuses never change the stored period; they only affect what counts as owed.
- **Q4** Only the **summary** is required. The weekly validator copies the daily validator's rules (formats, lengths, plain text) and adds
  nothing stricter.
- **Q6 (SUPERSEDED 2026-12-02 by the read-only story above: no limit now, no Admin override)** ~~The POC may file a missed week up to
  **4 weeks back**. Further back, only Admin / Super Admin may file it, as an audited override (`status_report_event`, capacity
  `admin_override`).~~ Now: the POC may file any owed week from the first owed week onward.
- **Q7** Weekly reminders go only to **the project's POC who owes the report**, never to all employees. Second step, after the rest.
  **Finding (checked in code):** there is no daily "you have not filed" reminder to copy. The status-report notifications today are
  event-driven only (`StatusReportNotifier`: submitted goes to the project's PM, else Admins and Super Admins; approved and sent back go
  to the report's owner), plus the one-time admin "Remind PMs" about a missing POC. The only scheduled reminder nearby,
  `EodReminderScheduler`, is for EODs. So weekly reminders are NEW work (a scheduler, a rule for who owes, and a dedupe record so one week
  is reminded at most once per stage), not an extension of an existing job.

Phase A (done, awaiting review) gave the Admin / Super Admin "Status Reports" page a Daily and a Weekly tab, backed by
`GET /api/admin/status-reports?type=` and `POST /api/admin/status-reports/export`, on top of V122 (proposed, not applied). The Weekly tab
is empty until Phase B lets someone submit a weekly report.

## What is already in place (so Phase B does not redo it)

- Same table, `status_report`, with `report_type` (`DAILY` | `WEEKLY`) and `period_start`. For a weekly row `period_start` = Monday,
  `period_date` = the week-ending Friday (V122 CHECKs enforce Friday and Monday + 4).
- One live report per `(project_id, report_type, period_start)` (V122 index). Every Daily query already filters `report_type = 'DAILY'`
  (`JdbcStatusReportStore`), so weekly rows cannot appear in the daily calendar, the duplicate-content check, the Daily list/counts or the
  PM review queue. Tests for this are in `StatusReportDbTest` (they need the local `_test` database to run).
- States are shared: DRAFT, SUBMITTED, APPROVED, SENT_BACK. The admin page shows them as Pending / Approved / Rejected.
- No new columns for weekly content (decision 4). If any are needed later: nullable columns on `status_report`, never a JSON column.

## 1. Service and validator changes

| Area | Change |
|---|---|
| `StatusReportService` | Add weekly create / update / delete / copy / submit beside the daily ones, keyed by type. The daily methods stay untouched; a weekly entry point must not be reachable with a daily id and vice versa (the store's `update` is already `report_type = 'DAILY'`-guarded; add the weekly twin). |
| `StatusReportStore` / `JdbcStatusReportStore` | Weekly twins of `insert` / `update` writing `report_type = 'WEEKLY'`, `period_start` = Monday, `period_date` = Friday; `liveHolder`, `liveStates`, `sameContent` get a type argument (Daily callers pass `DAILY`, unchanged behaviour). `InMemoryStatusReportStore` mirrors it. |
| Validator | A `WeeklyReportValidator` (new) beside `DailyReportValidator`: the date must be a Monday-Friday week the caller may file (see Q1), required-field list per Q4. The shared format rules (whole numbers, lengths, plain text) are reused, not copied. The TypeScript twin (`lib/statusReport/dailyValidator`) and the shared-cases test get a weekly counterpart so the two cannot drift. |
| Rules check | Duplicate-week (same project and week, live) mirrors `duplicateDay`; identical-content check compares weekly with weekly only. |
| Policy | `StatusReportPolicy` gets the weekly "who may file" answer (Q3). Review stays the project's PM, Admin and Super Admin, as for daily, unless Q5 says otherwise. |
| Audit | Same `status_report_event` rows, with the type in `detail`. |

## 2. The weekly form (frontend)

- New route `/status-report/weekly/new` and `/status-report/weekly/:id` (detail routes registered in `NAV_DETAIL_ROUTES` so they are
  governed by the "Status Report" item, as the daily ones are).
- Form built from the **existing** column set (no new fields), laid out for a week. What is in the form is Q4.
- The "Status Report" list gets a Daily / Weekly switch (same page, same filters); weekly rows are never mixed into the daily list.
- Save-as-draft, half-filled drafts, the server-side issues list and the plain-text rule behave exactly as for daily.

## 3. The weekly calendar

- A week strip per project (rows = weeks, not days): each week is approved / submitted / draft / sent back / due / missed / excused /
  holiday-week, using the same status names as `DailyReportCalendar`.
- Its own small calculator beside `DailyReportCalendar` (not a flag inside it), fed by `liveStates('WEEKLY', ...)`, the project's
  reporting-start date, holidays and excuses. What counts as missed and whether a missed week blocks the next one is Q2 / Q6.
- Excuses: today `status_report_excuse` is per day. Whether a week can be excused (and how) is Q2.

## 4. Review queue and notifier wording

- `StatusReportReviewService` / `reviewQueue`: add a type argument; the PM's "Report Review" page gets the same Daily / Weekly switch.
  Approve and send-back reuse the existing `decide` (it is type-agnostic by id and state).
- `StatusReportNotifier` / `StatusReportNotice`: every message that says "daily report" or names a day gets a weekly variant that names
  the week ("week of 23-11-2026 to 27-11-2026"). Titles and deep links point at the weekly route. The reminder / nudge wording and its
  schedule are Q7.
- The Admin page already handles both types; Escalated stays behind `app.status-reports.escalated-enabled` (off).

## 5. Tests to add with it

Validator (Java and TypeScript shared cases), service (who may file, duplicate week, window), store (type isolation both ways, concurrent
creates for one week leave exactly one), calendar, review queue, notifier wording, and the frontend form and calendar.

## 6. Rollout order

V122 applied, then backend, then frontend (the Weekly tab already works against an empty set). Phase B ships behind a flag if the answers
to Q1 and Q3 are not final.

---

## Open rules: questions to answer before any code

**Q1. Submission window.** When may a weekly report be filed for a given week? For example: from Monday of that week, or only from
Friday; and until when (the following Monday? any time, as long as it is the latest unfiled week)? Can a future week be drafted?

**Q2. Holidays and excuses.** (a) A week that is entirely holidays or On Hold: no report owed, or owed and excusable? **(b) DECIDED.** The stored weekly period stays
fixed: Monday start, Friday end, `period_start = period_date - 4` (V122 CHECK, decided). Holidays and excuses are NOT handled by changing
the stored period; they are handled in Phase B submission validation (what is owed, what may be filed, what counts as missed). What is
Resolved: the owed-or-not rule is the Q2b default in the answer sheet. (c) Does an Admin excuse a whole week (one row per week) or can the existing day-excuses cover it?

**Q3. Who may submit.** The project's Status Report POC (as for daily), the PM, or both? If the POC changed during the week, who owns it?
May an Admin / Super Admin file on behalf of a project, as with daily "admin override"?

**Q4. What is in the weekly form.** With no new fields, a weekly report can only reuse the existing columns (summary, scope, dev and QA
summary, defect counts and comments, test rows, blockers, plan items, sprint fields). Which of those does a weekly report carry, which are
required, and does "plan" mean next week's plan? Should the form pre-fill anything from that week's approved dailies (for example sum the
defect counts), or is it fully manual?

**Q5. Review.** Same reviewers and the same approve / send-back flow as daily? Can a weekly be filed while that week's dailies are still
missing or unapproved?

**Q6. Missed weeks.** Does an unfiled past week block filing the next week (as a missed day blocks the days after it today), or are weeks
independent? How far back may a missed week still be filed?

**Q7. Reminders.** Does the existing nudge / reminder job also remind about weekly reports, and when (for example Friday evening and
Monday morning)? Same recipients as daily?

**Q8. First week.** From which week does each project start owing weekly reports (its reporting-start date, the go-live date, or only
weeks after the feature ships)? Old weeks should not show as "missed".

---

## Answer sheet: recommended default for each question

Reply "all defaults" or list the numbers you want changed.

| # | Question | Recommended default | Why |
|---|---|---|---|
| Q1 | Submission window | A week may be filed from its last working day (normally Friday) until the end of the following Monday; later is still accepted but shown as late. No future weeks. | Mirrors "report when the work is done", and a late filing is better than none. |
| Q2a | All-holiday / On Hold week | No report owed; no excuse needed. | Nothing happened to report; avoids busywork for Admins. |
| Q2b | Week with some holidays or excused days (**pending your answer**) | Stored period stays Mon-Fri. Validation treats the week as owed if it has at least one working day that is not excused; the form shows which days were holidays. | Keeps your stored-period decision; the rule lives only in validation. |
| Q2c | Who excuses a week | No new table: a week is excused automatically when every working day in it is a holiday or has a day-excuse. Admin / Super Admin use the existing excuse page. | Avoids a V123 and a second excuse concept. |
| Q3 | Who may submit | The project's Status Report POC (same as daily). ~~Admin / Super Admin may file as admin override~~ (SUPERSEDED 2026-12-02: Admin / Super Admin are read-only). If the POC changed mid-week, the current POC files it. | Reuses `StatusReportPolicy` unchanged. |
| Q4 | Weekly form content | Reuse existing columns: summary (required), scope, dev and QA summary, defect counts and comments, blockers, plan (meaning next week's plan). Test rows and sprint fields optional. No pre-fill from dailies in v1. | No new fields (decision 4); pre-fill can come later without schema change. |
| Q5 | Review | Same reviewers and approve / send-back flow as daily. A weekly may be filed whatever the state of that week's dailies. | Independent reports, simplest rules. |
| Q6 | Missed weeks | Weeks are independent: a missed week does not block the next. ~~A missed week can be filed for up to 4 weeks back.~~ (SUPERSEDED 2026-12-02: no limit.) | Daily blocking exists to force order; for weekly it adds friction without value. |
| Q7 | Reminders | Reuse the existing reminder job: a reminder to the POC on Friday late afternoon and again Monday morning if still unfiled; same recipients as daily. Ship it in a second step, after submission works. | Keeps the first cut small. |
| Q8 | First owed week | The first full week after Phase B goes live; nothing before it appears as missed. | Prevents a wall of false "missed" weeks. |

---

## What was built (Phase B, 2026-12-01)

**Backend** (`statusreport/daily`, same package as the Daily code so the shared helpers stay package-private):
`WeeklyReportService` + `WeeklyReportController` (`/api/status-reports/weekly`: board, list, get, rules-check, create, update, delete, copy,
submit), `WeeklyReportValidator` (daily format rules, only summary required, Monday week, weekly wording), `WeeklyReportRules` (not_monday,
future, outside_window, not_owed, too_old, duplicate, not_open), `WeeklyReportCalendar` (statuses incl. `late` / `missed`), `WeeklySettings`,
`WeeklyReportDtos`, `WeeklyReportReminder`. Store: weekly twins in `StatusReportStore` / `JdbcStatusReportStore`, `reportType` on
`StoredReport`, review queue by type. The Daily service now treats a weekly id as "not found" (and the reverse). Notice / notifier carry a
`weekly` flag (wording and links). Review: `GET /api/status-reports/review?type=weekly`; approve / send-back are shared.

**Frontend**: `api/statusReportWeekly.ts`, `lib/statusReport/weeklyValidator.ts` (client twin), `WeeklyReportPage` (form), `WeeklyTab`
(calendar + list, the Weekly tab of the Status Report page), a `variant` on the shared fields and preview, Daily / Weekly switch on Report
Review, routes `/status-report/weekly/new` and `/status-report/weekly/:id` (governed by the existing "Status Report" nav item).

**Settings** (all in `application.yml` / environment):
| Key | Default | Meaning |
|---|---|---|
| `app.status-reports.weekly.owed-from` | `2026-12-07` | First owed week (the Monday on or after it). **Set it to the Monday after Weekly really goes live.** Earlier weeks are never owed or "missed". |
| ~~`app.status-reports.weekly.back-weeks`~~ | removed 2026-12-02 | Was the 4-week limit; there is no limit now (a leftover value is ignored). |
| `app.status-reports.weekly.reminders.enabled` | `false` | Switches the weekly reminders on. Off by default. |
| `app.status-reports.weekly.reminders.friday-at` / `monday-at` | `16:30` / `09:30` | When the two reminders go (business zone). |

**Known gaps** (not built, by design or by scope):
- ~~An Admin / Super Admin can file a weekly report through the API (audited as `admin_override`)~~ No longer true (2026-12-02): Admin / Super
  Admin are read-only, so no UI entry for an override is needed.
- No new table was added. Reminders de-duplicate on the existing notifications (`existsByUserIdAndTypeAndCreatedAtAfter`).
- "Late" is shown on the submission side only (the Weekly tab, the form, the report DTO); the admin Status Reports list and its exports
  never show it.
