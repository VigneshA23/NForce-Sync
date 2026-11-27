import { describe, expect, it } from 'vitest';
import { STATUS_REPORT_POC_PATH, detailCrumbFor, getNavItem, getNavPaths, getNavSections, isNavGroup, navPathFor } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const caps = (over: Partial<ServerUserCapabilities> = {}): ServerUserCapabilities => ({
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true, ...over,
});

const flat = (role: Role, c: ServerUserCapabilities): NavItem[] =>
  getNavSections(role, c).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));

const pocItems = (role: Role, c: ServerUserCapabilities) => flat(role, c).filter(i => i.path === STATUS_REPORT_POC_PATH);

describe('Status Report POC sidebar item (Story 1): the Project Manager role only', () => {
  it('is in the PM role\'s own Projects section, with the agreed label and path', () => {
    const projects = getNavSections('pm', caps()).find(s => s.section === 'Projects')!;
    const item = projects.items.find(e => !isNavGroup(e) && (e as NavItem).path === STATUS_REPORT_POC_PATH) as NavItem;
    expect(item).toBeTruthy();
    expect(item.label).toBe('Status Report POC');
    expect(item.path).toBe('/projects/status-report-poc');
    expect(item.key).toBe('pm-poc');
  });

  it('shows once for a PM, whatever their capabilities (it is role-based, not capability-gated)', () => {
    expect(pocItems('pm', caps({ managesProjectIds: [] }))).toHaveLength(1);              // a PM who manages nothing yet
    expect(pocItems('pm', caps({ managesProjectIds: [4, 7] }))).toHaveLength(1);          // no duplicate from the appended PM nav
    expect(pocItems('pm', caps({ leadsProjectIds: [9], managesProjectIds: [4] }))).toHaveLength(1);
    expect(getNavPaths('pm')).toContain(STATUS_REPORT_POC_PATH);                         // and with no capabilities at all
  });

  it.each<Role>(['employee', 'admin', 'superadmin'])(
    '%s never gets it — not even one who holds pm_id on a project (the PM nav appended for them is stripped of it)',
    (role) => {
      expect(pocItems(role, caps())).toHaveLength(0);
      const manages = caps({ managesProjectIds: [4], managesProjectNames: ['Arena'] });
      expect(pocItems(role, manages)).toHaveLength(0);
      // ...while the rest of the PM nav IS still appended for them, proving the strip is targeted
      expect(flat(role, manages).some(i => i.path === '/projects/dashboard')).toBe(true);
      expect(getNavPaths(role, manages)).not.toContain(STATUS_REPORT_POC_PATH);
    },
  );

  it('is not offered to a Team Lead (an employee who leads a project) either', () => {
    expect(pocItems('employee', caps({ leadsProjectIds: [3], leadsProjectNames: ['Sync'] }))).toHaveLength(0);
    expect(getNavPaths('employee', caps({ leadsProjectIds: [3] }))).not.toContain(STATUS_REPORT_POC_PATH);
  });

  it('is a different item from the Story 4 "Status Report" (not built here): no /status-reports path, no plain "Status Report" label', () => {
    const items = flat('pm', caps({ managesProjectIds: [1] }));
    expect(items.some(i => i.path === '/status-reports')).toBe(false);
    expect(items.some(i => i.label === 'Status Report')).toBe(false);
    expect(new Set(items.map(i => i.key)).size).toBe(items.length);   // keys stay unique
  });
});

describe('route guard and breadcrumb for the settings page under it', () => {
  const settings = '/projects/12/settings';

  it('a project\'s settings page is governed by the Status Report POC item: the PM may open it, everyone else is refused', () => {
    expect(navPathFor(settings)).toBe(STATUS_REPORT_POC_PATH);
    const allowed = (role: Role, c?: ServerUserCapabilities) => getNavPaths(role, c).includes(navPathFor(settings));
    expect(allowed('pm')).toBe(true);
    expect(allowed('pm', caps({ managesProjectIds: [12] }))).toBe(true);
    expect(allowed('employee')).toBe(false);
    expect(allowed('employee', caps({ managesProjectIds: [12] }))).toBe(false);
    expect(allowed('admin', caps({ managesProjectIds: [12] }))).toBe(false);
    expect(allowed('superadmin', caps({ managesProjectIds: [12] }))).toBe(false);
  });

  it('the list page itself is allowed for the PM and refused for the other roles', () => {
    expect(getNavPaths('pm', caps())).toContain(navPathFor(STATUS_REPORT_POC_PATH));
    for (const role of ['employee', 'admin', 'superadmin'] as Role[]) {
      expect(getNavPaths(role, caps({ managesProjectIds: [1] }))).not.toContain(navPathFor(STATUS_REPORT_POC_PATH));
    }
  });

  it('the breadcrumb reads "Sync / Status Report POC / Project settings" and the sidebar keeps the item highlighted', () => {
    const parentItem = getNavItem('pm', navPathFor(settings), caps())?.item;
    expect(parentItem?.label).toBe('Status Report POC');                 // the middle level
    expect(detailCrumbFor(settings)).toBe('Project settings');           // the last level
    // Shell highlights an item when navPathFor(location.pathname) === item.path
    expect(navPathFor(settings)).toBe(parentItem?.path);
  });

  it('only a numeric id under /projects gets the extra crumb; ordinary pages have none', () => {
    expect(detailCrumbFor('/projects/12/settings')).toBe('Project settings');
    expect(detailCrumbFor('/projects/abc/settings')).toBeUndefined();
    expect(detailCrumbFor('/projects/dashboard')).toBeUndefined();
    expect(detailCrumbFor(STATUS_REPORT_POC_PATH)).toBeUndefined();
  });
});
