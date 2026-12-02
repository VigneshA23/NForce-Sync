import { describe, expect, it } from 'vitest';
import type { DailyBody } from './dailyValidator';
import { groupWeeklyBySection, isMonday, validateWeekly, weeklyFormatIssues } from './weeklyValidator';

/**
 * The client twin of the server's WeeklyReportValidator: the Daily format rules unchanged, only the project / week / summary required,
 * a Monday week, and the same weekly wording. (The Java tests assert the same cases against the server.)
 */

const body = (over: Partial<DailyBody> = {}): DailyBody => ({ projectId: 10, date: '2026-11-23', summary: 'A short summary', ...over });
const paths = (b: DailyBody, f = validateWeekly) => f(b).map(i => i.path);

describe('what is required', () => {
  it('only the project, the week and the summary', () => {
    expect(validateWeekly(body())).toEqual([]);
    const all = validateWeekly({ projectId: null, date: '', summary: '  ' });
    expect(all.map(i => i.path)).toEqual(['details.project', 'details.date', 'summaryBlock.summary']);
    expect(all.every(i => !i.format)).toBe(true);
    expect(all.map(i => i.message)).toEqual(['Project is required', 'Week starting is required', 'Summary is required']);
  });

  it('nothing stricter than daily: scope, tests, defects, plan, sprint and the people are optional', () => {
    expect(validateWeekly(body({ tests: [{}], plan: [''], defects: {} }))).toEqual([]);
  });
});

describe('the Daily format rules still apply to what is typed', () => {
  it('a bad number, an over-long summary and an executed > planned row', () => {
    expect(paths(body({ defects: { raised: 'two' } }), weeklyFormatIssues)).toEqual(['defects[0].raised']);
    expect(paths(body({ summary: 'x'.repeat(4001) }), weeklyFormatIssues)).toEqual(['summaryBlock.summary']);
    const row = validateWeekly(body({ tests: [{ module: 'Login', planned: '5', executed: '9' }] }));
    expect(row.some(i => i.path === 'tests[0].executed' && i.format)).toBe(true);
  });

  it('sprint dates are judged only when both are typed', () => {
    expect(paths(body({ sprintStart: '2026-11-20', sprintEnd: '2026-11-10' }))).toEqual(['details.sprintEnd']);
    expect(validateWeekly(body({ sprintStart: '2026-11-20' }))).toEqual([]);
  });
});

describe('the week', () => {
  it('must start on a Monday, and a wrong day cannot even be saved', () => {
    expect(isMonday('2026-11-23')).toBe(true);
    expect(isMonday('2026-11-24')).toBe(false);
    expect(isMonday('2026-02-30')).toBe(false);
    expect(isMonday('')).toBe(false);
    const issues = weeklyFormatIssues(body({ date: '2026-11-24' }));
    expect(issues).toEqual([{ path: 'details.date', section: 'Details', label: 'Week starting', message: 'The week must start on a Monday (Tuesday 11/24/2026 is not one).', format: true }]);
    expect(weeklyFormatIssues(body({ date: '' }))).toEqual([]);   // no week yet is a draft
  });
});

describe('worded for a week, the same as the server', () => {
  it('"tomorrow" and "today" never appear', () => {
    const b = body({ date: '2026-13-45', status: 'Purple', defects: { raised: 'two', closed: 'x' }, plan: ['p'.repeat(501)] });
    const issues = validateWeekly(b);
    expect(issues.find(i => i.path === 'details.date')).toMatchObject({ label: 'Week starting', message: 'Week starting must be a valid date' });
    expect(issues.find(i => i.path === 'details.status')!.message).toMatch(/^Status this week must be one of/);
    expect(issues.find(i => i.path === 'defects[0].raised')!.message).toContain('Raised this week');
    expect(issues.find(i => i.path === 'defects[0].closed')!.message).toContain('Closed this week');
    expect(issues.find(i => i.path === 'plan[0]')).toMatchObject({ section: 'Plan for next week' });
    expect(issues.map(i => `${i.section} ${i.label} ${i.message}`).join(' ')).not.toMatch(/tomorrow|today/i);
  });

  it('groups by the weekly section order', () => {
    const groups = groupWeeklyBySection(validateWeekly(body({ summary: '', defects: { raised: 'two' }, plan: ['p'.repeat(501)] })));
    expect(groups.map(g => g.section)).toEqual(['Summary', 'Defects raised this week', 'Plan for next week']);
  });
});
