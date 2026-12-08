import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { ADMIN_STATUS_AUDIT_PATH, getNavPaths, getNavSections, isNavGroup } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const caps: ServerUserCapabilities = {
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
};

const items = (role: Role): NavItem[] =>
  getNavSections(role, caps).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));

describe('"Status Report Audit": its own left-nav entry for Admin and Super Admin', () => {
  it('has the agreed path', () => {
    expect(ADMIN_STATUS_AUDIT_PATH).toBe('/admin/status-report-audit');
  });

  it.each<Role>(['admin', 'superadmin'])('%s has exactly one entry, under Administration, separate from the general Audit Log', (role) => {
    const found = items(role).filter(i => i.path === ADMIN_STATUS_AUDIT_PATH);
    expect(found).toHaveLength(1);
    expect(found[0].label).toBe('Status Report Audit');
    const section = getNavSections(role, caps).find(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === ADMIN_STATUS_AUDIT_PATH));
    expect(section?.section).toBe('Administration');
    expect(getNavPaths(role)).toContain(ADMIN_STATUS_AUDIT_PATH);
    // the general Audit Log, where there is one, is a different entry
    expect(items(role).filter(i => i.label === 'Audit Log').every(i => i.path === '/admin/audit')).toBe(true);
  });

  it.each<Role>(['pm', 'employee'])('%s never gets it (the server answers 403 as well)', (role) => {
    expect(items(role).filter(i => i.path === ADMIN_STATUS_AUDIT_PATH)).toHaveLength(0);
    expect(getNavPaths(role)).not.toContain(ADMIN_STATUS_AUDIT_PATH);
  });

  it('keeps nav keys unique', () => {
    for (const role of ['admin', 'superadmin'] as Role[]) {
      const keys = items(role).map(i => i.key);
      expect(new Set(keys).size).toBe(keys.length);
    }
  });

  it('is a registered route', () => {
    const app = readFileSync(resolve(process.cwd(), 'src/App.tsx'), 'utf8');
    expect(app).toContain('path="/admin/status-report-audit"');
    expect(app).toContain("import('./pages/admin/StatusReportAudit')");
  });
});
