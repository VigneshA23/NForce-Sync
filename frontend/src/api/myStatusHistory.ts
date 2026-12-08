import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { api } from './client';
import { httpStatusOf } from './statusReport';
import type { ScopedOption } from './scopedStatusReports';

/** "Daily Project Status History": GET /api/status-reports/mine. Own reports on the projects where the caller is POC now; drafts included. */

export type HistoryState = 'DRAFT' | 'PENDING' | 'ESCALATED' | 'APPROVED' | 'REJECTED';

export interface HistoryRow {
  id: number;
  projectId: number;
  projectName: string;
  /** yyyy-MM-dd */
  reportDate: string;
  state: HistoryState;
  /** Who decided it, or, while it waits, who must decide it. */
  reviewer: string | null;
  decidedAt: string | null;
  rejectionComment: string | null;
}

export interface HistoryList {
  rows: HistoryRow[];
  counts: Partial<Record<HistoryState, number>>;
  projects: ScopedOption[];
  truncated: boolean;
}

export interface HistoryFilters { project: number | null; state: HistoryState | ''; from: string; to: string }

export function useMyStatusHistory(f: HistoryFilters, enabled = true) {
  return useQuery({
    queryKey: ['status-report', 'mine', f] as const,
    queryFn: async () => {
      const params: Record<string, string | number> = {};
      if (f.project !== null) params.project = f.project;
      if (f.state) params.state = f.state;
      if (f.from) params.from = f.from;
      if (f.to) params.to = f.to;
      return (await api.get<HistoryList>('/status-reports/mine', { params })).data;
    },
    placeholderData: keepPreviousData,
    enabled,
    retry: (count, err) => httpStatusOf(err) !== 403 && count < 1,
  });
}
