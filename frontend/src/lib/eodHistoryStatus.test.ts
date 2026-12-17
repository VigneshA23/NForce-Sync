import { describe, expect, it } from 'vitest';
import { historyStatusKey } from './eodHistoryStatus';

describe('historyStatusKey (SYNC-919)', () => {
  it('an approved holiday entry reads Holiday, not Approved', () => {
    expect(historyStatusKey({ dayType: 'HOLIDAY', status: 'APPROVED' })).toBe('HOLIDAY');
  });
  it('a working day keeps its own status', () => {
    for (const s of ['DRAFT', 'SUBMITTED', 'APPROVED', 'PARTIALLY_APPROVED', 'REJECTED', 'MISSED']) {
      expect(historyStatusKey({ dayType: 'WORKING_DAY', status: s })).toBe(s);
    }
  });
  it('a holiday entry that is not the approved placeholder keeps its status', () => {
    expect(historyStatusKey({ dayType: 'HOLIDAY', status: 'REJECTED' })).toBe('REJECTED');
  });
  it('weekend and leave days are unchanged', () => {
    expect(historyStatusKey({ dayType: 'WEEKEND', status: 'APPROVED' })).toBe('APPROVED');
    expect(historyStatusKey({ dayType: 'LEAVE', status: 'APPROVED' })).toBe('APPROVED');
  });
  it('no day type keeps the status', () => {
    expect(historyStatusKey({ status: 'APPROVED' })).toBe('APPROVED');
  });
});
