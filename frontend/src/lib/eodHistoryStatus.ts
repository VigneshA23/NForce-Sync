/**
 * SYNC-919: the status key My EOD History shows for an entry. A holiday is recorded as an Approved entry (so it is never owed, never
 * reaches an approver and never counts as Missing), but nothing was approved and no EOD was expected: the row reads "Holiday".
 * Only the placeholder shape qualifies (Holiday + Approved); anything else keeps its own status.
 */
export function historyStatusKey(entry: { dayType?: string | null; status: string }): string {
  return entry.dayType === 'HOLIDAY' && entry.status === 'APPROVED' ? 'HOLIDAY' : entry.status;
}
