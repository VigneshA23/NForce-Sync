import { useQuery } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf, type ReadOnlyReason, type ReportState, type RulesCheckDto, type SaveResultDto } from './statusReport';
import type { DailyBody } from '../lib/statusReport/dailyValidator';

/**
 * The native Weekly Status Report: what the backend's /api/status-reports/weekly endpoints answer. Same table, states, reviewers and
 * approve / send-back as the Daily Report; a week is identified by its MONDAY and runs Monday to Friday. The server is the authority
 * for who may file (the filing POC, or an Admin / Super Admin as an audited override: a 403 is an answer, not a glitch).
 * Every text field is plain text. The report body is the Daily body, carrying the week's Monday in `date`.
 */

export type WeekStatus =
  | 'approved' | 'submitted' | 'draft' | 'sent_back' | 'previous_poc'
  | 'holiday' | 'excused' | 'not_open' | 'due' | 'late';

export interface WeekDto {
  weekStart: string;       // Monday, yyyy-MM-dd
  weekEnd: string;         // Friday
  status: WeekStatus;
  reportId: number | null;
  orphaned: boolean;
  note: string | null;
  /** The week's last working day: the first day it can be submitted. */
  opensOn: string | null;
  /** The end of the filing window (the following Monday); after it a report is late. */
  dueBy: string;
}

export interface MissingWeekDto { weekStart: string; status: WeekStatus; reportId: number | null; orphaned: boolean }

export interface WeeklyStripDto {
  projectId: number;
  projectName: string;
  /** True for the project's filing POC only: Admin and Super Admin are read-only on reports. */
  canFile: boolean;
  firstOwedWeek: string;
  weeks: WeekDto[];
  missing: MissingWeekDto[];
  nextRequired: string | null;
}

export interface WeeklyBoardDto {
  today: string;
  thisWeekStart: string;
  projects: WeeklyStripDto[];
  counts: Partial<Record<ReportState, number>>;
}

export interface WeeklyRowDto {
  id: number;
  projectId: number;
  projectName: string;
  ownerId: number;
  ownerName: string;
  ownedByMe: boolean;
  state: ReportState;
  weekStart: string | null;
  weekEnd: string | null;
  title: string;
  updatedAt: string;
  editable: boolean;
}

export interface WeeklyReportDto {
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
  weekStart: string | null;
  weekEnd: string | null;
  /** Submission side only: submitted after the end of the following Monday, or still unsubmitted past it. */
  late: boolean;
  reviewComment: string | null;
  submittedAt: string | null;
  decidedAt: string | null;
  decidedByName: string | null;
  businessZone?: string | null;
  updatedAt: string;
  /** The caller owns it, is still the POC, and it is submitted but not yet decided. Optional for older servers. */
  canWithdraw?: boolean;
}

const retryUnlessForbidden = (count: number, err: unknown) => httpStatusOf(err) !== 403 && count < 1;

export const WEEKLY_BOARD_KEY = ['status-report', 'weekly', 'board'] as const;
const weeklyListKey = (projectId: number | null, q: string) => ['status-report', 'weekly', 'list', projectId, q] as const;
export const weeklyReportKey = (id: number) => ['status-report', 'weekly', 'report', id] as const;

export async function fetchWeeklyBoard(projectId?: number): Promise<WeeklyBoardDto> {
  return (await api.get<WeeklyBoardDto>('/status-reports/weekly/board', projectId === undefined ? undefined : { params: { projectId } })).data;
}

export async function fetchWeeklyReports(projectId: number | null, q: string): Promise<WeeklyRowDto[]> {
  const params: Record<string, string | number> = {};
  if (projectId !== null) params.projectId = projectId;
  if (q) params.q = q;
  return (await api.get<WeeklyRowDto[]>('/status-reports/weekly', { params })).data;
}

export async function fetchWeeklyReport(id: number): Promise<WeeklyReportDto> {
  return (await api.get<WeeklyReportDto>(`/status-reports/weekly/${id}`)).data;
}

export async function createWeeklyReport(body: DailyBody): Promise<SaveResultDto> {
  return (await api.post<SaveResultDto>('/status-reports/weekly', body)).data;
}

export async function updateWeeklyReport(id: number, body: DailyBody & { expectedVersion: number }): Promise<SaveResultDto> {
  return (await api.put<SaveResultDto>(`/status-reports/weekly/${id}`, body)).data;
}

export async function submitWeeklyReport(id: number): Promise<void> {
  await api.post(`/status-reports/weekly/${id}/submit`);
}

/** The POC takes back a submitted weekly report nobody has decided yet (back to Draft). 409 once it was decided. */
export async function withdrawWeeklyReport(id: number): Promise<void> {
  await api.post(`/status-reports/weekly/${id}/withdraw`);
}

export async function checkWeeklyRules(body: DailyBody, excludeId: number | null): Promise<RulesCheckDto> {
  const params = excludeId === null ? undefined : { excludeId };
  return (await api.post<RulesCheckDto>('/status-reports/weekly/rules-check', body, params ? { params } : undefined)).data;
}

/** "Generate": the week's approved daily reports merged into a weekly body (nothing is saved), and the days it was merged from. */
export interface GeneratedWeeklyDto { body: DailyBody; days: string[] }

export async function generateWeeklyReport(body: DailyBody, excludeId: number | null): Promise<GeneratedWeeklyDto> {
  const params = excludeId === null ? undefined : { excludeId };
  return (await api.post<GeneratedWeeklyDto>('/status-reports/weekly/generate', body, params ? { params } : undefined)).data;
}

/** The caller's weekly strip for every project they file for. A 403 means they cannot file weekly reports. */
export function useWeeklyBoard(enabled = true) {
  return useQuery({ queryKey: WEEKLY_BOARD_KEY, queryFn: () => fetchWeeklyBoard(), retry: retryUnlessForbidden, enabled });
}

export function useWeeklyList(projectId: number | null, q: string, enabled = true) {
  return useQuery({ queryKey: weeklyListKey(projectId, q), queryFn: () => fetchWeeklyReports(projectId, q), retry: retryUnlessForbidden, enabled });
}

/** One saved weekly report. A 403 (cannot see it) and a 404 are answers, not glitches, so they are not retried. */
export function useWeeklyReport(id: number | null) {
  return useQuery({
    queryKey: weeklyReportKey(id ?? -1),
    queryFn: () => fetchWeeklyReport(id as number),
    enabled: id !== null,
    refetchOnWindowFocus: false,
    gcTime: 0,
    retry: (count, err) => ![403, 404].includes(httpStatusOf(err) ?? 0) && count < 1,
  });
}

/** Where a weekly report is shown, and where a new one is started (optionally for a project and a week). */
export const weeklyReportPath = (id: number) => `/status-report/weekly/${id}`;
export const newWeeklyReportPath = (projectId?: number, week?: string) => {
  const q = new URLSearchParams();
  if (projectId !== undefined) q.set('projectId', String(projectId));
  if (week) q.set('week', week);
  const s = q.toString();
  return s ? `/status-report/weekly/new?${s}` : '/status-report/weekly/new';
};
