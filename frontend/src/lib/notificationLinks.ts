/**
 * Whether a notification's "open related page" link is offered to the viewer.
 *
 * PM notifications are informational only — no link — EXCEPT the three EOD Clarification types and the
 * escalation notice. A PM can be the escalated-to approver on a piece, in which case they must be able to
 * reach the thread (clarification) or the approval itself (escalation). The clarification destination
 * (/projects/eod-inbox, chosen server-side per recipient) then follows the server's canOpen / canReply
 * flags, not the role. Every other PM notification keeps its previous behaviour.
 */
export const CLARIFICATION_NOTIFICATION_TYPES = [
  'EOD_CLARIFICATION_REQUESTED',
  'EOD_CLARIFICATION_REPLY',
  'EOD_CLARIFICATION_RESOLVED',
] as const;

export function isClarificationNotification(type: string): boolean {
  return (CLARIFICATION_NOTIFICATION_TYPES as readonly string[]).includes(type);
}

/** The `type` the backend stores and sends (EscalationScheduler) when it escalates a piece to the PM. */
export const ESCALATION_PM_NOTIFIED = 'ESCALATION_PM_NOTIFIED';

/** The fields of a notification that a related-page route may be built from. */
export interface RelatedNotification {
  id: number;
  type: string;
  link: string | null;
  read: boolean;
  employeeId?: number | null;
  pieceId?: number | null;
  eodDate?: string | null;
}

/**
 * Types whose destination is built client-side from structured ids (never from `link` or the message
 * text). A builder returns null when a required id is missing — e.g. rows created before the ids were
 * stored — and the button is then simply not shown.
 */
export const RELATED_ROUTE_BUILDERS: Record<string, (n: RelatedNotification) => string | null> = {
  [ESCALATION_PM_NOTIFIED]: (n) => {
    if (!n.employeeId || !n.pieceId) return null;
    const params = new URLSearchParams({ employeeId: String(n.employeeId), highlight: String(n.pieceId) });
    if (n.eodDate) params.set('date', n.eodDate);
    return `/projects/approvals?${params.toString()}`;
  },
};

/** Types a PM may open even though PM notifications are otherwise informational. */
export const PM_OPENABLE_RELATED_TYPES: readonly string[] = [ESCALATION_PM_NOTIFIED];

/**
 * Types whose SERVER-built link a PM may follow. Deliberately a short, exact allow-list: PM notifications are informational
 * by product decision, and these three are the only others a PM needs to act on. The Status Report POC notices link to
 * /projects/{id}/settings (the PM's own settings page for that project); the backend sends that link only to recipients whose
 * role is PM and null to everyone else, so there is nothing for another role to follow.
 */
export const PM_OPENABLE_LINK_TYPES: readonly string[] = [
  'STATUS_REPORT_POC_AUTO_CLEARED',   // the POC of your project was cleared automatically
  'PROJECT_PM_ASSIGNED',              // you are now the Project Manager of a project
  'STATUS_REPORT_POC_REMOVED',        // you were the POC and the PM too (the one notice such a person gets)
  'STATUS_REPORT_POC_NUDGE',          // an Admin asks you to assign a Status Report POC for your project ("Remind PMs")
  'STATUS_REPORT_SUBMITTED',          // a report on your project awaits your approval (link /report-review?report=ID)
  'STATUS_REPORT_APPROVED',           // a report you filed was approved (link /status-report?report=ID; a PM can be the POC)
  'STATUS_REPORT_SENT_BACK',          // a report you filed was sent back with a comment (same link)
  'STATUS_REPORT_ESCALATED',          // a report on your project waited 48h for its Team Lead and now needs your decision (link /report-review?report=ID)
  'STATUS_REPORT_RESUBMITTED',        // a report on your project was sent back and is submitted again, with its version (link /report-review?report=ID)
  'STATUS_REPORT_WITHDRAWN',          // the POC took back a report that was waiting for you (link /report-review)
  'STATUS_REPORT_DAILY_MISSING',      // you are the POC (and the PM too) and a Daily report is past its cutoff (link /status-report)
  'STATUS_REPORT_MISSING_REMINDER',   // a Team Lead or PM reminds you (the POC, who is also a PM) of missing Daily reports (link /status-report)
];

export function canOpenNotificationLink(role: string | undefined, type: string): boolean {
  // A client-built route (the escalation notice → the PM's own Approvals page) is for the PM alone.
  if (type in RELATED_ROUTE_BUILDERS && role !== 'pm') return false;
  if (role !== 'pm') return true;
  return isClarificationNotification(type) || PM_OPENABLE_RELATED_TYPES.includes(type) || PM_OPENABLE_LINK_TYPES.includes(type);
}

/** Where "Open related page" goes for this viewer, or null when the button must not be shown. */
export function resolveRelatedPageHref(
  role: string | undefined, n: RelatedNotification, caps?: ApproverCapabilities | null,
): string | null {
  if (!canOpenNotificationLink(role, n.type)) return null;
  const build = RELATED_ROUTE_BUILDERS[n.type];
  return forViewerPage(role, build ? build(n) : n.link || null, caps);
}

/** The project lists of the viewer that decide which approvals page they own. */
export interface ApproverCapabilities {
  leadsProjectIds?: readonly number[] | null;
  managesProjectIds?: readonly number[] | null;
}

const REPORT_REVIEW_LINK = '/report-review';
const LEAD_APPROVALS_PATH = '/team/status-report-approvals';

/**
 * The server links a report awaiting approval to /report-review. A Team Lead who manages no project (and is not an Admin / Super Admin) has no
 * Report Review page (the same rule as the menu in nav.ts), so that link falls back to the Dashboard. Their approvals live at
 * Team Lead > Status Report Approvals: point the link there, keeping ?report=ID and &type=weekly. Anyone else keeps the link as sent.
 */
function forViewerPage(role: string | undefined, href: string | null, caps?: ApproverCapabilities | null): string | null {
  if (!href || !caps) return href;
  const [path, query] = href.split('?');
  if (path !== REPORT_REVIEW_LINK) return href;
  const leadsOnly = (caps.leadsProjectIds?.length ?? 0) > 0 && (caps.managesProjectIds?.length ?? 0) === 0
    && role !== 'admin' && role !== 'superadmin';
  return leadsOnly ? LEAD_APPROVALS_PATH + (query ? `?${query}` : '') : href;
}

/** Clicking "Open related page" marks the notification read — unless it already is. */
export function markReadOnOpen(n: Pick<RelatedNotification, 'id' | 'read'>, markRead: (id: number) => void): void {
  if (!n.read) markRead(n.id);
}
