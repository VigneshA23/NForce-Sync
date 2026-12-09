import {
  MAX_SPRINT_DAYS, S_BLOCKERS, S_DETAILS, S_SUMMARY, S_TESTS, formatIssues as dailyFormatIssues, isBlank, parseDate,
  type DailyBody, type DailyIssue,
} from './dailyValidator';

/**
 * A TypeScript copy of the server's WeeklyReportValidator (backend statusreport/daily). The SERVER stays authoritative and
 * re-validates every save and submit; this copy only lets the form show "N to fix before submitting" while typing.
 *
 * Decided: the Daily Report's FORMAT rules apply unchanged (lengths, whole numbers, dates, the test-row and defect arithmetic); the
 * ONLY required fields are the project, the week (its Monday) and the summary; nothing stricter than daily. The week is carried in
 * `date` (path `details.date`). Issues are worded for a week ("Plan for next week"), the same table as the server's.
 */

export const W_DEFECTS = 'Defects raised this week';
export const W_PLAN = 'Plan for next week';
export const W_STATUS = 'Status this week';

/** The sections in the order the weekly form shows them. */
export const WEEKLY_SECTIONS = [S_DETAILS, S_SUMMARY, S_TESTS, W_DEFECTS, S_BLOCKERS, W_PLAN] as const;

const REWORD: [string, string][] = [
  ['Plan for tomorrow', W_PLAN], ['Defects raised today', W_DEFECTS], ['Raised today', 'Raised this week'],
  ['Closed today', 'Closed this week'], ["Today's status", W_STATUS],
];

const reword = (s: string) => REWORD.reduce((acc, [from, to]) => acc.split(from).join(to), s);

/** A Daily issue in a week's words, exactly as the server words it. */
export function rewordIssue(i: DailyIssue): DailyIssue {
  if (i.path === 'details.date' && i.label === 'Date') {
    return { ...i, label: 'Week starting', message: i.message.startsWith('Date') ? `Week starting${i.message.slice(4)}` : i.message };
  }
  return { ...i, section: reword(i.section), label: reword(i.label), message: reword(i.message) };
}

/** Day of the week for an epoch day (1970-01-01 was a Thursday): 0 = Monday. */
const weekdayIndex = (epochDay: number) => (((epochDay + 3) % 7) + 7) % 7;

/** The Monday of the week that holds this day (yyyy-MM-dd in, yyyy-MM-dd out); null when it is not a valid date. */
export function mondayOf(s: string | null | undefined): string | null {
  const d = parseDate(s);
  if (d === null) return null;
  const t = new Date((d - weekdayIndex(d)) * 86_400_000);
  return `${t.getUTCFullYear()}-${String(t.getUTCMonth() + 1).padStart(2, '0')}-${String(t.getUTCDate()).padStart(2, '0')}`;
}

export function isMonday(s: string | null | undefined): boolean {
  const d = parseDate(s);
  return d !== null && weekdayIndex(d) === 0;
}

const issue = (path: string, section: string, label: string, message: string, format: boolean): DailyIssue => ({ path, section, label, message, format });

/** Values that cannot be stored (and a week that does not start on a Monday). */
export function weeklyFormatIssues(b: DailyBody): DailyIssue[] {
  // the sprint number is the server's ("8, 9" for a week across two sprints), so the Daily "whole number" rule does not apply
  const out = dailyFormatIssues(b).filter(i => i.path !== 'details.sprint').map(rewordIssue);
  const d = parseDate(b.date);
  if (d !== null && weekdayIndex(d) !== 0) {
    const d0 = (b.date ?? '').trim();
    out.push(issue('details.date', S_DETAILS, 'Week starting', `The week must start on a Monday (${weekdayName(d0)} is not one).`, true));
  }
  return out;
}

function weekdayName(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number);
  const names = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
  const date = new Date(Date.UTC(y, m - 1, d));
  return `${names[date.getUTCDay()]} ${String(d).padStart(2, '0')}-${String(m).padStart(2, '0')}-${y}`;
}

/** Everything that refuses "Submit": the format issues plus the required fields. */
export function validateWeekly(b: DailyBody): DailyIssue[] {
  const out = weeklyFormatIssues(b);
  if (b.projectId === null || b.projectId === undefined) out.push(issue('details.project', S_DETAILS, 'Project', 'Project is required', false));
  if (isBlank(b.date)) out.push(issue('details.date', S_DETAILS, 'Week starting', 'Week starting is required', false));
  if (isBlank(b.summary)) out.push(issue('summaryBlock.summary', S_SUMMARY, 'Summary', 'Summary is required', false));
  const start = parseDate(b.sprintStart), end = parseDate(b.sprintEnd);
  if (start !== null && end !== null) {
    if (end < start) out.push(issue('details.sprintEnd', S_DETAILS, 'Sprint end', 'Sprint end cannot be before the sprint start', false));
    else if (end - start + 1 > MAX_SPRINT_DAYS) out.push(issue('details.sprintEnd', S_DETAILS, 'Sprint end', `A sprint cannot be longer than ${MAX_SPRINT_DAYS} days`, false));
  }
  return out;
}

/** The issues grouped by section, in the order the weekly form shows the sections (a section with none is left out). */
export function groupWeeklyBySection(issues: DailyIssue[]): { section: string; issues: DailyIssue[] }[] {
  const known = WEEKLY_SECTIONS as readonly string[];
  const order = [...WEEKLY_SECTIONS, ...Array.from(new Set(issues.map(i => i.section))).filter(s => !known.includes(s))];
  return order.map(section => ({ section, issues: issues.filter(i => i.section === section) })).filter(g => g.issues.length > 0);
}
