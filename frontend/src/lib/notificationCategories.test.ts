import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  NOTIFICATION_CATEGORIES, NOTIFICATION_TYPE_CATEGORY, categoryLabel, categoryOf, categoryOfType,
  isNotificationCategoryKey,
} from './notificationCategories';

/** Reads `map(CATEGORY, "A", "B", ...)` calls out of the backend enum. */
function backendMap(): Record<string, string> {
  const src = readFileSync(
    resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/notification/NotificationCategory.java'), 'utf8');
  const out: Record<string, string> = {};
  for (const m of src.matchAll(/map\(\s*([A-Z_]+)\s*,([^;]*?)\);/gs)) {
    for (const t of m[2].matchAll(/"([A-Z_]+)"/g)) out[t[1]] = m[1];
  }
  return out;
}

describe('notification categories', () => {
  it('the client map is exactly the backend map (they cannot drift apart)', () => {
    const backend = backendMap();
    expect(Object.keys(backend).length).toBeGreaterThan(10);
    expect(NOTIFICATION_TYPE_CATEGORY).toEqual(backend);
  });

  it('every category key is one the backend enum declares', () => {
    const src = readFileSync(
      resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/notification/NotificationCategory.java'), 'utf8');
    for (const c of NOTIFICATION_CATEGORIES) expect(src).toContain(`${c.key}("`);
  });

  it('unmapped and new types fall to Account & system', () => {
    expect(categoryOfType('ACCOUNT_CREATED')).toBe('ACCOUNT_SYSTEM');
    expect(categoryOfType('SOMETHING_NEW')).toBe('ACCOUNT_SYSTEM');
  });

  it('prefers the server category, ignores an unknown one, and falls back to the type', () => {
    expect(categoryOf({ type: 'EOD_SUBMITTED', category: 'APPROVALS' })).toBe('APPROVALS');
    expect(categoryOf({ type: 'EOD_SUBMITTED', category: 'BOGUS' })).toBe('EOD_STATUS');
    expect(categoryOf({ type: 'STATUS_REPORT_SENT_BACK' })).toBe('APPROVALS');
  });

  it('labels and key guard', () => {
    expect(categoryLabel('PROJECT_STATUS')).toBe('Project status');
    expect(isNotificationCategoryKey('REMINDERS')).toBe(true);
    expect(isNotificationCategoryKey('nope')).toBe(false);
    expect(isNotificationCategoryKey(null)).toBe(false);
  });
});
