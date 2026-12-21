/**
 * A TypeScript copy of the server's DailyReportValidator (backend statusreport/daily). It exists only so the form can show "N to fix
 * before submitting" while typing: the SERVER stays authoritative and re-validates every save and submit. Both are tested against
 * the SAME shared cases (backend/src/test/resources/statusreport/daily-validator-cases.json): same issues, same order, same
 * paths, labels and messages. If you change a rule, change it in BOTH places and in that file.
 *
 * Java semantics kept on purpose: String.trim() (every char <= U+0020), String.length() (UTF-16 units, as JS), BigDecimal for
 * whole numbers ("5.0" and "1e3" count as whole), strict calendar dates.
 */

type S = string | null | undefined;

export interface TestRowBody { module?: S; planned?: S; executed?: S; passed?: S; failed?: S; blocked?: S; remarks?: S }
export interface DefectsBody { raised?: S; closed?: S; open?: S; critHigh?: S; comments?: S }
export interface BlockerRowBody { blocker?: S; owner?: S; raisedOn?: S; status?: S; notes?: S }

/** What the form sends and the server stores (every scalar a string, so a half-typed value is an issue, not an error). */
export interface DailyBody {
  projectId?: number | null;
  sprint?: S; sprintStart?: S; sprintEnd?: S; date?: S;
  preparedBy?: S; reviewedBy?: S; status?: S;
  summary?: S; scope?: S; devSummary?: S; qaSummary?: S;
  tests?: (TestRowBody | null)[] | null;
  defects?: DefectsBody | null;
  blockers?: (BlockerRowBody | null)[] | null;
  plan?: S[] | null;
  expectedVersion?: number | null;
}

/** `format` true = a value that cannot be stored (refuses even a draft); false = only "not finished" (refuses the submit). */
export interface DailyIssue { path: string; section: string; label: string; message: string; format: boolean }

export const S_DETAILS = 'Details';
export const S_SUMMARY = 'Summary';
export const S_TESTS = 'Test execution';
export const S_DEFECTS = 'Defects raised today';
export const S_BLOCKERS = 'Blockers';
export const S_PLAN = 'Plan for tomorrow';

/** The sections in the order the panel and the form show them. */
export const SECTIONS = [S_DETAILS, S_SUMMARY, S_TESTS, S_DEFECTS, S_BLOCKERS, S_PLAN] as const;

export const MAX_SHORT = 200;
export const MAX_LONG = 4000;
export const MAX_ITEM = 500;
export const MAX_INT = 10_000_000;
export const MAX_TEST_ROWS = 40;
export const MAX_BLOCKER_ROWS = 20;
export const MAX_PLAN_ITEMS = 12;
export const MAX_SPRINT_DAYS = 60;
export const MAX_SPRINT_TEXT = 40;

export const STATUSES = ['Green', 'Amber', 'Red'] as const;
export const BLOCKER_STATUSES = ['Open', 'In progress', 'Resolved'] as const;

/* ------------------------------------------------------------------------------------------------ helpers */

/** Java's String.trim(): removes every leading and trailing char <= U+0020. */
export function javaTrim(s: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && s.charCodeAt(a) <= 0x20) a++;
  while (b > a && s.charCodeAt(b - 1) <= 0x20) b--;
  return s.slice(a, b);
}

export function isBlank(s: S): boolean {
  return s === null || s === undefined || javaTrim(s).length === 0;
}

const isLeap = (y: number) => (y % 4 === 0 && y % 100 !== 0) || y % 400 === 0;
const daysIn = (y: number, m: number) => [31, isLeap(y) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][m - 1];

/** Days since 1970-01-01 in the proleptic Gregorian calendar (the same one java.time uses). */
function epochDay(y: number, m: number, d: number): number {
  const yy = m <= 2 ? y - 1 : y;
  const era = Math.floor(yy / 400);
  const yoe = yy - era * 400;
  const doy = Math.floor((153 * (m + (m > 2 ? -3 : 9)) + 2) / 5) + d - 1;
  const doe = yoe * 365 + Math.floor(yoe / 4) - Math.floor(yoe / 100) + doy;
  return era * 146097 + doe - 719468;
}

/** "2026-11-26" -> its epoch day; anything else (including 2026-02-30) -> null. */
export function parseDate(s: S): number | null {
  if (s === null || s === undefined) return null;
  const t = javaTrim(s);
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(t);
  if (!m) return null;
  const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
  if (mo < 1 || mo > 12 || d < 1 || d > daysIn(y, mo)) return null;
  return epochDay(y, mo, d);
}

/** "3" or "Sprint 3" -> 3; anything else (0, 1000, words) -> null. */
export function parseSprint(s: S): number | null {
  if (s === null || s === undefined) return null;
  const m = /^[ \t\n\v\f\r]*(?:sprint[ \t\n\v\f\r]*)?(\d{1,3})[ \t\n\v\f\r]*$/i.exec(s);   // Java's \s
  if (!m) return null;
  const n = Number(m[1]);
  return n > 0 ? n : null;
}

