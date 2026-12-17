import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf } from './statusReport';
import type { ScopedOption, ScopedRole } from './scopedStatusReports';

/**
 * The "Missing status reports" tab (Team Lead and PM): GET /api/status-reports/missing and the two reminder POSTs. The server decides the scope
 * (the projects the caller leads or manages, else 403), what counts as missing, and who was already reminded today.
 */

export type MissingStatus = 'AT_RISK' | 'MISSING';

export interface MissingRow {
  projectId: number;
  projectName: string;
  pocId: number;
  pocName: string;
  designation: string | null;
  employeeCode: string | null;
  missedDays: number;
  workingDays: number;
  missedPct: number;
  status: MissingStatus;
  /** The exact missing days, yyyy-MM-dd, oldest first (the Gaps button). */
  dates: string[];
  /** When the POC was last reminded TODAY for this project; null = not yet. */
  remindedAt: string | null;
}

export interface MissingResponse {
  role: ScopedRole;
  /** The range actually used: `to` is never after today. */
  from: string;
  to: string;
  pocs: number;
  missingDays: number;
  tiles: { projectsWithGaps: number; missingDays: number; atRisk: number; missing: number };
  rows: MissingRow[];
  projects: ScopedOption[];
}

export interface MissingFilters {
  project: number | null;
  q: string;
  from: string;
  to: string;
}

export interface RemindResult { sent: number; alreadyReminded: number }

function params(role: ScopedRole, f: MissingFilters): Record<string, string | number> {
  const p: Record<string, string | number> = { role, from: f.from, to: f.to };
  if (f.project !== null) p.project = f.project;
  if (f.q.trim()) p.q = f.q.trim();
  return p;
}

export const missingKey = (role: ScopedRole, f: MissingFilters) => ['status-report', 'missing', role, f] as const;

export function useMissingStatusReports(role: ScopedRole, f: MissingFilters, enabled: boolean) {
  return useQuery({
    queryKey: missingKey(role, f),
    queryFn: async () => (await api.get<MissingResponse>('/status-reports/missing', { params: params(role, f) })).data,
    placeholderData: keepPreviousData,
    enabled,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

/** Reminds ONE project's POC. The server answers 409 when nothing is missing; a POC can be reminded again and again (SYNC-911, like Missing EOD). */
export function useRemindPoc(role: ScopedRole) {
  const qc = useQueryClient();
  return useMutation({
    // `dates` = the days picked in the Remind calendar (SYNC-874), sent comma-separated; omitted = every missing day in the range
    mutationFn: async ({ projectId, filters, dates }: { projectId: number; filters: MissingFilters; dates?: string[] }) =>
      (await api.post<RemindResult>(`/status-reports/missing/${projectId}/remind`, null, {
        params: { role, from: filters.from, to: filters.to, ...(dates && dates.length > 0 ? { dates: [...dates].sort().join(',') } : {}) },
      })).data,
    onSettled: () => { void qc.invalidateQueries({ queryKey: ['status-report', 'missing'] }); },
  });
}

/** Reminds every POC in the filtered list (the server re-runs the filters). */
export function useRemindAll(role: ScopedRole) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (filters: MissingFilters) =>
      (await api.post<RemindResult>('/status-reports/missing/remind-all', null, { params: params(role, filters) })).data,
    onSettled: () => { void qc.invalidateQueries({ queryKey: ['status-report', 'missing'] }); },
  });
}
