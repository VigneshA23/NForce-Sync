import { REPORT_REVIEW_PATH, STATUS_REPORT_APPROVALS_PATH } from './nav';

/**
 * Which pending-report count a sidebar item shows, keyed by the item's PATH (like the EOD badges: a person can be both a Team Lead and a
 * Project Manager, and the two items must not share one number).
 *  - Team Lead > Status Report Approvals: the daily reports waiting for the Team Lead.
 *  - Report Review (Project Manager): the daily reports that escalated to them plus the weekly reports (only the PM decides those).
 * Admin and Super Admin only read, so their count is always 0 and no badge is drawn.
 */
export interface StatusReportBadgeCounts {
  /** Daily reports waiting for this person as Team Lead. */
  lead: number;
  /** Daily + weekly reports waiting for this person as Project Manager. */
  pm: number;
}

export function statusReportBadgeFor(item: { path?: string }, counts: StatusReportBadgeCounts): number | undefined {
  switch (item.path) {
    case STATUS_REPORT_APPROVALS_PATH: return counts.lead;
    case REPORT_REVIEW_PATH:           return counts.pm;
    default:                           return undefined;
  }
}
