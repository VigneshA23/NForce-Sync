import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';
import type { DailyBody } from '../lib/statusReport/dailyValidator';

/**
 * The native Status Report (Daily): what the backend's /api/status-reports endpoints answer. The server is the authority for who
 * may see or file anything (a 403 is an answer, not a glitch). Every text field is plain text: render it as text, never as markup.
 */

/** A report's state as the list and the counters name it. */
export type ReportState = 'DRAFT' | 'SUBMITTED' | 'APPROVED' | 'SENT_BACK';

/** A calendar day's status, exactly as DailyReportCalendar names it. */
export type DayStatus =
  | 'approved' | 'submitted' | 'draft' | 'sent_back' | 'previous_poc'
  | 'holiday' | 'weekend' | 'excused' | 'due' | 'missed';

export interface DayDto {
  date: string;            // yyyy-MM-dd
  weekday: string;         // "Mon"
  status: DayStatus;
  reportId: number | null;
  orphaned: boolean;
  note: string | null;     // "Filed by a previous POC, file again" for previous_poc
}

export interface MissingDayDto {
  date: string;
  status: DayStatus;
  reportId: number | null;
  orphaned: boolean;
}

export interface ProjectStripDto {
  projectId: number;
  projectName: string;
  canFile: boolean;
  reportingFrom: string;
  days: DayDto[];
  missing: MissingDayDto[];
  nextRequired: string | null;
}

export interface BoardDto {
  today: string;
  workingDay: boolean;
  projects: ProjectStripDto[];
  /** The caller's own counters, keyed by state (DRAFT, SUBMITTED, APPROVED, SENT_BACK). */
  counts: Partial<Record<ReportState, number>>;
}

export interface ReportRowDto {
  id: number;
  projectId: number;
  projectName: string;
  ownerId: number;
  ownerName: string;
  ownedByMe: boolean;
  state: ReportState;
  periodDate: string | null;
  title: string;
  updatedAt: string;
  editable: boolean;
}

export interface SaveResultDto {
  /** Not-finished problems the validator still finds in what was saved (a draft may be saved half-filled). */
  issues?: { path: string; section: string; label: string; message: string; format: boolean }[];
  id: number;
  version: number;
}

/** Longest search text sent to the server. */
export const MAX_REPORT_SEARCH_LENGTH = 100;

/** HTTP status of a failed request, if it reached the server. */
export function httpStatusOf(err: unknown): number | undefined {
  return (err as { response?: { status?: number } })?.response?.status;
}

const retryUnlessForbidden = (count: number, err: unknown) => httpStatusOf(err) !== 403 && count < 1;

export const BOARD_KEY = ['status-report', 'board'] as const;
const listKey = (projectId: number | null, q: string) => ['status-report', 'list', projectId, q] as const;

export async function fetchBoard(): Promise<BoardDto> {
  return (await api.get<BoardDto>('/status-reports/board')).data;
}

export async function fetchReports(projectId: number | null, q: string): Promise<ReportRowDto[]> {
  const params: Record<string, string | number> = {};
  if (projectId !== null) params.projectId = projectId;
  if (q) params.q = q;
  return (await api.get<ReportRowDto[]>('/status-reports', { params })).data;
}

export async function copyReport(id: number): Promise<SaveResultDto> {
  return (await api.post<SaveResultDto>(`/status-reports/${id}/copy`)).data;
}

/** The caller's strip for every project they file for. A 403 means they are not a filing POC. */
export function useStatusReportBoard() {
  return useQuery({ queryKey: BOARD_KEY, queryFn: fetchBoard, retry: retryUnlessForbidden });
}

/** The reports the caller may see, optionally narrowed to one project and a search text (the server does the search). */
export function useStatusReportList(projectId: number | null, q: string) {
  return useQuery({
    queryKey: listKey(projectId, q),
    queryFn: () => fetchReports(projectId, q),
    retry: retryUnlessForbidden,
  });
}

