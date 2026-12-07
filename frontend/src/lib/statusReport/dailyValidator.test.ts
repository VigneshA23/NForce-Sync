import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { formatIssues, groupBySection, parseWhole, validate, type DailyBody, type DailyIssue } from './dailyValidator';

/** The frontend half of the validator parity check: the SAME file the Java DailyReportValidatorSharedCasesTest reads. */
const FILE = resolve(process.cwd(), '../backend/src/test/resources/statusreport/daily-validator-cases.json');
const shared = JSON.parse(readFileSync(FILE, 'utf8')) as {
  cases: { name: string; body: DailyBody; total: number; formatCount: number; bySection: Record<string, number>; issues: DailyIssue[] }[];
};

const sectionCounts = (issues: DailyIssue[]) => {
  const m: Record<string, number> = {};
  for (const i of issues) m[i.section] = (m[i.section] ?? 0) + 1;
  return m;
};

describe('parity with the server validator (shared cases)', () => {
  it('the shared file is present and not truncated', () => {
    expect(shared.cases.length).toBeGreaterThanOrEqual(50);
  });

  it.each(shared.cases.map(c => [c.name, c] as const))('%s', (_name, c) => {
    const actual = validate(c.body);
    expect(actual).toEqual(c.issues);                       // same issues, same order, same path/section/label/message/format
    expect(actual.length).toBe(c.total);
    expect(formatIssues(c.body).length).toBe(c.formatCount);
    expect(sectionCounts(actual)).toEqual(c.bySection);
  });
});

describe('the empty form', () => {
  const empty = shared.cases[0];

  it('is the form the page starts with and gives 25 to fix: Details 8, Summary 4, Test execution 7, Defects 5, Plan 1', () => {
    expect(empty.name).toBe('the empty form the page starts with');
    const issues = validate({ tests: [{}], blockers: [], plan: [''] });
    expect(issues).toHaveLength(25);
    expect(sectionCounts(issues)).toEqual({ Details: 8, Summary: 4, 'Test execution': 7, 'Defects raised today': 5, 'Plan for tomorrow': 1 });
  });

  it('has no format issue, so a half-filled draft can be saved', () => {
    expect(formatIssues({ tests: [{}], blockers: [], plan: [''] })).toEqual([]);
  });

  it('groups by section in the order the form shows them and leaves empty sections out', () => {
    const groups = groupBySection(validate({ tests: [{}], blockers: [], plan: [''] }));
    expect(groups.map(g => [g.section, g.issues.length])).toEqual([
      ['Details', 8], ['Summary', 4], ['Test execution', 7], ['Defects raised today', 5], ['Plan for tomorrow', 1],
    ]);
  });
});

describe('whole numbers follow BigDecimal, as the server does', () => {
  it.each([['5', 5], ['5.0', 5], [' 7 ', 7], ['1e3', 1000], ['+4', 4], ['0', 0], ['-0', 0], ['00012', 12]])('%s is %s', (s, n) => {
    expect(parseWhole(s)).toBe(n);
  });
  it.each([['5.5'], ['abc'], [''], ['.'], ['e5'], ['1e-1'], ['1e999999999999'], ['1,000'], ['0x10']])('%s is not a whole number', (s) => {
    expect(parseWhole(s)).toBeNull();
  });
});
