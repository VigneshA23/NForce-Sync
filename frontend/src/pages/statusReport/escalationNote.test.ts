import { describe, expect, it } from 'vitest';
import { escalationNote } from './ReportDetail';

describe('escalation note speaks to the reader (SYNC-914 / SYNC-915)', () => {
  it('tells the Team Lead, in the second person, it moved to the Project Manager', () => {
    const t = escalationNote('employee');
    expect(t).toBe('This report was not reviewed within the expected time, so it has been escalated to the Project Manager. You can still approve or reject it.');
    expect(t).not.toContain('the Team Lead did not');
  });
  it('tells the Project Manager why they received it and what they can do', () => {
    expect(escalationNote('pm')).toBe('This report was not reviewed by the Team Lead within the expected time, so it has been escalated to you. You can approve or reject it.');
  });
  it('keeps a neutral sentence for anyone else', () => {
    expect(escalationNote('admin')).toContain('the Team Lead did not decide in time');
    expect(escalationNote(undefined)).toContain('Project Manager may decide');
  });
});
