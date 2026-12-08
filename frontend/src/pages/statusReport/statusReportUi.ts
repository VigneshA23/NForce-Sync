import type { CSSProperties } from 'react';
import type { CounterKey, DayStatus, ReportState, Stage } from '../../api/statusReport';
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
  submitted: 'Pending TL approval',
  escalated: 'Escalated to PM',
  draft: 'Draft',
  sent_back: 'Rejected',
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
  submitted: 'Pending',
  escalated: 'Escalated',
  previous_poc: 'Previous POC',
};

/** The order the legend lists them in. */
export const DAY_ORDER: DayStatus[] = [
  'approved', 'submitted', 'escalated', 'draft', 'sent_back', 'missed', 'due', 'excused', 'weekend', 'holiday', 'previous_poc',
];

export interface DayColors { background: string; color: string; border: string }

export const DAY_COLORS: Record<DayStatus, DayColors> = {
  approved:     { background: 'var(--day-approved-bg)', color: 'var(--day-approved-text)', border: 'transparent' },
  submitted:    { background: 'var(--day-pending-bg)',  color: 'var(--day-pending-text)',  border: 'transparent' },
  escalated:    { background: 'var(--day-pending-bg)',  color: 'var(--day-pending-text)',  border: 'var(--warn)' },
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
};

export const WEEK_SHORT: Record<WeekStatus, string> = {
  ...WEEK_LABEL,
  submitted: 'Waiting',
  previous_poc: 'Previous POC',
  holiday: 'Holiday',
  not_open: 'Not open',
  late: 'Late',
};

/** The order the legend lists them in. */
export const WEEK_ORDER: WeekStatus[] = ['approved', 'submitted', 'draft', 'sent_back', 'due', 'late', 'not_open', 'excused', 'holiday', 'previous_poc'];

export const WEEK_COLORS: Record<WeekStatus, DayColors> = {
  approved:     DAY_COLORS.approved,
  submitted:    DAY_COLORS.submitted,
  draft:        DAY_COLORS.draft,
  sent_back:    DAY_COLORS.sent_back,
  previous_poc: DAY_COLORS.previous_poc,
  due:          DAY_COLORS.due,
  late:         { background: 'var(--day-missed-bg)', color: 'var(--day-missed-text)', border: 'var(--warn)' },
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

/** The words the reviewers' pages use, the same as the EOD approvals: Pending / Approved / Rejected (the stored state stays SENT_BACK). */
export const REVIEW_STATE_LABEL: Record<ReportState, string> = {
  DRAFT: 'Draft',
  SUBMITTED: 'Pending',
  APPROVED: 'Approved',
  SENT_BACK: 'Rejected',
};

export const STATE_COLOR: Record<ReportState, string> = {
  DRAFT: 'var(--txt-mut)',
  SUBMITTED: 'var(--info)',
  APPROVED: 'var(--ok)',
  SENT_BACK: 'var(--warn)',
};

/** The counters, in the order shown. SUBMITTED here means waiting for the Team Lead; an escalated report is counted as ESCALATED. */
export const COUNTER_ORDER: CounterKey[] = ['DRAFT', 'SUBMITTED', 'ESCALATED', 'APPROVED', 'SENT_BACK'];
/** The Weekly tab's four counters (a Weekly report is not escalated), in the order shown. */export const WEEKLY_COUNTER_ORDER: ReportState[] = ['DRAFT', 'SUBMITTED', 'APPROVED', 'SENT_BACK'];

export const COUNTER_LABEL: Record<CounterKey, string> = {
  DRAFT: 'Draft',
  SUBMITTED: 'Pending TL approval',
  ESCALATED: 'Escalated to PM',
  APPROVED: 'Approved',
  SENT_BACK: 'Rejected',
};

export const COUNTER_COLOR: Record<CounterKey, string> = {
  DRAFT: 'var(--txt-mut)',
  SUBMITTED: 'var(--info)',
  ESCALATED: 'var(--warn)',
  APPROVED: 'var(--ok)',
  SENT_BACK: 'var(--risk)',
};

/** The words a person sees for where a report is in the approval (every one also carries its colour, never colour alone). */
export const STAGE_LABEL: Record<Stage, string> = {
  DRAFT: 'Draft',
  PENDING_TL: 'Pending TL approval',
  PENDING_PM: 'Pending PM approval',
  ESCALATED_PM: 'Escalated to PM',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
};

export const STAGE_COLOR: Record<Stage, string> = {
  DRAFT: 'var(--txt-mut)',
  PENDING_TL: 'var(--info)',
  PENDING_PM: 'var(--info)',
  ESCALATED_PM: 'var(--warn)',
  APPROVED: 'var(--ok)',
  REJECTED: 'var(--risk)',
};

/** The stage the server sent, or (an older server) the nearest one worked out from the state. */
export function stageOf(r: { state: ReportState; stage?: Stage }): Stage {
  if (r.stage) return r.stage;
  switch (r.state) {
    case 'APPROVED': return 'APPROVED';
    case 'SENT_BACK': return 'REJECTED';
    case 'SUBMITTED': return 'PENDING_TL';
    default: return 'DRAFT';
  }
}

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

/** The tinted note box the review pages use (a theme colour token in, a style out). */
export const noticeStyle = (color: string): CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

/** "23-11-2026" from "2026-11-23", without going through Date (no timezone shift). */
export const dmy = (iso: string) => (/^\d{4}-\d{2}-\d{2}$/.test(iso) ? `${iso.slice(8, 10)}-${iso.slice(5, 7)}-${iso.slice(0, 4)}` : iso);
