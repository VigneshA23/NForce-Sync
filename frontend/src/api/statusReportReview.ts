import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';
import type { DailyBody } from '../lib/statusReport/dailyValidator';
import { httpStatusOf, type ReportState } from './statusReport';

/**
 * The reviewers' side of the native Status Report: the queue, approve, send back (backend /api/status-reports/review, /{id}/approve,
 * /{id}/send-back) and the Admin / Super Admin "excuse" endpoints. The server decides who may do what: a 403 is an answer, not a glitch.
 * Every text field is plain text.
 */

export type ReviewState = Extract<ReportState, 'SUBMITTED' | 'APPROVED' | 'SENT_BACK'>;

/** The shortest and the longest comment a rejection may carry (the server answers 422 outside these, counting the trimmed text). */
export const MIN_REJECT_COMMENT = 5;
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
  /** True for the report's approver (the Team Lead, or the PM once it escalated); false for the owner and for anyone who only reads. */
  canDecide: boolean;
  /** When the POC sent it for approval (an older server omits these four). */
  submittedAt?: string | null;
  /** True once it waited past the limit and the PM may decide it too. */
  escalated?: boolean;
  decidedByName?: string | null;
  decidedAt?: string | null;
  /** The Team Lead the report was waiting on; sent only for a pending escalated report. */
  approverName?: string | null;
  /** How many versions the report has: 1 until it is rejected, then one more for each rejection (the earlier ones are kept). */
  versionCount?: number;
}

/** {@code type}: which queue (the default is daily). {@code from} / {@code to}: report days, yyyy-MM-dd, both ends included. */
export interface ReviewFilters {
  state: ReviewState | ''; projectId: number | null; q: string; type?: 'daily' | 'weekly'; from?: string | null; to?: string | null;
}

const retryUnlessForbidden = (count: number, err: unknown) => httpStatusOf(err) !== 403 && count < 1;

export const REVIEW_KEY = ['status-report', 'review'] as const;

export async function fetchReviewQueue(f: ReviewFilters): Promise<ReviewRowDto[]> {
  const params: Record<string, string | number> = {};
  if (f.type === 'weekly') params.type = 'weekly';   // daily stays the server's default: the daily request is unchanged
  if (f.state) params.state = f.state;
  if (f.projectId !== null) params.projectId = f.projectId;
  if (f.q) params.q = f.q;
  if (f.from) params.from = f.from;
  if (f.to) params.to = f.to;
  return (await api.get<ReviewRowDto[]>('/status-reports/review', { params })).data;
}

export function useReviewQueue(f: ReviewFilters) {
  return useQuery({
    queryKey: [...REVIEW_KEY, f.type ?? 'daily', f.state, f.projectId, f.q, f.from ?? null, f.to ?? null],
    queryFn: () => fetchReviewQueue(f),
    retry: retryUnlessForbidden,
  });
}

/** How often the sidebar badge asks again (the same rhythm as the EOD approvals badge). */
const BADGE_REFRESH_MS = 10_000;

/**
 * The sidebar badge for Status Report approvals: how many reports of this type are waiting for THIS person to decide (pending and
 * decidable by them, so a Project Manager is not counted a report the Team Lead still holds). It reads the same unfiltered queue (same query
 * key) as the approvals page, so the badge and the page share one request and can never disagree. 0 when off, loading, or refused (403).
 */
export function useStatusReportPendingCount(enabled: boolean, type: 'daily' | 'weekly' = 'daily'): number {
  return useQuery({
    queryKey: [...REVIEW_KEY, type, '', null, '', null, null],
    queryFn: () => fetchReviewQueue({ state: '', projectId: null, q: '', type }),
    enabled,
    select: rows => rows.filter(r => r.state === 'SUBMITTED' && r.canDecide).length,
    retry: retryUnlessForbidden,
    staleTime: BADGE_REFRESH_MS,
    refetchInterval: BADGE_REFRESH_MS,
    refetchIntervalInBackground: true,
  }).data ?? 0;
}

export async function approveReport(id: number, expectedVersion: number): Promise<void> {
  await api.post(`/status-reports/${id}/approve`, { expectedVersion });
}

export async function sendBackReport(id: number, expectedVersion: number, comment: string): Promise<void> {
  await api.post(`/status-reports/${id}/send-back`, { expectedVersion, comment });
}

/* ------------------------------------------------------------------------------------------------- history */

/** One line of a report's history. SEND_BACK is shown to people as "Rejected"; {@code detail} carries a rejection's full comment. */
export interface HistoryItemDto {
  action: 'SUBMIT' | 'ESCALATE' | 'APPROVE' | 'SEND_BACK' | 'TAKEOVER' | string;
  actorName: string;
  capacity: string | null;
  detail: string | null;
  at: string | null;
}

export async function fetchReportHistory(id: number): Promise<HistoryItemDto[]> {
  return (await api.get<HistoryItemDto[]>(`/status-reports/${id}/history`)).data;
}

/** The audit trail of one report; asked for only while its History is open. A 403 / 404 is an answer, not retried. */
export function useReportHistory(id: number | null, enabled: boolean) {
  return useQuery({
    queryKey: ['status-report', 'history', id],
    queryFn: () => fetchReportHistory(id as number),
    enabled: enabled && id !== null,
    retry: retryUnlessForbidden,
  });
}

/* ------------------------------------------------------------------------------------------------- earlier versions */

/** An earlier version of a report, kept when it was rejected and sent again: always "Superseded", with its rejection comment. */
export interface VersionItemDto {
  no: number;
  label: string;
  submittedAt: string | null;
  decidedAt: string | null;
  decidedByName: string | null;
  comment: string;
}

/** One earlier version in full, read-only: the content as it was rejected. */
export interface VersionDetailDto extends VersionItemDto {
  projectId: number;
  projectName: string;
  title: string | null;
  body: DailyBody;
}

export async function fetchReportVersions(id: number): Promise<VersionItemDto[]> {
  return (await api.get<VersionItemDto[]>(`/status-reports/${id}/versions`)).data;
}

export async function fetchReportVersion(id: number, no: number): Promise<VersionDetailDto> {
  return (await api.get<VersionDetailDto>(`/status-reports/${id}/versions/${no}`)).data;
}

/** The earlier versions of one report, oldest first; asked for only while the list is open. A 403 / 404 is an answer, not retried. */
export function useReportVersions(id: number | null, enabled: boolean) {
  return useQuery({
    queryKey: ['status-report', 'versions', id],
    queryFn: () => fetchReportVersions(id as number),
    enabled: enabled && id !== null,
    retry: retryUnlessForbidden,
  });
}

/** One earlier version; asked for only once it is opened. */
export function useReportVersion(id: number | null, no: number | null) {
  return useQuery({
    queryKey: ['status-report', 'versions', id, no],
    queryFn: () => fetchReportVersion(id as number, no as number),
    enabled: id !== null && no !== null,
    retry: retryUnlessForbidden,
  });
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
