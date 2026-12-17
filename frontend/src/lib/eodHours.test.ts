import { describe, expect, it } from 'vitest';
import { adjustmentHoursFor, effectiveLoggedHoursFor, shortfallLabel } from './eodHours';

describe('SYNC-889 remaining hours', () => {
  it('reads 0.01 when 7.99 of 8 is logged (was 0.02 after rounding to whole minutes)', () => {
    expect(shortfallLabel(8, effectiveLoggedHoursFor(7.99, 0, false))).toBe('0.01');
  });

  it('reads 0.05 when 7.95 of 8 is logged, never 0.0', () => {
    expect(shortfallLabel(8, effectiveLoggedHoursFor(7.95, 0, false))).toBe('0.05');
  });

  it('never understates a real shortfall as 0.00', () => {
    expect(shortfallLabel(8, 7.995)).toBe('0.01');
    expect(shortfallLabel(8, 7.9991)).toBe('0.01');
  });

  it('reads common values exactly', () => {
    expect(shortfallLabel(8, 7.5)).toBe('0.50');
    expect(shortfallLabel(8, 6)).toBe('2.00');
    expect(shortfallLabel(8, 0)).toBe('8.00');
    expect(shortfallLabel(4, 3.75)).toBe('0.25');
  });

  it('is 0.00 once the target is met or exceeded', () => {
    expect(shortfallLabel(8, 8)).toBe('0.00');
    expect(shortfallLabel(8, 9.5)).toBe('0.00');
  });
});

describe('logged hours with a time adjustment', () => {
  it('keeps task hours exact and credits the adjustment like the server (hours rounded to 2 decimals)', () => {
    expect(adjustmentHoursFor(45, true)).toBe(0.75);
    expect(adjustmentHoursFor(50, true)).toBe(0.83); // 0.8333 -> 0.83, same as EodService
    expect(adjustmentHoursFor(45, false)).toBe(0);
    expect(effectiveLoggedHoursFor(7.25, 45, true)).toBeCloseTo(8, 10);
  });

  it('a 7.99h day with a 30 minute adjustment is complete', () => {
    expect(shortfallLabel(8, effectiveLoggedHoursFor(7.99, 30, true))).toBe('0.00');
  });
});
