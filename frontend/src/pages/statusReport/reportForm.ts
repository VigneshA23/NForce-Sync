import { MAX_BLOCKER_ROWS, MAX_PLAN_ITEMS, MAX_TEST_ROWS, parseWhole, MAX_INT, type DailyBody } from '../../lib/statusReport/dailyValidator';

/** What the form holds while it is edited: every value is the text the person typed (the server judges it, as does the validator). */
export interface TestRowValues { module: string; planned: string; executed: string; passed: string; failed: string; blocked: string; remarks: string }
export interface DefectValues { raised: string; closed: string; open: string; critHigh: string; comments: string }
export interface BlockerValues { blocker: string; owner: string; raisedOn: string; status: string; notes: string }

export interface FormValues {
  projectId: string;
  sprint: string; sprintStart: string; sprintEnd: string; date: string;
  preparedBy: string; reviewedBy: string; status: string;
  summary: string; scope: string; devSummary: string; qaSummary: string;
  tests: TestRowValues[];
  defects: DefectValues;
  blockers: BlockerValues[];
  plan: string[];
}

export const emptyTestRow = (): TestRowValues => ({ module: '', planned: '', executed: '', passed: '', failed: '', blocked: '', remarks: '' });
export const emptyBlocker = (): BlockerValues => ({ blocker: '', owner: '', raisedOn: '', status: '', notes: '' });

/** The form the page starts with: one empty test row and one empty plan item (so the validator gives 25 to fix). */
export function emptyValues(preparedBy = '', projectId: number | null = null, date = ''): FormValues {
  return {
    projectId: projectId === null ? '' : String(projectId),
    sprint: '', sprintStart: '', sprintEnd: '', date,
    preparedBy, reviewedBy: '', status: '',
    summary: '', scope: '', devSummary: '', qaSummary: '',
    tests: [emptyTestRow()],
    defects: { raised: '', closed: '', open: '', critHigh: '', comments: '' },
    blockers: [],
    plan: [''],
  };
}

const t = (s: string | null | undefined) => s ?? '';

/** The server's stored body -> the form (nulls become empty text; the lists keep at least one row to type in). */
export function valuesFromBody(b: DailyBody, projectId: number | null): FormValues {
  const tests = (b.tests ?? []).map(r => ({
    module: t(r?.module), planned: t(r?.planned), executed: t(r?.executed), passed: t(r?.passed), failed: t(r?.failed), blocked: t(r?.blocked), remarks: t(r?.remarks),
  }));
  const plan = (b.plan ?? []).map(p => t(p));
  const d = b.defects ?? {};
  return {
    projectId: projectId === null ? '' : String(projectId),
    sprint: t(b.sprint), sprintStart: t(b.sprintStart), sprintEnd: t(b.sprintEnd), date: t(b.date),
    preparedBy: t(b.preparedBy), reviewedBy: t(b.reviewedBy), status: t(b.status),
    summary: t(b.summary), scope: t(b.scope), devSummary: t(b.devSummary), qaSummary: t(b.qaSummary),
    tests: tests.length > 0 ? tests : [emptyTestRow()],
    defects: { raised: t(d.raised), closed: t(d.closed), open: t(d.open), critHigh: t(d.critHigh), comments: t(d.comments) },
    blockers: (b.blockers ?? []).map(r => ({ blocker: t(r?.blocker), owner: t(r?.owner), raisedOn: t(r?.raisedOn), status: t(r?.status), notes: t(r?.notes) })),
    plan: plan.length > 0 ? plan : [''],
  };
}

/** The form -> what is sent (and what the validator checks). `expectedVersion` only for an edit of a saved report. */
export function bodyFromValues(v: FormValues, expectedVersion?: number): DailyBody & { expectedVersion?: number } {
  const body: DailyBody & { expectedVersion?: number } = {
    projectId: v.projectId === '' ? null : Number(v.projectId),
    sprint: v.sprint, sprintStart: v.sprintStart, sprintEnd: v.sprintEnd, date: v.date,
    preparedBy: v.preparedBy, reviewedBy: v.reviewedBy, status: v.status,
    summary: v.summary, scope: v.scope, devSummary: v.devSummary, qaSummary: v.qaSummary,
    tests: v.tests, defects: v.defects, blockers: v.blockers, plan: v.plan,
  };
  if (expectedVersion !== undefined) body.expectedVersion = expectedVersion;
  return body;
}

/**
 * The fingerprint the "unsaved changes" check compares. Prepared by and Reviewed by are left out: the server fills them in, so
 * they arriving on screen is not something the person changed.
 */
export const fingerprint = (v: FormValues) => JSON.stringify({ ...v, preparedBy: '', reviewedBy: '' });

export const canAddTestRow = (v: FormValues) => v.tests.length < MAX_TEST_ROWS;
export const canAddBlocker = (v: FormValues) => v.blockers.length < MAX_BLOCKER_ROWS;
export const canAddPlanItem = (v: FormValues) => v.plan.length < MAX_PLAN_ITEMS;

export interface TestTotals { planned: number; executed: number; passed: number; failed: number; blocked: number }

/** Column sums over the cells that hold a valid whole number (a blank or invalid cell adds nothing; the validator reports it). */
export function testTotals(rows: TestRowValues[]): TestTotals {
  const n = (s: string) => {
    const x = parseWhole(s);
    return x !== null && x >= 0 && x <= MAX_INT ? x : 0;
  };
  return rows.reduce<TestTotals>((a, r) => ({
    planned: a.planned + n(r.planned), executed: a.executed + n(r.executed), passed: a.passed + n(r.passed),
    failed: a.failed + n(r.failed), blocked: a.blocked + n(r.blocked),
  }), { planned: 0, executed: 0, passed: 0, failed: 0, blocked: 0 });
}

/**
 * "75% of planned executed", or a plain note when nothing is planned. Rounds half up with whole-number arithmetic only
 * (floor((200 * executed + planned) / (2 * planned))), the same rule as the Excel file's formula and the server, so the preview, the
 * file and the backend can never differ by a floating-point edge. Checked against statusreport/daily-totals-cases.json.
 */
export function executedSummary(totals: TestTotals): string {
  if (totals.planned <= 0) return 'No tests planned';
  return `${Math.floor((200 * totals.executed + totals.planned) / (2 * totals.planned))}% of planned executed`;
}

/** The element id a validator path points at: "tests[0].planned" -> "f-tests-0-planned". */
export const fieldId = (path: string) => `f-${path.replace(/[[\].]+/g, '-').replace(/-$/, '')}`;
