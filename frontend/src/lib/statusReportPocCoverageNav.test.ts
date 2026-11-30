import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { ADMIN_POC_COVERAGE_PATH, getNavPaths, getNavSections, isNavGroup } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const caps: ServerUserCapabilities = {
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
};

const items = (role: Role): NavItem[] =>
  getNavSections(role, caps).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));

describe('Admin "Status Report POC" coverage page: Admin and Super Admin only', () => {
  it('has the agreed path', () => {
    expect(ADMIN_POC_COVERAGE_PATH).toBe('/admin/status-report-poc');
  });

  it.each<Role>(['admin', 'superadmin'])('%s has exactly one entry for it, under Administration', (role) => {
    const found = items(role).filter(i => i.path === ADMIN_POC_COVERAGE_PATH);
    expect(found).toHaveLength(1);
    expect(found[0].label).toBe('Status Report POC');
    const section = getNavSections(role, caps).find(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === ADMIN_POC_COVERAGE_PATH));
    expect(section?.section).toBe('Administration');
    expect(getNavPaths(role)).toContain(ADMIN_POC_COVERAGE_PATH);
  });

  it.each<Role>(['pm', 'employee'])('%s never gets it (the server answers 403 as well)', (role) => {
    expect(items(role).filter(i => i.path === ADMIN_POC_COVERAGE_PATH)).toHaveLength(0);
    expect(getNavPaths(role)).not.toContain(ADMIN_POC_COVERAGE_PATH);
  });

  it('is a registered route in App.tsx, so the nav entry opens something', () => {
    const app = readFileSync(resolve(process.cwd(), 'src/App.tsx'), 'utf8');
    expect(app).toContain('path="/admin/status-report-poc"');
    expect(app).toContain("import('./pages/admin/StatusReportPocCoverage')");
  });
});