/** "Use as new": the server makes a fresh Draft from an existing report. Refreshes the board and the list. */
export function useCopyReport() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: copyReport,
    onSuccess: () => { void qc.invalidateQueries({ queryKey: ['status-report'] }); },
  });
}

/* ------------------------------------------------------------------------------------------- one report (the form) */


/** Why a report is read-only for the caller (the server's word for it). */
export type ReadOnlyReason = 'LOCKED' | 'NOT_POC' | 'NOT_OWNER' | 'SUPERSEDED';

export interface ReportDto {
  id: number;
  projectId: number;
  projectName: string;
  ownerId: number;
  ownerName: string;
  ownedByMe: boolean;
  state: ReportState;
  title: string;
  version: number;
  superseded: boolean;
  editable: boolean;
  readOnlyReason: ReadOnlyReason | null;
  body: DailyBody;
  reviewComment: string | null;
  submittedAt: string | null;
  decidedAt: string | null;
  /** Who approved or sent it back (null while undecided). */
  decidedByName: string | null;
  /** IANA id of the business zone the server's day rules use ("Asia/Kolkata"); optional for older servers. */
  businessZone?: string | null;
  updatedAt: string;
}

/** One day rule the server refused (409 RULES) or warns about (rules-check). */
export interface RuleIssueDto {
  code: string;
  message: string;
  missing: string[] | null;
  existingReportId: number | null;
}

export interface RulesCheckDto { ok: boolean; issues: RuleIssueDto[]; today: string }

/** What the server answered with when it refused a request, in one shape. */
export interface ServerRefusal {
  status: number | undefined;
  /** The server's short code ("STALE_VERSION", "RULES", "VALIDATION", ...), when it sent one. */
  reason: string | undefined;
  message: string;
  issues: { path: string; section: string; label: string; message: string; format: boolean }[];
  rules: RuleIssueDto[];
  existingReportId: number | null;
}

export function readRefusal(err: unknown): ServerRefusal {
  const r = (err as { response?: { status?: number; data?: Record<string, unknown> } })?.response;
  const d = (r?.data ?? {}) as Record<string, unknown>;
  const asArray = <T,>(v: unknown): T[] => (Array.isArray(v) ? (v as T[]) : []);
  return {
    status: r?.status,
    reason: typeof d.reason === 'string' ? d.reason : undefined,
    message: typeof d.error === 'string' ? d.error : typeof d.message === 'string' ? d.message : '',
    issues: asArray(d.issues),
    rules: asArray(d.rules),
    existingReportId: typeof d.existingReportId === 'number' ? d.existingReportId : null,
  };
}

export const reportKey = (id: number) => ['status-report', 'report', id] as const;

export async function fetchReport(id: number): Promise<ReportDto> {
  return (await api.get<ReportDto>(`/status-reports/${id}`)).data;
}

export async function createReport(body: DailyBody): Promise<SaveResultDto> {
  return (await api.post<SaveResultDto>('/status-reports', body)).data;
}

export async function updateReport(id: number, body: DailyBody & { expectedVersion: number }): Promise<SaveResultDto> {
  return (await api.put<SaveResultDto>(`/status-reports/${id}`, body)).data;
}

export async function submitReport(id: number): Promise<void> {
  await api.post(`/status-reports/${id}/submit`);
}

export async function checkRules(body: DailyBody, excludeId: number | null): Promise<RulesCheckDto> {
  const params = excludeId === null ? undefined : { excludeId };
  return (await api.post<RulesCheckDto>('/status-reports/rules-check', body, params ? { params } : undefined)).data;
}

/** One saved report. A 403 (cannot see it) and a 404 are answers, not glitches, so they are not retried. */
export function useReport(id: number | null) {
  return useQuery({
    queryKey: reportKey(id ?? -1),
    queryFn: () => fetchReport(id as number),
    enabled: id !== null,
    // the form owns what it shows once loaded: no refetch under the person's hands, and no stale copy kept for next time
    refetchOnWindowFocus: false,
    gcTime: 0,
    retry: (count, err) => ![403, 404].includes(httpStatusOf(err) ?? 0) && count < 1,
  });
}
