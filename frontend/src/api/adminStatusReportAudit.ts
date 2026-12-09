import { api } from './client';

/**
 * The Admin / Super Admin "Status Report Audit" page: GET /api/admin/status-report-audit (+ /summary). Read-only: the server has no write
 * endpoint for it, so an entry cannot be edited or removed from here. The server decides who may call it (anyone else gets 403).
 */

/** What a person did (not the stored word). RESUBMIT is a second or later submit of the same report; WITHDRAW is the POC taking a submitted report back. */
export type StatusAuditAction = 'POC_ASSIGNED' | 'CREATE' | 'CLONE' | 'SUBMIT' | 'RESUBMIT' | 'APPROVE' | 'REJECT' | 'ESCALATE' | 'WITHDRAW' | 'OTHER';

export interface StatusAuditEntry {
  id: string;
  /** UTC instant; the page shows it in the business zone. */
  at: string;
  action: StatusAuditAction;
  /** The stored action word, shown in the detail panel. */
  rawAction: string;
  projectId: number;
  projectName: string;
  reportId: number | null;
  /** null for an entry that is not about one report (a POC assignment, an excuse). */
  reportType: 'DAILY' | 'WEEKLY' | null;
  periodStart: string | null;
  periodDate: string | null;
  actorId: number | null;
  /** "System" for the automatic escalation. */
  actorName: string | null;
  actorRole: string | null;
  details: string | null;
}

export interface StatusAuditPage {
  content: StatusAuditEntry[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
  /** The projects that have at least one entry (for the Project filter). */
  projects: { id: number; name: string }[];
}

export interface StatusAuditSummary {
  total: number;
  pocAssigned: number;
  /** A new daily or weekly report was started. */
  created: number;
  /** A new report started as a copy of another. */
  cloned: number;
  /** Submit and resubmit together. */
  submitted: number;
  /** The POC took a submitted report back before it was decided. */
  withdrawn: number;
  approved: number;
  rejected: number;
  escalated: number;
  other: number;
}

export interface StatusAuditFilters {
  project?: number;
  action?: StatusAuditAction;
  actorName?: string;
  /** ISO instants. */
  from?: string;
  to?: string;
}

export interface StatusAuditQuery extends StatusAuditFilters {
  page?: number;
  size?: number;
  sort?: 'asc' | 'desc';
}

export async function listStatusAudit(q: StatusAuditQuery): Promise<StatusAuditPage> {
  return (await api.get<StatusAuditPage>('/admin/status-report-audit', { params: q })).data;
}

export async function getStatusAuditSummary(f: StatusAuditFilters): Promise<StatusAuditSummary> {
  return (await api.get<StatusAuditSummary>('/admin/status-report-audit/summary', { params: f })).data;
}
