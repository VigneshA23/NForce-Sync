import type { StatusAuditEntry } from '../api/adminStatusReportAudit';

/** yyyy-MM-dd to dd-MM-yyyy, as the rest of Status Report prints dates. */
function day(d: string | null): string {
  return d && /^\d{4}-\d{2}-\d{2}$/.test(d) ? `${d.slice(8, 10)}-${d.slice(5, 7)}-${d.slice(0, 4)}` : '';
}

/** The report date of an audit entry: the day (Daily), the week (Weekly), or a dash for an entry that is not about one report. */
export function reportDateOf(e: Pick<StatusAuditEntry, 'reportType' | 'periodStart' | 'periodDate'>): string {
  if (e.reportType === 'WEEKLY') return e.periodStart && e.periodDate ? `Week ${day(e.periodStart)} – ${day(e.periodDate)}` : '—';
  return day(e.periodDate) || '—';
}
