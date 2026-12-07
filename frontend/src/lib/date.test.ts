import { describe, expect, it } from 'vitest';
import { displayDate, formatIstDateTime, hoursSince } from './date';

describe('formatIstDateTime', () => {
  it('shows a UTC timestamp in India time, whatever the browser zone is', () => {
    expect(formatIstDateTime('2026-11-23T10:30:00Z')).toBe('23-11-2026, 4:00 PM IST');
    // 20:00 UTC on the 23rd is already the 24th, 01:30 AM in India
    expect(formatIstDateTime('2026-11-23T20:00:00Z')).toBe('24-11-2026, 1:30 AM IST');
  });

  it('is empty for a missing or unreadable timestamp', () => {
    expect(formatIstDateTime(null)).toBe('');
    expect(formatIstDateTime('nonsense')).toBe('');
  });
});

describe('hoursSince', () => {
  const now = new Date('2026-11-25T12:00:00Z');
  it('counts whole hours, never negative', () => {
    expect(hoursSince('2026-11-25T09:30:00Z', now)).toBe(2);
    expect(hoursSince('2026-11-23T12:00:00Z', now)).toBe(48);
    expect(hoursSince('2026-11-26T12:00:00Z', now)).toBe(0);
  });
  it('is null for a missing or unreadable timestamp', () => {
    expect(hoursSince(null, now)).toBeNull();
    expect(hoursSince('x', now)).toBeNull();
  });
});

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
