/**
 * The categories the bell panel and the Notifications page filter by.
 *
 * Mirrors the backend's `NotificationCategory` enum (notification/NotificationCategory.java): the server
 * filters on it and also sends it as `category` on every row, so a tab and the rows under it cannot
 * disagree. This client copy exists for rows that arrive without the field (older cached responses) and
 * for the display label/order. `notificationCategories.test.ts` fails if a type here is missing from the
 * backend map.
 */
export type NotificationCategoryKey =
  | 'EOD_STATUS'
  | 'PROJECT_STATUS'
  | 'APPROVALS'
  | 'REMINDERS'
  | 'CLARIFICATIONS'
  | 'ACCOUNT_SYSTEM';

export const NOTIFICATION_CATEGORIES: { key: NotificationCategoryKey; label: string }[] = [
  { key: 'EOD_STATUS', label: 'EOD status' },
  { key: 'PROJECT_STATUS', label: 'Project status' },
  { key: 'APPROVALS', label: 'Approvals' },
  { key: 'REMINDERS', label: 'Reminders' },
  { key: 'CLARIFICATIONS', label: 'Clarifications & blockers' },
  { key: 'ACCOUNT_SYSTEM', label: 'Account & system' },
];

export const NOTIFICATION_TYPE_CATEGORY: Record<string, NotificationCategoryKey> = {
  EOD_SUBMITTED: 'EOD_STATUS',
  EOD_ENTRY: 'EOD_STATUS',
  PLAIN_LOG_SUBMITTED: 'EOD_STATUS',

  EOD_APPROVED: 'APPROVALS',
  EOD_REJECTED: 'APPROVALS',
  EOD_PROJECT_APPROVAL: 'APPROVALS',
  PLAIN_LOG_APPROVED: 'APPROVALS',
  PLAIN_LOG_REJECTED: 'APPROVALS',
  STATUS_REPORT_APPROVED: 'APPROVALS',
  STATUS_REPORT_SENT_BACK: 'APPROVALS',
  STATUS_REPORT_ESCALATED: 'APPROVALS',
  ESCALATION_PM_NOTIFIED: 'APPROVALS',
  ESCALATION_LEAD_NOTIFIED: 'APPROVALS',

  EOD_REMINDER: 'REMINDERS',
  STATUS_REPORT_WEEKLY_DUE: 'REMINDERS',
  STATUS_REPORT_WEEKLY_LAST_CALL: 'REMINDERS',
  STATUS_REPORT_DAILY_MISSING: 'REMINDERS',
  STATUS_REPORT_POC_NUDGE: 'REMINDERS',
  STATUS_REPORT_MISSING_REMINDER: 'REMINDERS',

  EOD_CLARIFICATION_REQUESTED: 'CLARIFICATIONS',
  EOD_CLARIFICATION_REPLY: 'CLARIFICATIONS',
  EOD_CLARIFICATION_RESOLVED: 'CLARIFICATIONS',
  BLOCKER_REPLY: 'CLARIFICATIONS',
  BLOCKER_RESOLVED: 'CLARIFICATIONS',

  STATUS_REPORT_SUBMITTED: 'PROJECT_STATUS',
  STATUS_REPORT_RESUBMITTED: 'PROJECT_STATUS',
  STATUS_REPORT_WITHDRAWN: 'PROJECT_STATUS',
  STATUS_REPORT_NO_PM: 'PROJECT_STATUS',
  STATUS_REPORT_POC_ASSIGNED: 'PROJECT_STATUS',
  STATUS_REPORT_POC_REMOVED: 'PROJECT_STATUS',
  STATUS_REPORT_POC_CHANGED: 'PROJECT_STATUS',
  STATUS_REPORT_POC_AUTO_CLEARED: 'PROJECT_STATUS',
  PROJECT_PM_ASSIGNED: 'PROJECT_STATUS',
  PROJECT_PM_REMOVED: 'PROJECT_STATUS',
  PROJECT_LEAD_ASSIGNED: 'PROJECT_STATUS',
  PROJECT_LEAD_REMOVED: 'PROJECT_STATUS',
};

/** A type that is not listed (ACCOUNT_CREATED, TEAM_MEMBER_ADDED, a brand-new type...) is Account & system. */
export function categoryOfType(type: string): NotificationCategoryKey {
  return NOTIFICATION_TYPE_CATEGORY[type] ?? 'ACCOUNT_SYSTEM';
}

/** The server's `category` when present and known, else derived from the type. */
export function categoryOf(n: { type: string; category?: string | null }): NotificationCategoryKey {
  const sent = n.category;
  if (sent && NOTIFICATION_CATEGORIES.some((c) => c.key === sent)) return sent as NotificationCategoryKey;
  return categoryOfType(n.type);
}

export function categoryLabel(key: NotificationCategoryKey): string {
  return NOTIFICATION_CATEGORIES.find((c) => c.key === key)?.label ?? 'General';
}

export function isNotificationCategoryKey(v: string | null | undefined): v is NotificationCategoryKey {
  return !!v && NOTIFICATION_CATEGORIES.some((c) => c.key === v);
}
