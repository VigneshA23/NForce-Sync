import { describe, expect, it } from 'vitest';
import { groupByProjectMonth } from './groupReports';
import { formatDay, formatIst, monthLabel } from './statusReportFormat';

const r = (id: number, projectId: number, projectName: string, reportDate: string) => ({ id, projectId, projectName, reportDate });

describe('groupByProjectMonth (SYNC-725 layout)', () => {
  it('groups project A-Z, then month newest first, then date newest first', () => {
    const groups = groupByProjectMonth([
      r(1, 2, 'Beta', '2026-11-03'), r(2, 1, 'Alpha', '2026-11-20'), r(3, 1, 'Alpha', '2026-12-01'),
      r(4, 1, 'Alpha', '2026-11-25'), r(5, 2, 'Beta', '2026-12-04'),
    ]);
    expect(groups.map(g => g.projectName)).toEqual(['Alpha', 'Beta']);
    expect(groups[0].months.map(m => m.key)).toEqual(['2026-12', '2026-11']);
    expect(groups[0].months[1].rows.map(x => x.id)).toEqual([4, 2]);
    expect(groups[0].count).toBe(3);
    expect(groups[1].months.map(m => m.rows.map(x => x.id))).toEqual([[5], [1]]);
  });

  it('is empty for no rows and keeps same-day rows in a stable order', () => {
    expect(groupByProjectMonth([])).toEqual([]);
    const g = groupByProjectMonth([r(1, 1, 'A', '2026-11-02'), r(9, 1, 'A', '2026-11-02')]);
    expect(g[0].months[0].rows.map(x => x.id)).toEqual([9, 1]);
  });
});

describe('statusReportFormat', () => {
  it('formats days, months and IST instants', () => {
    expect(formatDay('2026-12-07')).toBe('07-12-2026');
    expect(formatDay(null)).toBe('');
    expect(monthLabel('2026-12-01')).toBe('December 2026');
    expect(formatIst('2026-12-07T14:35:00Z')).toBe('07-12-2026 08:05 PM IST');
    expect(formatIst(null)).toBe('');
  });
});
