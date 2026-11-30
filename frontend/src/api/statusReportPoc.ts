import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';

/**
 * Status Report POC — the one person who files a project's status reports (Story 1: a Project Manager assigns it from
 * the project settings page). The server is the authority for everything here: only the project's own PM may call any of
 * these (403 otherwise), and it re-checks that the chosen person is active and allocated to the project today.
 */

export type PocProjectStatus = 'ACTIVE' | 'ON_HOLD' | 'COMPLETED' | 'INACTIVE';

export interface StatusReportPocDto {
  /** Null when the project has no POC. */
  pocUserId: number | null;
  pocName: string | null;
  /** Send back as expectedVersion when saving: the server answers 409 if the POC changed since this was read. */
  version: number;
  projectStatus: PocProjectStatus;
  projectCode: string;
  projectName: string;
}

/** One row of the Project Manager's own project list (GET /projects/status-report-poc/mine): exactly these fields. */
export interface MyPocProjectDto {
  projectId: number;
  code: string;
  name: string;
  status: PocProjectStatus;
  pocUserId: number | null;
  pocName: string | null;
}

export interface PocCandidateDto {
  id: number;
  fullName: string;
}

/** Why a project is on the Admin coverage list. */
export type MissingPocReason = 'NO_POC' | 'POC_NO_LONGER_VALID';

/** One row of the Admin list (GET /admin/status-report-poc/missing): an Active or On Hold project with no usable POC. */
export interface MissingPocProjectDto {
  projectId: number;
  code: string;
  name: string;
  status: PocProjectStatus;
  pmId: number | null;
  pmName: string | null;
  reason: MissingPocReason;
  /** The stored POC's name when it no longer qualifies; null when none is set. */
  pocName: string | null;
}

/** Longest search text the server accepts (it answers 400 beyond this). */
export const MAX_POC_SEARCH_LENGTH = 100;

/** A closed project's POC can no longer be changed. */
export const isProjectClosed = (status: PocProjectStatus) => status === 'COMPLETED' || status === 'INACTIVE';

export async function listMyPocProjects(): Promise<MyPocProjectDto[]> {
  const res = await api.get<MyPocProjectDto[]>('/projects/status-report-poc/mine');
  return res.data;
}

export async function getStatusReportPoc(projectId: number): Promise<StatusReportPocDto> {
  const res = await api.get<StatusReportPocDto>(`/projects/${projectId}/status-report-poc`);
  return res.data;
}

export async function searchPocCandidates(projectId: number, q: string): Promise<PocCandidateDto[]> {
  const res = await api.get<PocCandidateDto[]>(`/projects/${projectId}/status-report-poc/candidates`, {
    params: q ? { q } : undefined,
  });
  return res.data;
}

/** Sets the POC; {@code userId: null} CLEARS it (the key is always sent: a missing key is a 400 on the server). */
export async function saveStatusReportPoc(
  projectId: number, userId: number | null, expectedVersion: number,
): Promise<StatusReportPocDto> {
  const res = await api.put<StatusReportPocDto>(`/projects/${projectId}/status-report-poc`, { userId, expectedVersion });
  return res.data;
}

/** What one press of "Remind PMs" did (POST /admin/status-report-poc/remind-pms). */
export interface RemindPmsResult {
  sent: number;
  skippedAlreadyNudged: number;
  skippedPmInactive: number;
}

export async function remindPms(): Promise<RemindPmsResult> {
  const res = await api.post<RemindPmsResult>('/admin/status-report-poc/remind-pms');
  return res.data;
}

export async function listProjectsMissingPoc(): Promise<MissingPocProjectDto[]> {
  const res = await api.get<MissingPocProjectDto[]>('/admin/status-report-poc/missing');
  return res.data;
}

/** HTTP status of a failed request, if it reached the server. */
export function httpStatusOf(err: unknown): number | undefined {
  return (err as { response?: { status?: number } })?.response?.status;
}

/** After a 409: the POC as it is now (the server sends it with the error), so the page can refresh without another call. */
export function currentPocFromConflict(err: unknown): StatusReportPocDto | null {
  if (httpStatusOf(err) !== 409) return null;
  const current = (err as { response?: { data?: { current?: StatusReportPocDto } } }).response?.data?.current;
  return current ?? null;
}

const pocKey = (projectId: number | undefined) => ['status-report-poc', projectId] as const;

export const MY_POC_PROJECTS_KEY = ['status-report-poc', 'mine'] as const;

/** The signed-in PM's own projects with their current POC (the sidebar "Status Report POC" page). */
export function useMyPocProjects() {
  return useQuery({
    queryKey: MY_POC_PROJECTS_KEY,
    queryFn: listMyPocProjects,
    // a 403 is an answer (not a Project Manager), not a glitch
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

export const MISSING_POC_KEY = ['status-report-poc', 'admin-missing'] as const;

/** The Admin / Super Admin coverage list. A 403 is an answer (not an admin), not a glitch. */
export function useProjectsMissingPoc() {
  return useQuery({
    queryKey: MISSING_POC_KEY,
    queryFn: listProjectsMissingPoc,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

/** The Admin's "Remind PMs" action. Changes nothing the list shows, so it refreshes nothing. */
export function useRemindPms() {
  return useMutation({ mutationFn: remindPms });
}

export function useStatusReportPoc(projectId: number | undefined) {
  return useQuery({
    queryKey: pocKey(projectId),
    queryFn: () => getStatusReportPoc(projectId as number),
    enabled: projectId !== undefined,
    // a 403 is an answer, not a glitch: retrying it only delays the "not authorized" screen
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}

/** Candidate search, one request per distinct (already debounced) text. Keeps the previous list on screen while typing. */
export function usePocCandidates(projectId: number | undefined, q: string, enabled: boolean) {
  return useQuery({
    queryKey: [...pocKey(projectId), 'candidates', q],
    queryFn: () => searchPocCandidates(projectId as number, q),
    enabled: enabled && projectId !== undefined,
    placeholderData: keepPreviousData,
    staleTime: 0,
  });
}

export function useSaveStatusReportPoc(projectId: number) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ userId, expectedVersion }: { userId: number | null; expectedVersion: number }) =>
      saveStatusReportPoc(projectId, userId, expectedVersion),
    onSuccess: (state) => {
      queryClient.setQueryData(pocKey(projectId), state);
      // the PM's project list shows each project's POC: make it refetch next time it is opened
      void queryClient.invalidateQueries({ queryKey: MY_POC_PROJECTS_KEY });
    },
    onError: (err) => {
      // a conflict carries the current POC: show it instead of the stale one
      const current = currentPocFromConflict(err);
      if (current) queryClient.setQueryData(pocKey(projectId), current);
    },
  });
}