/** A whole number as typed ("5", "5.0", " 7 ", "1e3") -> the number; null when it is not one (BigDecimal's rules). */
export function parseWhole(s: S): number | null {
  if (isBlank(s)) return null;
  const t = javaTrim(s as string);
  const m = /^([+-]?)(\d*)(?:\.(\d*))?(?:[eE]([+-]?\d+))?$/.exec(t);
  if (!m) return null;
  const intPart = m[2] ?? '';
  const frac = m[3] ?? '';
  if (intPart.length === 0 && frac.length === 0) return null;   // "", ".", "e5" are not numbers
  const exp = m[4] === undefined ? 0 : Number(m[4]);
  const unscaled = (intPart + frac).replace(/^0+/, '');
  if (unscaled.length === 0) return 0;                           // zero in any spelling
  const trailingZeros = unscaled.length - unscaled.replace(/0+$/, '').length;
  const scale = frac.length - exp - trailingZeros;               // scale after stripTrailingZeros
  if (scale > 0) return null;                                    // has a fractional part
  const magnitude = Number(`${intPart || '0'}.${frac || '0'}e${exp}`);
  if (!Number.isFinite(magnitude) || magnitude > 1_000_000_000_000) return null;
  return m[1] === '-' ? -magnitude : magnitude;
}

/** The cell's number when it is a valid whole number in range; null when blank or invalid (those are reported separately). */
function valid(s: S): number | null {
  const n = parseWhole(s);
  return n !== null && n >= 0 && n <= MAX_INT ? n : null;
}

/* ------------------------------------------------------------------------------------------------ the rules */

export function formatIssues(b: DailyBody): DailyIssue[] {
  return validate(b).filter(i => i.format);
}

