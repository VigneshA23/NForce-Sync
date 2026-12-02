/**
 * The preview's totals row and "% of planned executed", checked against the SAME cases file the Excel export is checked with
 * (backend: DailyReportExcelTest reads statusreport/daily-totals-cases.json). What the page shows and what the file contains are the
 * same numbers by test, not by hope. Change a rule in both places and in that file.
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { emptyTestRow, executedSummary, testTotals, type TestRowValues } from './reportForm';

const FILE = resolve(process.cwd(), '../backend/src/test/resources/statusreport/daily-totals-cases.json');
const shared = JSON.parse(readFileSync(FILE, 'utf8')) as {
  cases: { name: string; tests: Partial<Record<keyof TestRowValues, string | null>>[]; totals: Record<string, number>; summary: string }[];
};

const rowFrom = (t: Partial<Record<keyof TestRowValues, string | null>>): TestRowValues => ({
  ...emptyTestRow(),
  module: 'm', remarks: 'r',
  ...Object.fromEntries(Object.entries(t).map(([k, v]) => [k, v ?? ''])),
});

describe('the shared totals cases (the same file the Excel export is tested with)', () => {
  it('has the cases', () => {
    expect(shared.cases.length).toBeGreaterThanOrEqual(10);
  });

  for (const c of shared.cases) {
    it(c.name, () => {
      const totals = testTotals(c.tests.map(rowFrom));
      expect(totals).toEqual(c.totals);
      expect(executedSummary(totals)).toBe(c.summary);
    });
  }
});

describe('executedSummary', () => {
  it('rounds half up in whole-number arithmetic, never by floating point', () => {
    const t = (planned: number, executed: number) => executedSummary({ planned, executed, passed: 0, failed: 0, blocked: 0 });
    expect(t(200, 29)).toBe('15% of planned executed');    // 14.5 exactly: 29/200*100 is 14.499999999999998 in floating point
    expect(t(8, 1)).toBe('13% of planned executed');       // 12.5
    expect(t(3, 1)).toBe('33% of planned executed');
    expect(t(3, 2)).toBe('67% of planned executed');
    expect(t(0, 5)).toBe('No tests planned');
  });
});
