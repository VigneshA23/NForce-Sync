import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { ADMIN_EXCUSES_PATH, getNavPaths, getNavSections, isNavGroup } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const caps: ServerUserCapabilities = {
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
};

const items = (role: Role): NavItem[] =>
  getNavSections(role, caps).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));

describe('Admin "Report Excuses" page: Admin and Super Admin only (P5)', () => {
  it('has the agreed path', () => {
    expect(ADMIN_EXCUSES_PATH).toBe('/admin/status-report-excuses');
  });

  it.each<Role>(['admin', 'superadmin'])('%s has exactly one entry for it, under Administration', (role) => {
    const found = items(role).filter(i => i.path === ADMIN_EXCUSES_PATH);
    expect(found).toHaveLength(1);
    expect(found[0].label).toBe('Report Excuses');
    const section = getNavSections(role, caps).find(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === ADMIN_EXCUSES_PATH));
    expect(section?.section).toBe('Administration');
    expect(getNavPaths(role)).toContain(ADMIN_EXCUSES_PATH);
  });

  it.each<Role>(['pm', 'employee'])('%s never gets it (the server answers 403 as well)', (role) => {
    expect(items(role).filter(i => i.path === ADMIN_EXCUSES_PATH)).toHaveLength(0);
    expect(getNavPaths(role)).not.toContain(ADMIN_EXCUSES_PATH);
  });

  it('nav keys stay unique for the Admin and the Super Admin', () => {
    for (const role of ['admin', 'superadmin'] as Role[]) {
      const keys = items(role).map(i => i.key);
      expect(new Set(keys).size).toBe(keys.length);
    }
  });
});

describe('App.tsx routes (P5)', () => {
  const app = readFileSync(resolve(process.cwd(), 'src/App.tsx'), 'utf8');

  it('the excuse page is a registered route', () => {
    expect(app).toContain('path="/admin/status-report-excuses"');
    expect(app).toContain("import('./pages/admin/StatusReportExcuses')");
  });

  it('/report-review is the NATIVE page, not the iframe version (which is gone from ProjectStatus)', () => {
    expect(app).toContain('path="/report-review"');
    expect(app).toContain("import('./pages/statusReport/ReportReviewPage')");
    expect(app).not.toContain('m.ReportReviewPage');
    const status = readFileSync(resolve(process.cwd(), 'src/pages/ProjectStatus.tsx'), 'utf8');
    expect(status).not.toContain('ReportReviewPage');
    expect(status).not.toContain("'review'");
  });

  it('Project Workspace stays the iframe item', () => {
    expect(app).toContain('path="/project-workspace"');
    expect(app).toContain('m.ProjectWorkspacePage');
  });
});
