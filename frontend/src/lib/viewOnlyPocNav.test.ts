import { describe, expect, it } from 'vitest';
import { PROJECT_STATUS_SECTION, STATUS_REPORT_PATH, POC_STATUS_HISTORY_PATH, getNavPaths, getNavSections, isNavGroup } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const caps = (over: Partial<ServerUserCapabilities> = {}): ServerUserCapabilities => ({
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true, ...over,
});

const allItems = (role: Role, c: ServerUserCapabilities): NavItem[] =>
  getNavSections(role, c).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));

/** SYNC-922: a POC of an On Hold, Inactive or Completed project keeps the Status Reports page (view-only). */
describe('a POC whose project is on hold, inactive or completed keeps the Status Report pages (SYNC-922)', () => {
  const viewOnly = caps({ pocProjectIds: [], pocViewProjectIds: [7] });

  it.each(['employee', 'pm', 'admin'] as Role[])('%s: the Status Report item and the Daily Project Status History are still in the menu', role => {
    const paths = allItems(role, viewOnly).map(i => i.path);
    expect(paths).toContain(STATUS_REPORT_PATH);
    expect(paths).toContain(POC_STATUS_HISTORY_PATH);
    expect(getNavSections(role, viewOnly).some(s => s.section === PROJECT_STATUS_SECTION)).toBe(true);
  });

  it('the pages are allowed routes for them, so a refresh does not send them to the Dashboard', () => {
    const paths = getNavPaths('employee', viewOnly);
    expect(paths).toContain(STATUS_REPORT_PATH);
    expect(paths).toContain(POC_STATUS_HISTORY_PATH);
  });

  it('a person who is POC of nothing has neither', () => {
    const none = caps({ pocProjectIds: [], pocViewProjectIds: [] });
    const paths = allItems('employee', none).map(i => i.path);
    expect(paths).not.toContain(STATUS_REPORT_PATH);
    expect(paths).not.toContain(POC_STATUS_HISTORY_PATH);
  });

  it('an older server that only sends pocProjectIds behaves as before', () => {
    const paths = allItems('employee', caps({ pocProjectIds: [3] })).map(i => i.path);
    expect(paths).toContain(STATUS_REPORT_PATH);
  });
});
