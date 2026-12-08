import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf } from './statusReport';

/**
 * The Team Lead and PM "Status Reports" list: GET /api/status-reports/scoped?role=tl|pm. The server scopes it to the projects the caller leads
 * (tl) or manages (pm), never returns a draft and answers 403 for anything else. Every text field is plain text.
 */

export type ScopedRole = 'tl' | 'pm';
/** The buckets a listed report can be in (REJECTED = sent back). */
export type ScopedBucket = 'PENDING_TL' | 'PENDING_PM' | 'ESCALATED' | 'APPROVED' | 'REJECTED';
/** The state filter; PENDING = the first three together. */
export type ScopedStateFilter = '' | 'PENDING' | 'ESCALATED' | 'APPROVED' | 'REJECTED';

export interface ScopedReportRow {
  id: number;
  projectId: number;
  projectName: string;
  pocId: number;
  pocName: string;
  /** yyyy-MM-dd */
  reportDate: string;
  state: ScopedBucket;
  submittedAt: string | null;
  decidedByName: string | null;
  /** "TL" or "PM" (or a system role for an old row). */
  decidedByRole: string | null;
  decidedAt: string | null;
  rejectionComment: string | null;
  /** The server's answer for THIS viewer: the Review button is shown only when true. */
  canDecide: boolean;
}

export interface ScopedOption { id: number; name: string }

export interface ScopedReportList {
  role: ScopedRole;
  rows: ScopedReportRow[];
  counts: Partial<Record<ScopedBucket, number>>;
  options: { projects: ScopedOption[]; pocs: ScopedOption[] };
  truncated: boolean;
}

export interface ScopedReportFilters {
  project: number | null;
  poc: number | null;
  state: ScopedStateFilter;
  from: string;
  to: string;
}

export function scopedParams(role: ScopedRole, f: ScopedReportFilters): Record<string, string | number> {
  const p: Record<string, string | number> = { role };
  if (f.project !== null) p.project = f.project;
  if (f.poc !== null) p.poc = f.poc;
  if (f.state) p.state = f.state;
  if (f.from) p.from = f.from;
  if (f.to) p.to = f.to;
  return p;
}

export const scopedReportsKey = (role: ScopedRole, f: ScopedReportFilters) => ['status-report', 'scoped', role, f] as const;

export async function fetchScopedReports(role: ScopedRole, f: ScopedReportFilters): Promise<ScopedReportList> {
  return (await api.get<ScopedReportList>('/status-reports/scoped', { params: scopedParams(role, f) })).data;
}

export function useScopedReports(role: ScopedRole, f: ScopedReportFilters, enabled = true) {
  return useQuery({
    queryKey: scopedReportsKey(role, f),
    queryFn: () => fetchScopedReports(role, f),
    placeholderData: keepPreviousData,
    enabled,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}
