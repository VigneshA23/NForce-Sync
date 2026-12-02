import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { NotificationDto } from '../api/notifications';
import { resolveNotificationPriority } from './notificationPriority';

const notice = (type: string): NotificationDto => ({
  id: 1, type, title: 'You are now the Status Report POC',
  message: 'Priya Nair assigned you as the Status Report POC for PX – Apollo.', link: null, read: false, createdAt: '2026-11-25T10:00:00Z',
});

describe('Status Report POC notification priority', () => {
  it('every Status Report POC type is Medium', () => {
    for (const type of ['STATUS_REPORT_POC_ASSIGNED', 'STATUS_REPORT_POC_REMOVED', 'STATUS_REPORT_POC_AUTO_CLEARED', 'PROJECT_PM_ASSIGNED', 'STATUS_REPORT_POC_NUDGE']) {
      expect(resolveNotificationPriority(notice(type)), type).toBe('Medium');
    }
  });

  it('uses the two type strings the backend really sends (they cannot drift apart)', () => {
    const backend = readFileSync(
      resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/statusreport/PocNotifier.java'), 'utf8');
    const assigned = /TYPE_ASSIGNED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    const removed = /TYPE_REMOVED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    const autoCleared = /TYPE_AUTO_CLEARED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    const pmAssigned = /TYPE_PM_ASSIGNED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    expect(assigned).toBe('STATUS_REPORT_POC_ASSIGNED');
    expect(removed).toBe('STATUS_REPORT_POC_REMOVED');
    expect(autoCleared).toBe('STATUS_REPORT_POC_AUTO_CLEARED');
    expect(pmAssigned).toBe('PROJECT_PM_ASSIGNED');
    expect(resolveNotificationPriority(notice(autoCleared!))).toBe('Medium');
    expect(resolveNotificationPriority(notice(pmAssigned!))).toBe('Medium');
    expect(resolveNotificationPriority(notice(assigned!))).toBe('Medium');
    expect(resolveNotificationPriority(notice(removed!))).toBe('Medium');
  });

  it('the nudge type is the one the backend really sends', () => {
    const backend = readFileSync(
      resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/statusreport/StatusReportPocNudgeService.java'), 'utf8');
    const nudge = /TYPE\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    expect(nudge).toBe('STATUS_REPORT_POC_NUDGE');
    expect(resolveNotificationPriority(notice(nudge!))).toBe('Medium');
  });

  it('a type that is not in the map is Low, so the Medium above is a real entry and not the default', () => {
    expect(resolveNotificationPriority(notice('SOMETHING_ELSE'))).toBe('Low');
  });
});

describe('Status Report review notification priority', () => {
  it('a report awaiting approval is Medium, a sent-back report is High (the POC must act) and an approval is Low', () => {
    expect(resolveNotificationPriority(notice('STATUS_REPORT_SUBMITTED'))).toBe('Medium');
    expect(resolveNotificationPriority(notice('STATUS_REPORT_ESCALATED'))).toBe('Medium');
    expect(resolveNotificationPriority(notice('STATUS_REPORT_SENT_BACK'))).toBe('High');
    expect(resolveNotificationPriority(notice('STATUS_REPORT_APPROVED'))).toBe('Low');
  });

  it('uses the type strings the backend really sends', () => {
    const backend = readFileSync(
      resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/statusreport/daily/StatusReportNotifier.java'), 'utf8');
    const submitted = /TYPE_SUBMITTED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    const approved = /TYPE_APPROVED\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    const sentBack = /TYPE_SENT_BACK\s*=\s*"([A-Z_]+)"/.exec(backend)?.[1];
    expect(submitted).toBe('STATUS_REPORT_SUBMITTED');
    expect(approved).toBe('STATUS_REPORT_APPROVED');
    expect(sentBack).toBe('STATUS_REPORT_SENT_BACK');
    expect(resolveNotificationPriority(notice(sentBack!))).toBe('High');
  });
});
