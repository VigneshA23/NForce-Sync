import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './client';
import { contextKey, type SprintDto } from './statusReport';

/**
 * A project's sprint plan, set up by the project's own Project Manager on the project settings page. The server is the authority:
 * only that PM may read or change it (403 for everyone else), and it checks every rule. The report form reads the same plan
 * (api/statusReport: the report context), so saving here also refreshes what a POC's form fills in.
 */

export type { SprintDto };

export interface SprintPlanDto {
  projectId: number;
  projectCode: string;
  projectName: string;
  projectStatus: string | null;
  /** The project is COMPLETED or INACTIVE: the plan is shown but cannot be changed. */
  closed: boolean;
  /** The earliest a sprint may start (yyyy-MM-dd); null when the project has no start date. */
  projectStartDate: string | null;
  sprints: SprintDto[];
}

/** HTTP status of a failed request, if it reached the server. */
export function httpStatusOf(err: unknown): number | undefined {
  return (err as { response?: { status?: number } })?.response?.status;
}

export const sprintPlanKey = (projectId: number | undefined) => ['sprint-plan', projectId] as const;

export async function fetchSprintPlan(projectId: number): Promise<SprintPlanDto> {
  return (await api.get<SprintPlanDto>(`/projects/${projectId}/sprint-plan`)).data;
}

export async function saveSprint(projectId: number, number: number, startDate: string, endDate: string): Promise<SprintPlanDto> {
  return (await api.put<SprintPlanDto>(`/projects/${projectId}/sprint-plan/${number}`, { startDate, endDate })).data;
}

export async function removeSprint(projectId: number, number: number): Promise<SprintPlanDto> {
  return (await api.delete<SprintPlanDto>(`/projects/${projectId}/sprint-plan/${number}`)).data;
}

/** The plan as it is now. A 403 is an answer (not this project's PM), not a glitch, so it is not retried. */
export function useSprintPlan(projectId: number | undefined) {
  return useQuery({
    queryKey: sprintPlanKey(projectId),
    queryFn: () => fetchSprintPlan(projectId as number),
    enabled: projectId !== undefined,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
    staleTime: 0,
  });
}

/** After a change the server answers the whole updated plan; it is shown at once, and the report form's copy is refreshed. */
function useAfterChange(projectId: number) {
  const queryClient = useQueryClient();
  return (plan: SprintPlanDto) => {
    queryClient.setQueryData(sprintPlanKey(projectId), plan);
    void queryClient.invalidateQueries({ queryKey: contextKey(projectId) });
  };
}

export function useSaveSprint(projectId: number) {
  const afterChange = useAfterChange(projectId);
  return useMutation({
    mutationFn: ({ number, startDate, endDate }: { number: number; startDate: string; endDate: string }) =>
      saveSprint(projectId, number, startDate, endDate),
    onSuccess: afterChange,
  });
}

export function useRemoveSprint(projectId: number) {
  const afterChange = useAfterChange(projectId);
  return useMutation({
    mutationFn: (number: number) => removeSprint(projectId, number),
    onSuccess: afterChange,
  });
}
