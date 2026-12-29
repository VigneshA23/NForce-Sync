/** SYNC-931: every EOD lifecycle action reads as a sentence in the Admin Audit Log and has a matching Action filter. */
import { describe, expect, it } from 'vitest';
import type { AuditLogDto } from '../api/admin';
import { AUDIT_ACTION_OPTIONS, auditActionDisplay, describeAuditEvent } from './auditLog';

const ev = (action: string, after: object): AuditLogDto => ({
  id: 1, entityType: 'EOD_ENTRY', entityId: 9, action, actorId: 2, actorName: 'Tara Lead', actorRole: 'EMPLOYEE',
  beforeValue: null, afterValue: JSON.stringify(after), occurredAt: '2026-12-01T10:00:00Z',
} as AuditLogDto);

const after = { employeeName: 'Asha Rao', entryDate: '2026-12-01', projectName: 'Alpha' };

describe('EOD actions in the Audit Log', () => {
  it.each([
    ['EOD_SUBMITTED', "Submitted Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_RESUBMITTED', "Resubmitted Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_APPROVED', "Approved Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_REJECTED', "Rejected Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_CLARIFICATION_REQUESTED', "Requested clarification on Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_CLARIFICATION_REPLIED', "Replied on the clarification for Asha Rao's EOD entry, 2026-12-01 — Alpha"],
    ['EOD_CLARIFICATION_RESOLVED', "Resolved the clarification on Asha Rao's EOD entry, 2026-12-01 — Alpha"],
  ])('%s is worded', (action, text) => {
    expect(describeAuditEvent(ev(action, after)).message).toBe(text);
  });

  it('the Daily Log names read the same, from the old date key too', () => {
    expect(describeAuditEvent(ev('PLAIN_LOG_APPROVED', { employeeName: 'Asha Rao', date: '2026-12-01' })).message)
      .toBe("Approved Asha Rao's EOD entry, 2026-12-01");
  });

  it('the Approve, Reject and Submit filters cover both forms; Resubmit and Clarification exist', () => {
    const by = (k: string) => AUDIT_ACTION_OPTIONS.find(o => o.key === k)?.action.split(',');
    expect(by('APPROVE')).toEqual(['EOD_APPROVED', 'PLAIN_LOG_APPROVED']);
    expect(by('REJECT')).toEqual(['EOD_REJECTED', 'PLAIN_LOG_REJECTED']);
    expect(by('SUBMIT')).toEqual(['EOD_SUBMITTED', 'PLAIN_LOG_SUBMITTED']);
    expect(by('RESUBMIT')).toEqual(['EOD_RESUBMITTED']);
    expect(by('CLARIFICATION')).toHaveLength(3);
  });

  it('pills get a short label', () => {
    expect(auditActionDisplay(ev('EOD_RESUBMITTED', after)).label).toBe('Resubmit');
    expect(auditActionDisplay(ev('PLAIN_LOG_SUBMITTED', after)).label).toBe('Submit');
  });
});
