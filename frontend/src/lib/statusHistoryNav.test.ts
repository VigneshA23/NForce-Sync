import { describe, expect, it } from 'vitest';
import { POC_STATUS_HISTORY_PATH, getNavPaths, getNavSections, isNavGroup } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const base: ServerUserCapabilities = {
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
};
const poc: ServerUserCapabilities = { ...base, pocProjectIds: [5] };

const entries = (role: Role, caps: ServerUserCapabilities) => getNavSections(role, caps).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])) as NavItem[]);
const sectionOf = (role: Role, caps: ServerUserCapabilities) =>
  getNavSections(role, caps).find(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === POC_STATUS_HISTORY_PATH));

describe('"Daily Project Status History" (POC)', () => {
  it('has the agreed path and label', () => {
    expect(POC_STATUS_HISTORY_PATH).toBe('/status-report/history');
    expect(entries('employee', poc).find(i => i.path === POC_STATUS_HISTORY_PATH)?.label).toBe('Daily Project Status History');
  });

  it.each<Role>(['employee', 'pm', 'admin', 'superadmin'])('%s sees it only while POC of at least one project', (role) => {
    expect(entries(role, poc).filter(i => i.path === POC_STATUS_HISTORY_PATH)).toHaveLength(1);
    expect(entries(role, base).filter(i => i.path === POC_STATUS_HISTORY_PATH)).toHaveLength(0);
    expect(entries(role, { ...base, pocProjectIds: [] }).filter(i => i.path === POC_STATUS_HISTORY_PATH)).toHaveLength(0);
    expect(getNavPaths(role, poc)).toContain(POC_STATUS_HISTORY_PATH);
    expect(getNavPaths(role, base)).not.toContain(POC_STATUS_HISTORY_PATH);
  });

  it('sits right after My EOD History for an employee, and in My Work for an employee who also leads', () => {
    const items = sectionOf('employee', poc)!.items as NavItem[];
    const i = items.findIndex(e => e.key === 'eod-history');
    expect(items[i + 1].path).toBe(POC_STATUS_HISTORY_PATH);
    const leader = { ...poc, leadsProjectIds: [1], leadsProjectNames: ['A'] };
    expect(sectionOf('employee', leader)?.section).toBe('My Work');
    expect(entries('employee', leader).filter(i2 => i2.path === POC_STATUS_HISTORY_PATH)).toHaveLength(1);
  });

  it('a POC with no My Work group finds it under Project Status, exactly once', () => {
    expect(sectionOf('admin', { ...poc, submitsEod: false })?.section).toBe('Project Status');
    expect(sectionOf('admin', poc)?.section).toBe('My EOD');   // an admin who submits EODs has My EOD History, so it sits beside it
  });
});
