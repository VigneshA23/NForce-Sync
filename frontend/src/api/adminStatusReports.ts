import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf } from './statusReport';
import { downloadBlob, filenameFromResponse } from './reports';
import { toExportError } from '../lib/exportError';

/**
 * The Admin / Super Admin "Status Reports" page: GET /api/admin/status-reports?type= and POST /api/admin/status-reports/export.
 * The server decides who may call them (anyone else gets 403) and never returns a draft. Every text field is plain text.
 */

export type AdminReportType = 'daily' | 'weekly';
/**
 * The page's state names. REJECTED = sent back. A submitted report is exactly one of PENDING_TL (waiting for the Team Lead), PENDING_PM (the PM
 * decides it directly) or ESCALATED (waited past the limit, now with the PM); PENDING is the filter for those three together (a row never has it).
 */
export type AdminReportState = 'PENDING' | 'PENDING_TL' | 'PENDING_PM' | 'ESCALATED' | 'APPROVED' | 'REJECTED';

export interface AdminReportRow {
  id: number;
  projectId: number;
  projectName: string;
  tlName: string | null;
  pmName: string | null;
  pocId: number;
  pocName: string;
  /** Daily: the day (same as periodDate). Weekly: the Monday. */
  periodStart: string | null;
  /** Daily: the day. Weekly: the week-ending Friday. */
  periodDate: string | null;
  state: AdminReportState;
  decidedByName: string | null;
  decidedByRole: string | null;
  decidedAt: string | null;
  rejectionComment: string | null;
}

export interface AdminOption { id: number; name: string }

export interface AdminReportList {
  type: AdminReportType;
  rows: AdminReportRow[];
  /** Per state for the current filters, ignoring the state filter itself; PENDING is the three pending buckets, ALL the sum of every bucket. */
  counts: Partial<Record<AdminReportState | 'ALL', number>>;
  options: { projects: AdminOption[]; pocs: AdminOption[]; tls: AdminOption[]; pms: AdminOption[] };
  /** The list hit the server's row ceiling and was cut off. */
  truncated: boolean;
  /** The most reports one download may hold. */
  exportLimit: number;
}

export interface AdminReportFilters {
  project: number | null;
  poc: number | null;
  tl: number | null;
  pm: number | null;
  state: AdminReportState | '';
  /** Only reports submitted today (business zone). While on, the date range is not used: the server ignores it and the page clears it. */
  submittedToday: boolean;
  from: string;
  to: string;
  q: string;
}

export const EMPTY_ADMIN_FILTERS: AdminReportFilters = { project: null, poc: null, tl: null, pm: null, state: '', from: '', to: '', q: '', submittedToday: false };

/** The query-string / body form of the filters: only what is set. */
export function filterParams(f: AdminReportFilters): Record<string, string | number | boolean> {
  const p: Record<string, string | number | boolean> = {};
  if (f.project !== null) p.project = f.project;
  if (f.poc !== null) p.poc = f.poc;
  if (f.tl !== null) p.tl = f.tl;
  if (f.pm !== null) p.pm = f.pm;
  if (f.state) p.state = f.state;
  if (f.from) p.from = f.from;
  if (f.to) p.to = f.to;
  if (f.q.trim()) p.q = f.q.trim();
  if (f.submittedToday) p.submittedToday = true;
  return p;
}

export const adminReportsKey = (type: AdminReportType, f: AdminReportFilters) => ['status-report', 'admin', type, f] as const;

export async function fetchAdminReports(type: AdminReportType, f: AdminReportFilters): Promise<AdminReportList> {
  return (await api.get<AdminReportList>('/admin/status-reports', { params: { type, ...filterParams(f) } })).data;
}

export function useAdminReports(type: AdminReportType, f: AdminReportFilters) {
  return useQuery({
    queryKey: adminReportsKey(type, f),
    queryFn: () => fetchAdminReports(type, f),
    placeholderData: keepPreviousData,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

export type ExportFormat = 'pdf' | 'xlsx';
/** report = one report, selection = the ticked ones, filter = everything the current filters match. */
export type ExportScope = 'report' | 'selection' | 'filter';

export async function exportAdminReports(
  type: AdminReportType, format: ExportFormat, scope: ExportScope, reportIds: number[], f: AdminReportFilters,
): Promise<void> {
  const body = {
    type, format, scope,
    reportIds: scope === 'filter' ? undefined : reportIds,
    // The same filters the list sent; the server re-runs them and never trusts the page's own count.
    filters: scope === 'filter' ? filterParams(f) : undefined,
  };
  const response = await api.post('/admin/status-reports/export', body, { responseType: 'blob' })
    .catch(async (err: unknown) => { throw await toExportError(err); });
  downloadBlob(response.data as Blob, filenameFromResponse(response.headers['content-disposition'], `status-reports_${type}.${format}`));
}

// ── Status summary (Daily tab only): the tiles above the filters ────────────────────────────────────────────────

/** GET /api/admin/status-reports/summary. Counting only. `asOf` is an instant; `zone` is the business zone ("Asia/Kolkata"). */
export interface AdminSummary {
  asOf: string;
  zone: string;
  /** False on a weekend or a company holiday: nothing is owed, so Missing today is 0. */
  workingDay: boolean;
  submittedToday: number;
  /** The three pending counts together. */
  pending: number;
  pendingWithTl: number;
  pendingWithPm: number;
  escalated: number;
  approved: number;
  rejected: number;
  missingToday: number;
}

export interface AdminMissingProject { projectId: number; projectName: string; pocId: number; pocName: string; tlName: string | null; pmName: string | null }

/** GET /api/admin/status-reports/missing-today: a missing report has no row, so the projects that owe one are its list. */
export interface AdminMissingToday { asOf: string; zone: string; workingDay: boolean; projects: AdminMissingProject[] }

/**
 * What the summary is asked: the SAME filters as the list (so each tile equals the list it opens) minus the state and "submitted
 * today", which are what the tiles themselves choose between.
 */
export function summaryParams(f: AdminReportFilters): Record<string, string | number | boolean> {
  const p = filterParams({ ...f, state: '', submittedToday: false });
  return { type: 'daily', ...p };
}

/** Missing today honours the project, POC, Team Lead and PM filters only (no date range, no search, no state). */
export function missingParams(f: AdminReportFilters): Record<string, string | number> {
  const p: Record<string, string | number> = { type: 'daily' };
  if (f.project !== null) p.project = f.project;
  if (f.poc !== null) p.poc = f.poc;
  if (f.tl !== null) p.tl = f.tl;
  if (f.pm !== null) p.pm = f.pm;
  return p;
}

export const adminSummaryKey = (f: AdminReportFilters) => ['status-report', 'admin', 'summary', summaryParams(f)] as const;
export const adminMissingKey = (f: AdminReportFilters) => ['status-report', 'admin', 'missing-today', missingParams(f)] as const;

export function useAdminSummary(f: AdminReportFilters, enabled: boolean) {
  return useQuery({
    queryKey: adminSummaryKey(f),
    queryFn: async () => (await api.get<AdminSummary>('/admin/status-reports/summary', { params: summaryParams(f) })).data,
    enabled,
    placeholderData: keepPreviousData,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

/** Only fetched while the Missing today tile is open. */
export function useAdminMissingToday(f: AdminReportFilters, enabled: boolean) {
  return useQuery({
    queryKey: adminMissingKey(f),
    queryFn: async () => (await api.get<AdminMissingToday>('/admin/status-reports/missing-today', { params: missingParams(f) })).data,
    enabled,
    placeholderData: keepPreviousData,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}
