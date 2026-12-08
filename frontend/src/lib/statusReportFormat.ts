/** Display helpers shared by the Team Lead / PM / POC Status Report pages. Plain functions, no React. */

/** yyyy-MM-dd to dd-MM-yyyy, without going through Date (no timezone shift). */
export function formatDay(d: string | null | undefined): string {
  if (!d) return '';
  const [y, m, day] = d.split('-');
  return y && m && day ? `${day}-${m}-${y}` : d;
}

/** An instant as the exports print it: 25-11-2026 10:00 AM IST. */
export function formatIst(iso: string | null | undefined): string {
  if (!iso) return '';
  const t = new Date(iso);
  if (Number.isNaN(t.getTime())) return '';
  const text = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Kolkata', day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: true,
  }).format(t);
  return `${text.replace(/\//g, '-').replace(',', '').replace(/\b(am|pm)\b/i, m => m.toUpperCase())} IST`;
}

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];

/** "December 2026" from "2026-12-07". */
export function monthLabel(iso: string): string {
  const [y, m] = iso.split('-');
  const i = Number(m) - 1;
  return y && i >= 0 && i < 12 ? `${MONTHS[i]} ${y}` : iso;
}

/** The state names of a listed report (REJECTED = sent back). */
export const REPORT_STATE_LABEL: Record<string, string> = {
  DRAFT: 'Draft', PENDING: 'Pending', PENDING_TL: 'Pending with TL', PENDING_PM: 'Pending with PM',
  ESCALATED: 'Escalated to PM', APPROVED: 'Approved', REJECTED: 'Rejected',
};

export const REPORT_STATE_COLOR: Record<string, string> = {
  DRAFT: 'var(--txt-mut)', PENDING: 'var(--warn)', PENDING_TL: 'var(--warn)', PENDING_PM: 'var(--warn)',
  ESCALATED: '#9B6DFF', APPROVED: 'var(--ok)', REJECTED: 'var(--risk)',
};
