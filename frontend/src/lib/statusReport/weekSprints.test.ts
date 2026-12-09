import { describe, expect, it } from 'vitest';
import { weekSprints } from './weekSprints';

const PLAN = [{ number: 8, startDate: '2026-10-30', endDate: '2026-11-12' }, { number: 9, startDate: '2026-11-13', endDate: '2026-11-26' }];

describe('the sprints a week falls in', () => {
  it('a week across a sprint boundary shows the last sprint and the next one, read from the plan', () => {
    const w = weekSprints(PLAN, '2026-11-09');
    expect(w.sprint).toBe('8, 9');
    expect(w.start).toBe('2026-10-30');
    expect(w.end).toBe('2026-11-26');
    expect(w.lines).toEqual(['Sprint 8: 30-10-2026 to 12-11-2026', 'Sprint 9: 13-11-2026 to 26-11-2026']);
    expect(w.warning).toBe('');
  });
  it('a week inside one sprint shows that sprint only', () => {
    const w = weekSprints(PLAN, '2026-11-02');
    expect(w.sprint).toBe('8');
    expect(w.warning).toBe('');
  });
  it('the next sprint not being configured asks the POC to request it from the PM', () => {
    const w = weekSprints([PLAN[0]], '2026-11-09');
    expect(w.sprint).toBe('8');
    expect(w.warning).toBe('Sprint 9 has not been configured from 13-11-2026. Please request your Project Manager to add Sprint 9.');
  });
  it('no plan, no sprint for the week, and nothing yet before the plan or the week is known', () => {
    expect(weekSprints([], '2026-11-09').warning).toMatch(/not been configured for this project/);
    expect(weekSprints(PLAN, '2027-03-01').warning).toMatch(/No sprint in the plan covers this week/);
    expect(weekSprints(undefined, '2026-11-09')).toMatchObject({ sprint: '', warning: '' });
    expect(weekSprints(PLAN, '')).toMatchObject({ sprint: '', warning: '' });
  });
});
