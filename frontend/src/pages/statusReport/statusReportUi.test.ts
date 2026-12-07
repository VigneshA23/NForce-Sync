import { describe, expect, it } from 'vitest';
import { formatDate } from '../../lib/date';
import { formatDayInZone } from './statusReportUi';

describe('formatDayInZone', () => {
  it('reads the day in the named zone: 20:00 UTC on 26 Nov is 27 Nov in India, and 12:00 on the 26th in Los Angeles', () => {
    expect(formatDayInZone('2026-11-26T20:00:00Z', 'Asia/Kolkata')).toBe('27-11-2026');
    expect(formatDayInZone('2026-11-26T20:00:00Z', 'UTC')).toBe('26-11-2026');
    expect(formatDayInZone('2026-11-26T20:00:00Z', 'America/Los_Angeles')).toBe('26-11-2026');
  });

  it('the same instant is a different day in UTC and in the business zone around midnight, both ways', () => {
    expect(formatDayInZone('2026-11-26T18:29:59Z', 'Asia/Kolkata')).toBe('26-11-2026');   // 23:59:59 in India
    expect(formatDayInZone('2026-11-26T18:30:00Z', 'Asia/Kolkata')).toBe('27-11-2026');   // 00:00:00 in India
    expect(formatDayInZone('2026-11-27T03:00:00Z', 'America/Los_Angeles')).toBe('26-11-2026');
  });

  it('pads day and month', () => {
    expect(formatDayInZone('2026-03-05T10:00:00Z', 'UTC')).toBe('05-03-2026');
  });

  it('without a zone, or with one the runtime rejects, it falls back to the browser\'s day (the old behaviour)', () => {
    const iso = '2026-11-26T10:00:00Z';
    expect(formatDayInZone(iso)).toBe(formatDate(new Date(iso)));
    expect(formatDayInZone(iso, null)).toBe(formatDate(new Date(iso)));
    expect(formatDayInZone(iso, 'Not/AZone')).toBe(formatDate(new Date(iso)));
  });

  it('an unreadable timestamp is an empty string, never "NaN"', () => {
    expect(formatDayInZone('not a date', 'Asia/Kolkata')).toBe('');
  });
});