export function validate(b: DailyBody): DailyIssue[] {
  const out: DailyIssue[] = [];

  // ---- Details
  if (b.projectId === null || b.projectId === undefined) add(out, 'details.project', S_DETAILS, 'Project', 'Project is required', false);
  requiredText(out, 'details.sprint', S_DETAILS, 'Sprint number', b.sprint, MAX_SPRINT_TEXT, 'Sprint number');
  if (!isBlank(b.sprint) && parseSprint(b.sprint) === null) {
    add(out, 'details.sprint', S_DETAILS, 'Sprint number', 'Sprint number must be a whole number such as 3', true);
  }
  requiredDate(out, 'details.sprintStart', S_DETAILS, 'Sprint start', b.sprintStart);
  requiredDate(out, 'details.sprintEnd', S_DETAILS, 'Sprint end', b.sprintEnd);
  requiredDate(out, 'details.date', S_DETAILS, 'Date', b.date);
  requiredText(out, 'details.preparedBy', S_DETAILS, 'Prepared by', b.preparedBy, MAX_SHORT, 'Prepared by');
  requiredText(out, 'details.reviewedBy', S_DETAILS, 'Reviewed by', b.reviewedBy, MAX_SHORT, 'Reviewed by');
  if (isBlank(b.status)) {
    add(out, 'details.status', S_DETAILS, "Today's status", "Today's status is required", false);
  } else if (!(STATUSES as readonly string[]).includes(javaTrim(b.status as string))) {
    add(out, 'details.status', S_DETAILS, "Today's status", "Today's status must be one of: Green, Amber, Red", true);
  }

  // ---- Summary block
  requiredText(out, 'summaryBlock.summary', S_SUMMARY, 'Summary', b.summary, MAX_LONG, 'Summary');
  requiredText(out, 'summaryBlock.scope', S_SUMMARY, 'Scope', b.scope, MAX_LONG, 'Scope');
  requiredText(out, 'summaryBlock.devSummary', S_SUMMARY, 'Dev Summary', b.devSummary, MAX_LONG, 'Dev Summary');
  requiredText(out, 'summaryBlock.qaSummary', S_SUMMARY, 'QA Summary', b.qaSummary, MAX_LONG, 'QA Summary');

  // ---- Test execution (free rows, at least one)
  const tests = b.tests ?? [];
  if (tests.length === 0) add(out, 'tests', S_TESTS, S_TESTS, 'Test execution: add at least 1 row', false);
  if (tests.length > MAX_TEST_ROWS) add(out, 'tests', S_TESTS, S_TESTS, `Test execution: at most ${MAX_TEST_ROWS} rows`, true);
  tests.forEach((r, i) => checkTestRow(out, i, r ?? {}));

  // ---- Defects raised today (one fixed row labelled "Count"; required)
  const d = b.defects ?? {};
  const dl = 'Count';
  wholeCell(out, 'defects[0].raised', S_DEFECTS, 'Raised today', d.raised, dl, true);
  wholeCell(out, 'defects[0].closed', S_DEFECTS, 'Closed today', d.closed, dl, true);
  wholeCell(out, 'defects[0].open', S_DEFECTS, 'Open now', d.open, dl, true);
  wholeCell(out, 'defects[0].critHigh', S_DEFECTS, 'Critical / High open', d.critHigh, dl, true);
  textCell(out, 'defects[0].comments', S_DEFECTS, 'Comments', d.comments, dl, MAX_SHORT, true);
  const open = isBlank(d.open) ? null : parseWhole(d.open);
  const ch = isBlank(d.critHigh) ? null : parseWhole(d.critHigh);
  if (open !== null && ch !== null && ch > open) {
    add(out, 'defects[0].critHigh', S_DEFECTS, S_DEFECTS, `Critical / High open (${ch}) cannot exceed Open now (${open})`, true);
  }

  // ---- Blockers (optional section; a row that exists must be complete)
  const blockers = b.blockers ?? [];
  if (blockers.length > MAX_BLOCKER_ROWS) add(out, 'blockers', S_BLOCKERS, S_BLOCKERS, `Blockers: at most ${MAX_BLOCKER_ROWS} rows`, true);
  blockers.forEach((row, i) => {
    const r = row ?? {};
    const rl = `Row ${i + 1}`;
    const p = `blockers[${i}].`;
    textCell(out, p + 'blocker', S_BLOCKERS, 'Blocker', r.blocker, rl, MAX_SHORT, true);
    textCell(out, p + 'owner', S_BLOCKERS, 'Owner', r.owner, rl, MAX_SHORT, true);
    if (isBlank(r.raisedOn)) requiredCell(out, p + 'raisedOn', S_BLOCKERS, 'Raised on', rl);
    else if (parseDate(r.raisedOn) === null) add(out, p + 'raisedOn', S_BLOCKERS, label(S_BLOCKERS, rl, 'Raised on'), `Raised on must be a valid date (${rl})`, true);
    if (isBlank(r.status)) requiredCell(out, p + 'status', S_BLOCKERS, 'Status', rl);
    else if (!(BLOCKER_STATUSES as readonly string[]).includes(javaTrim(r.status as string))) add(out, p + 'status', S_BLOCKERS, label(S_BLOCKERS, rl, 'Status'), `Status has an invalid choice (${rl})`, true);
    textCell(out, p + 'notes', S_BLOCKERS, 'Notes', r.notes, rl, MAX_SHORT, true);
  });

  // ---- Plan for tomorrow (a required list)
  const plan = (b.plan ?? []).filter(x => !isBlank(x)).map(x => javaTrim(x as string));
  if (plan.length === 0) add(out, 'plan', S_PLAN, S_PLAN, 'Plan for tomorrow: add at least one item', false);
  if (plan.length > MAX_PLAN_ITEMS) add(out, 'plan', S_PLAN, S_PLAN, `Plan for tomorrow: at most ${MAX_PLAN_ITEMS} items`, true);
  plan.forEach((item, i) => {
    if (item.length > MAX_ITEM) add(out, `plan[${i}]`, S_PLAN, S_PLAN, `Plan for tomorrow item ${i + 1} is too long (max ${MAX_ITEM} characters)`, true);
    if (item.indexOf('\u0000') >= 0) add(out, `plan[${i}]`, S_PLAN, S_PLAN, `Plan for tomorrow item ${i + 1} contains an invalid character`, true);
  });

  sprintDates(out, b);
  return out;
}

/** The issues grouped by section, in the order the form shows the sections (a section with none is left out). */
export function groupBySection(issues: DailyIssue[]): { section: string; issues: DailyIssue[] }[] {
  const known = SECTIONS as readonly string[];
  const order = [...SECTIONS, ...Array.from(new Set(issues.map(i => i.section))).filter(s => !known.includes(s))];
  return order.map(section => ({ section, issues: issues.filter(i => i.section === section) })).filter(g => g.issues.length > 0);
}

/* ------------------------------------------------------------------------------------------ rule pieces */

