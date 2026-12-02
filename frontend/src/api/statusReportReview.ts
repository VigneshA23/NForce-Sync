import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf, type ReportState } from './statusReport';

/**
 * The reviewers' side of the native Status Report: the queue, approve, send back (backend /api/status-reports/review, /{id}/approve,
 * /{id}/send-back) and the Admin / Super Admin "excuse" endpoints. The server decides who may do what: a 403 is an answer, not a glitch.
 * Every text field is plain text.
 */

export type ReviewState = Extract<ReportState, 'SUBMITTED' | 'APPROVED' | 'SENT_BACK'>;

/** The longest comment a send-back may carry (the server answers 422 beyond this). */
export const MAX_SEND_BACK_COMMENT = 1000;
/** The longest reason an excuse may carry. */
export const MAX_EXCUSE_REASON = 500;
/** The most rows the server's review queue returns (a LIMIT in JdbcStatusReportStore.reviewQueue; the response carries no flag, so a list this long may be cut off). */
export const REVIEW_QUEUE_LIMIT = 500;

export interface ReviewRowDto {
  id: number;
  projectId: number;
  projectName: string;
  ownerId: number;
  ownerName: string;
  state: ReviewState;
  /** The day for a Daily report; the week-ending Friday for a Weekly one. */
  periodDate: string | null;
  /** The day for a Daily report; the week's Monday for a Weekly one. */
  periodStart?: string | null;
  reportType?: 'DAILY' | 'WEEKLY';
  title: string;
  updatedAt: string;
  /** False for a Team Lead (read-only), for the owner and for anyone who may not decide. */
  canDecide: boolean;
}

/** {@code type}: which queue (the default is daily). */
export interface ReviewFilters { state: ReviewState | ''; projectId: number | null; q: string; type?: 'daily' | 'weekly' }

const retryUnlessForbidden = (count: number, err: unknown) => httpStatusOf(err) !== 403 && count < 1;

export const REVIEW_KEY = ['status-report', 'review'] as const;

export async function fetchReviewQueue(f: ReviewFilters): Promise<ReviewRowDto[]> {
  const params: Record<string, string | number> = {};
  if (f.type === 'weekly') params.type = 'weekly';   // daily stays the server's default: the daily request is unchanged
  if (f.state) params.state = f.state;
  if (f.projectId !== null) params.projectId = f.projectId;
  if (f.q) params.q = f.q;
  return (await api.get<ReviewRowDto[]>('/status-reports/review', { params })).data;
}

export function useReviewQueue(f: ReviewFilters) {
  return useQuery({
    queryKey: [...REVIEW_KEY, f.type ?? 'daily', f.state, f.projectId, f.q],
    queryFn: () => fetchReviewQueue(f),
    retry: retryUnlessForbidden,
  });
}

export async function approveReport(id: number, expectedVersion: number): Promise<void> {
  await api.post(`/status-reports/${id}/approve`, { expectedVersion });
}

export async function sendBackReport(id: number, expectedVersion: number, comment: string): Promise<void> {
  await api.post(`/status-reports/${id}/send-back`, { expectedVersion, comment });
}

/* ------------------------------------------------------------------------------------------------- excuses */

export interface ExcuseDto {
  date: string;
  reason: string;
  excusedBy: number;
  excusedByName: string;
  createdAt: string | null;
}

export const excusesKey = (projectId: number | null) => ['status-report', 'excuses', projectId] as const;

export async function fetchExcuses(projectId: number): Promise<ExcuseDto[]> {
  return (await api.get<ExcuseDto[]>('/admin/status-report-excuses', { params: { projectId } })).data;
}

export async function addExcuse(projectId: number, date: string, reason: string): Promise<ExcuseDto> {
  return (await api.post<ExcuseDto>('/admin/status-report-excuses', { projectId, date, reason })).data;
}

export async function removeExcuse(projectId: number, date: string): Promise<void> {
  await api.delete('/admin/status-report-excuses', { params: { projectId, date } });
}

/** The excuses of one project from its first owed day to today. */
export function useExcuses(projectId: number | null) {
  return useQuery({
    queryKey: excusesKey(projectId),
    queryFn: () => fetchExcuses(projectId as number),
    enabled: projectId !== null,
    retry: retryUnlessForbidden,
  });
}

export function useAddExcuse() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { projectId: number; date: string; reason: string }) => addExcuse(v.projectId, v.date, v.reason),
    onSuccess: (_d, v) => { void qc.invalidateQueries({ queryKey: excusesKey(v.projectId) }); },
  });
}

export function useRemoveExcuse() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { projectId: number; date: string }) => removeExcuse(v.projectId, v.date),
    onSuccess: (_d, v) => { void qc.invalidateQueries({ queryKey: excusesKey(v.projectId) }); },
  });
}
