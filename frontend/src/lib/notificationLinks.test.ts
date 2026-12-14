import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it, vi } from 'vitest';
import {
  CLARIFICATION_NOTIFICATION_TYPES, ESCALATION_PM_NOTIFIED, PM_OPENABLE_LINK_TYPES, PM_OPENABLE_RELATED_TYPES, RELATED_ROUTE_BUILDERS,
  canOpenNotificationLink, isClarificationNotification, markReadOnOpen, resolveRelatedPageHref,
  type RelatedNotification,
} from './notificationLinks';

const escalation = (over: Partial<RelatedNotification> = {}): RelatedNotification => ({
  id: 7, type: ESCALATION_PM_NOTIFIED, link: '/projects/approvals', read: false,
  employeeId: 30, pieceId: 55, eodDate: '2026-10-13', ...over,
});

describe('escalation notification type', () => {
  it('map key and PM-allowed list use the one type string the backend really sends', () => {
    const backend = readFileSync(
      resolve(process.cwd(), '../backend/src/main/java/com/nforceone/sync/approval2/EscalationScheduler.java'), 'utf8');
    // sendWithRelated(pm.getId(), "<type>", ...) — the PM-facing call.
    const sent = /sendWithRelated\(\s*pm\.getId\(\),\s*"([A-Z_]+)"/.exec(backend)?.[1];
    expect(sent).toBeDefined();
    expect(ESCALATION_PM_NOTIFIED).toBe(sent);
    expect(Object.keys(RELATED_ROUTE_BUILDERS)).toContain(sent);
    expect(PM_OPENABLE_RELATED_TYPES).toContain(sent);
  });

  it('every client-built route type is PM-openable, and vice versa (they cannot drift apart)', () => {
    expect([...PM_OPENABLE_RELATED_TYPES].sort()).toEqual(Object.keys(RELATED_ROUTE_BUILDERS).sort());
  });
});

describe('resolveRelatedPageHref — escalation', () => {
  it('PM with ids gets the approvals deep link keyed on the piece', () => {
    expect(resolveRelatedPageHref('pm', escalation()))
      .toBe('/projects/approvals?employeeId=30&highlight=55&date=2026-10-13');
  });

  it('date is optional', () => {
    expect(resolveRelatedPageHref('pm', escalation({ eodDate: null })))
      .toBe('/projects/approvals?employeeId=30&highlight=55');
  });

  it('missing ids → no button (old rows), and the message/link are never used to guess', () => {
    expect(resolveRelatedPageHref('pm', escalation({ employeeId: null }))).toBeNull();
    expect(resolveRelatedPageHref('pm', escalation({ pieceId: undefined }))).toBeNull();
    expect(resolveRelatedPageHref('pm', escalation({ employeeId: null, pieceId: null, link: '/projects/approvals' }))).toBeNull();
  });

  it('non-PM roles get no button, even with ids present', () => {
    for (const role of ['employee', 'admin', 'superadmin', undefined]) {
      expect(canOpenNotificationLink(role, ESCALATION_PM_NOTIFIED)).toBe(false);
      expect(resolveRelatedPageHref(role, escalation())).toBeNull();
    }
  });

  it('other types keep using their server-provided link', () => {
    expect(resolveRelatedPageHref('employee', { id: 1, type: 'EOD_APPROVED', link: '/eod/history', read: true }))
      .toBe('/eod/history');
    expect(resolveRelatedPageHref('pm', { id: 1, type: 'EOD_APPROVED', link: '/eod/history', read: true })).toBeNull();
  });
});

describe('markReadOnOpen', () => {
  it('marks an unread notification read', () => {
    const markRead = vi.fn();
    markReadOnOpen({ id: 7, read: false }, markRead);
    expect(markRead).toHaveBeenCalledExactlyOnceWith(7);
  });

  it('does not call markRead again for an already-read notification', () => {
    const markRead = vi.fn();
    markReadOnOpen({ id: 7, read: true }, markRead);
    expect(markRead).not.toHaveBeenCalled();
  });
});

describe('canOpenNotificationLink', () => {
  // CHANGED on purpose (Status Report POC, Story 4 prep): this used to read "a PM gets a link only for the three clarification types".
  // A PM now also gets a link for the three allow-listed Status Report POC / PM-assignment types, and for nothing else.
  // CHANGED again on purpose (Status Report, Phase 2): the three native Status Report types are added (see the next test).
  it('a PM gets a link for the three clarification types, the four allow-listed Status Report POC types and the three Status Report review types', () => {
    for (const type of CLARIFICATION_NOTIFICATION_TYPES) {
      expect(canOpenNotificationLink('pm', type)).toBe(true);
    }
    for (const type of ['STATUS_REPORT_POC_AUTO_CLEARED', 'PROJECT_PM_ASSIGNED', 'STATUS_REPORT_POC_REMOVED', 'STATUS_REPORT_POC_NUDGE',
      'STATUS_REPORT_SUBMITTED', 'STATUS_REPORT_APPROVED', 'STATUS_REPORT_SENT_BACK', 'STATUS_REPORT_ESCALATED']) {
      expect(canOpenNotificationLink('pm', type), type).toBe(true);
    }
  });

  // CHANGED on purpose (Story 4, Remind PMs): the allow-list was exactly three types; the reminder notice links to the project's
  // settings page, which a PM could not open from the notification without this fourth entry.
  // CHANGED on purpose (Status Report, Phase 2): the list was exactly four types; a PM reviewer must reach the report that awaits
  // approval, and a PM who is also a project's POC must reach a report that was approved or sent back. Now exactly seven.
  it('the PM allow-list is exactly those twelve types and no other POC type sneaks in', () => {
    expect([...PM_OPENABLE_LINK_TYPES].sort()).toEqual(['PROJECT_PM_ASSIGNED', 'STATUS_REPORT_APPROVED', 'STATUS_REPORT_DAILY_MISSING', 'STATUS_REPORT_ESCALATED', 'STATUS_REPORT_MISSING_REMINDER',
      'STATUS_REPORT_POC_AUTO_CLEARED', 'STATUS_REPORT_POC_NUDGE', 'STATUS_REPORT_POC_REMOVED', 'STATUS_REPORT_RESUBMITTED', 'STATUS_REPORT_SENT_BACK',
      'STATUS_REPORT_SUBMITTED', 'STATUS_REPORT_WITHDRAWN']);
    expect(canOpenNotificationLink('pm', 'STATUS_REPORT_POC_ASSIGNED')).toBe(false);   // "you are the POC": informational for a PM
  });

  it('a PM follows the server link of an allow-listed notice, and gets no button when the server sent none', () => {
    const notice = (type: string, link: string | null) => ({ id: 3, type, link, read: false });
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_POC_AUTO_CLEARED', '/projects/7/settings'))).toBe('/projects/7/settings');
    expect(resolveRelatedPageHref('pm', notice('PROJECT_PM_ASSIGNED', '/projects/7/settings'))).toBe('/projects/7/settings');
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_POC_REMOVED', null))).toBeNull();
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_POC_REMOVED', null))).toBeNull();   // non-PM recipients get link null
  });

  it('a PM reviewer follows the submit link, a PM who is the POC follows the approved / sent-back link, and anyone else keeps theirs', () => {
    const notice = (type: string, link: string | null) => ({ id: 4, type, link, read: false });
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_SUBMITTED', '/report-review?report=55'))).toBe('/report-review?report=55');
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_SENT_BACK', '/status-report?report=56'))).toBe('/status-report?report=56');
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_APPROVED', null))).toBeNull();            // no server link: no button
    expect(resolveRelatedPageHref('admin', notice('STATUS_REPORT_SUBMITTED', '/report-review?report=55'))).toBe('/report-review?report=55');
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_SENT_BACK', '/status-report?report=56'))).toBe('/status-report?report=56');
  });

  it('P5: the submitted notice opens the report for every role that receives it (PM, Admin, Super Admin), and a Team Lead is given no dead link', () => {
    const link = '/report-review?report=55';
    const notice = (l: string | null) => ({ id: 9, type: 'STATUS_REPORT_SUBMITTED', link: l, read: false });
    for (const role of ['pm', 'admin', 'superadmin']) expect(resolveRelatedPageHref(role, notice(link))).toBe(link);
    // The server never sends this notice to a Team Lead (employee role): there is no row, so no button. Were a row without a link to
    // exist, the button stays hidden too (nothing is built client-side for this type).
    expect(resolveRelatedPageHref('employee', notice(null))).toBeNull();
    expect(resolveRelatedPageHref(undefined, notice(null))).toBeNull();
  });

  it('every other PM notification stays informational (no link)', () => {
    for (const type of ['EOD_APPROVED', 'EOD_REJECTED', 'EOD_SUBMITTED', 'BLOCKER_REPLY', 'SYSTEM_ANNOUNCEMENT']) {
      expect(canOpenNotificationLink('pm', type)).toBe(false);
    }
  });

  it('other roles always keep the link, whatever the type', () => {
    for (const role of ['employee', 'admin', 'superadmin', undefined]) {
      expect(canOpenNotificationLink(role, 'EOD_APPROVED')).toBe(true);
      expect(canOpenNotificationLink(role, 'EOD_CLARIFICATION_REPLY')).toBe(true);
    }
  });

  it('only exact clarification type names are exempt', () => {
    expect(isClarificationNotification('EOD_CLARIFICATION_REQUESTED')).toBe(true);
    expect(isClarificationNotification('EOD_CLARIFICATION')).toBe(false);
    expect(isClarificationNotification('BLOCKER_REPLY')).toBe(false);
  });
});

describe('SYNC-876: a Team Lead follows a report notification to Status Report Approvals', () => {
  const notice = (type: string, link: string) => ({ id: 9, type, link, read: false });
  const lead = { leadsProjectIds: [3], managesProjectIds: [] as number[] };

  it('re-points /report-review at the Team Lead page, keeping the report and the type', () => {
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_SUBMITTED', '/report-review?report=55'), lead))
      .toBe('/team/status-report-approvals?report=55');
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_RESUBMITTED', '/report-review?report=55&type=weekly'), lead))
      .toBe('/team/status-report-approvals?report=55&type=weekly');
  });

  it('leaves the link alone for a PM, an Admin, a lead who also manages a project, or a viewer with no lists', () => {
    const link = '/report-review?report=55';
    expect(resolveRelatedPageHref('pm', notice('STATUS_REPORT_SUBMITTED', link), { leadsProjectIds: [3], managesProjectIds: [4] })).toBe(link);
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_SUBMITTED', link), { leadsProjectIds: [3], managesProjectIds: [4] })).toBe(link);
    expect(resolveRelatedPageHref('admin', notice('STATUS_REPORT_SUBMITTED', link), lead)).toBe(link);
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_SUBMITTED', link))).toBe(link);
  });

  it('does not touch other links', () => {
    expect(resolveRelatedPageHref('employee', notice('STATUS_REPORT_SENT_BACK', '/status-report?report=56'), lead)).toBe('/status-report?report=56');
  });
});