function checkTestRow(out: DailyIssue[], i: number, r: TestRowBody): void {
  const rl = `Row ${i + 1}`;
  const p = `tests[${i}].`;
  textCell(out, p + 'module', S_TESTS, 'Module', r.module, rl, MAX_SHORT, true);
  wholeCell(out, p + 'planned', S_TESTS, 'Planned', r.planned, rl, true);
  wholeCell(out, p + 'executed', S_TESTS, 'Executed', r.executed, rl, true);
  wholeCell(out, p + 'passed', S_TESTS, 'Passed', r.passed, rl, true);
  wholeCell(out, p + 'failed', S_TESTS, 'Failed', r.failed, rl, true);
  wholeCell(out, p + 'blocked', S_TESTS, 'Blocked', r.blocked, rl, true);
  textCell(out, p + 'remarks', S_TESTS, 'Remarks', r.remarks, rl, MAX_SHORT, true);

  const planned = valid(r.planned), executed = valid(r.executed);
  const passed = valid(r.passed), failed = valid(r.failed), blocked = valid(r.blocked);
  if (planned !== null && executed !== null && executed > planned) {
    add(out, p + 'executed', S_TESTS, S_TESTS, `Executed (${executed}) cannot exceed Planned (${planned}) in ${rl}`, true);
  }
  if (executed !== null && passed !== null && failed !== null && blocked !== null && passed + failed + blocked > executed) {
    add(out, p + 'passed', S_TESTS, S_TESTS, `Passed + Failed + Blocked (${passed + failed + blocked}) cannot exceed Executed (${executed}) in ${rl}`, true);
  } else if (executed !== null && passed !== null && failed !== null && blocked !== null && passed + failed + blocked < executed) {
    // SYNC-928: every executed test has an outcome. Not a stored-value (format) rule: a draft may be saved mid-typing, a submit may not.
    add(out, p + 'passed', S_TESTS, S_TESTS, `Passed + Failed + Blocked (${passed + failed + blocked}) must equal Executed (${executed}) in ${rl}`, false);
  }
}

function sprintDates(out: DailyIssue[], b: DailyBody): void {
  const start = parseDate(b.sprintStart), end = parseDate(b.sprintEnd), date = parseDate(b.date);
  if (start !== null && end !== null) {
    if (end < start) {
      add(out, 'details.sprintEnd', S_DETAILS, 'Sprint end', 'Sprint end cannot be before the sprint start', false);
    } else if (end - start + 1 > MAX_SPRINT_DAYS) {
      add(out, 'details.sprintEnd', S_DETAILS, 'Sprint end', `A sprint cannot be longer than ${MAX_SPRINT_DAYS} days`, false);
    }
  }
  if (start !== null && date !== null && date < start) {
    add(out, 'details.date', S_DETAILS, 'Date', 'This report is dated before the sprint starts. Check the sprint number and dates', false);
  } else if (end !== null && date !== null && date > end && (start === null || end >= start)) {
    // SYNC-766: the report's day must fall inside the sprint (both ends included). Skipped when the range itself is already refused.
    add(out, 'details.date', S_DETAILS, 'Date', 'This report is dated after the sprint ends. Check the sprint number and dates', false);
  }
}

function requiredText(out: DailyIssue[], path: string, section: string, lbl: string, v: S, max: number, name: string): void {
  if (isBlank(v)) {
    add(out, path, section, lbl, `${name} is required`, false);
    return;
  }
  const s = javaTrim(v as string);
  if (s.length > max) add(out, path, section, lbl, `${name} is too long (max ${max} characters)`, true);
  if (s.indexOf('\u0000') >= 0) add(out, path, section, lbl, `${name} contains an invalid character`, true);
}

function requiredDate(out: DailyIssue[], path: string, section: string, lbl: string, v: S): void {
  if (isBlank(v)) add(out, path, section, lbl, `${lbl} is required`, false);
  else if (parseDate(v) === null) add(out, path, section, lbl, `${lbl} must be a valid date`, true);
}

function label(section: string, rowLabel: string, col: string): string {
  return `${section} / ${rowLabel} / ${col}`;
}

function requiredCell(out: DailyIssue[], path: string, section: string, col: string, rowLabel: string): void {
  add(out, path, section, label(section, rowLabel, col), `${col} is required (${section}, ${rowLabel})`, false);
}

function wholeCell(out: DailyIssue[], path: string, section: string, col: string, v: S, rowLabel: string, required: boolean): void {
  if (isBlank(v)) {
    if (required) requiredCell(out, path, section, col, rowLabel);
    return;
  }
  const n = parseWhole(v);
  if (n === null || n < 0 || n > MAX_INT) {
    add(out, path, section, label(section, rowLabel, col), `${col} must be a whole number of 0 or more (${rowLabel})`, true);
  }
}

function textCell(out: DailyIssue[], path: string, section: string, col: string, v: S, rowLabel: string, max: number, required: boolean): void {
  if (isBlank(v)) {
    if (required) requiredCell(out, path, section, col, rowLabel);
    return;
  }
  const s = v as string;
  if (javaTrim(s).length > max) add(out, path, section, label(section, rowLabel, col), `${col} is too long (${rowLabel})`, true);
  if (s.indexOf('\u0000') >= 0) add(out, path, section, label(section, rowLabel, col), `${col} contains an invalid character (${rowLabel})`, true);
}

function add(out: DailyIssue[], path: string, section: string, lbl: string, message: string, format: boolean): void {
  out.push({ path, section, label: lbl, message, format });
}
