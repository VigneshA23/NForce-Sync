import type { DayStatus, ReportState } from '../../api/statusReport';
import type { WeekStatus } from '../../api/statusReportWeekly';
import { formatDate } from '../../lib/date';

/**
 * Words and colours for the native Status Report page. Colours are only theme tokens (index.css), so the dark and light themes
 * both work; the day palette reuses the Monthly Activity calendar's tokens. Every state also carries its words on screen: a
 * colour is never the only signal.
 */

export const PREVIOUS_POC_TEXT = 'Filed by a previous POC, file again';

export const DAY_LABEL: Record<DayStatus, string> = {
  approved: 'Approved',
  submitted: 'Waiting for approval',
  draft: 'Draft',
  sent_back: 'Sent back',
  previous_poc: PREVIOUS_POC_TEXT,
  holiday: 'Holiday',
  weekend: 'Weekend',
  excused: 'Excused',
  due: 'Due today',
  missed: 'Missed',
};

/** The shorter words that fit inside a day cell; the full label is always in the cell's title and accessible name. */
export const DAY_SHORT: Record<DayStatus, string> = {
  ...DAY_LABEL,
  submitted: 'Waiting',
  previous_poc: 'Previous POC',
};

/** The order the legend lists them in. */
export const DAY_ORDER: DayStatus[] = [
  'approved', 'submitted', 'draft', 'sent_back', 'missed', 'due', 'excused', 'weekend', 'holiday', 'previous_poc',
];

export interface DayColors { background: string; color: string; border: string }

export const DAY_COLORS: Record<DayStatus, DayColors> = {
  approved:     { background: 'var(--day-approved-bg)', color: 'var(--day-approved-text)', border: 'transparent' },
  submitted:    { background: 'var(--day-pending-bg)',  color: 'var(--day-pending-text)',  border: 'transparent' },
  draft:        { background: 'var(--raised2)',         color: 'var(--txt)',               border: 'var(--line2)' },
  sent_back:    { background: 'var(--day-rejected-bg)', color: 'var(--day-rejected-text)', border: 'transparent' },
  previous_poc: { background: 'var(--day-rejected-bg)', color: 'var(--day-rejected-text)', border: 'var(--warn)' },
  missed:       { background: 'var(--day-missed-bg)',   color: 'var(--day-missed-text)',   border: 'transparent' },
  due:          { background: 'var(--panel)',           color: 'var(--brand-bright)',      border: 'var(--brand-bright)' },
  excused:      { background: 'var(--day-empty-bg)',    color: 'var(--day-empty-text)',    border: 'var(--line2)' },
  weekend:      { background: 'var(--day-weekend-bg)',  color: 'var(--day-weekend-text)',  border: 'transparent' },
  holiday:      { background: 'var(--day-holiday-bg)',  color: 'var(--day-holiday-text)',  border: 'transparent' },
};

/* ---------------------------------------------------------------------------------------------- weekly calendar */

/** A week's status in words. "Late" is shown on the submission side only (never in the Admin list). */
export const WEEK_LABEL: Record<WeekStatus, string> = {
  approved: 'Approved',
  submitted: 'Waiting for approval',
  draft: 'Draft',
  sent_back: 'Sent back',
  previous_poc: PREVIOUS_POC_TEXT,
  holiday: 'Holiday week',
  excused: 'Excused',
  not_open: 'Not open yet',
  due: 'Due now',
  late: 'Late (can still be filed)',
  missed: 'Missed (only an Admin can file it)',
};

export const WEEK_SHORT: Record<WeekStatus, string> = {
  ...WEEK_LABEL,
  submitted: 'Waiting',
  previous_poc: 'Previous POC',
  holiday: 'Holiday',
  not_open: 'Not open',
  late: 'Late',
  missed: 'Missed',
};

/** The order the legend lists them in. */
export const WEEK_ORDER: WeekStatus[] = ['approved', 'submitted', 'draft', 'sent_back', 'due', 'late', 'missed', 'not_open', 'excused', 'holiday', 'previous_poc'];

export const WEEK_COLORS: Record<WeekStatus, DayColors> = {
  approved:     DAY_COLORS.approved,
  submitted:    DAY_COLORS.submitted,
  draft:        DAY_COLORS.draft,
  sent_back:    DAY_COLORS.sent_back,
  previous_poc: DAY_COLORS.previous_poc,
  due:          DAY_COLORS.due,
  late:         { background: 'var(--day-missed-bg)', color: 'var(--day-missed-text)', border: 'var(--warn)' },
  missed:       DAY_COLORS.missed,
  not_open:     { background: 'var(--day-weekend-bg)', color: 'var(--day-weekend-text)', border: 'transparent' },
  excused:      DAY_COLORS.excused,
  holiday:      DAY_COLORS.holiday,
};

export const STATE_LABEL: Record<ReportState, string> = {
  DRAFT: 'Draft',
  SUBMITTED: 'Waiting for approval',
  APPROVED: 'Approved',
  SENT_BACK: 'Sent back',
};

export const STATE_COLOR: Record<ReportState, string> = {
  DRAFT: 'var(--txt-mut)',
  SUBMITTED: 'var(--info)',
  APPROVED: 'var(--ok)',
  SENT_BACK: 'var(--warn)',
};

/** The four counters, in the order shown. */
export const COUNTER_ORDER: ReportState[] = ['DRAFT', 'SUBMITTED', 'APPROVED', 'SENT_BACK'];

/** A day of a yyyy-MM-dd string without going through Date (no timezone shift): "2026-11-05" -> "5". */
export function dayOfMonth(iso: string): string {
  return String(Number(iso.slice(8, 10)));
}

/** Where a report is shown until the editor exists (the next step): a placeholder page. */
export const reportPath = (id: number) => `/status-report/${id}`;
export const newReportPath = (projectId?: number, date?: string) => {
  const q = new URLSearchParams();
  if (projectId !== undefined) q.set('projectId', String(projectId));
  if (date) q.set('date', date);
  const s = q.toString();
  return s ? `/status-report/new?${s}` : '/status-report/new';
};

/**
 * A timestamp as a calendar day (`DD-MM-YYYY`) in the BUSINESS zone, the zone the server runs its day rules in (it sends the IANA id
 * as `businessZone`, the same way the EOD cutoff sends `zone`). The browser's zone is never used when the server named one, so a time
 * that is 26 Nov in UTC but 27 Nov in India reads 27-11-2026 for everybody. Without a usable zone it falls back to the browser's day.
 */
export function formatDayInZone(iso: string, zone?: string | null): string {
  const at = new Date(iso);
  if (Number.isNaN(at.getTime())) return '';
  if (zone) {
    try {
      const parts = new Intl.DateTimeFormat('en-GB', { timeZone: zone, day: '2-digit', month: '2-digit', year: 'numeric' }).formatToParts(at);
      const get = (t: string) => parts.find(p => p.type === t)?.value ?? '';
      return `${get('day')}-${get('month')}-${get('year')}`;
    } catch { /* an unknown zone id: use the browser's day below */ }
  }
  return formatDate(at);
}
