import { describe, expect, it } from 'vitest';
import { displayDate } from './date';

describe('displayDate', () => {
  it('shows a stored yyyy-MM-dd date as dd-MM-yyyy, the way Sync shows dates everywhere', () => {
    expect(displayDate('2026-12-01')).toBe('01-12-2026');
    expect(displayDate('2026-11-27')).toBe('27-11-2026');
    expect(displayDate('2027-01-05')).toBe('05-01-2027');
  });

  it('gives the fallback for an empty value', () => {
    expect(displayDate(null)).toBe('');
    expect(displayDate(undefined, '—')).toBe('—');
    expect(displayDate('', '—')).toBe('—');
  });

  it('returns anything that is not a plain date unchanged', () => {
    expect(displayDate('not a date')).toBe('not a date');
    expect(displayDate('2026-12-01T10:00:00Z')).toBe('2026-12-01T10:00:00Z');
  });
});
