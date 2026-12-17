import { describe, it, expect } from 'vitest';
import { ALL_ROLES, getLeadNavPaths, getNavPaths } from '../nav';
import { canNavigateTo, pageIdFor, resolvePageTarget } from './pageTargets';

// The registry's pageIds/roles, mirrored from backend/src/main/resources/ai-knowledge/pages/registry.yaml
// (kept honest by that file's own PageRegistryParityTest against nav.ts on the backend side).
const REACHABLE: Array<[string, (typeof ALL_ROLES)[number]]> = [
  ['dashboard', 'employee'],
  ['dashboard', 'pm'],
  ['dashboard', 'admin'],
  ['dashboard', 'superadmin'],
  ['eod-submit', 'employee'],
  ['eod-history', 'employee'],
  ['eod-inbox', 'employee'],
  ['eod-inbox', 'pm'],
  ['team-eod-inbox', 'employee'],
  ['my-projects', 'employee'],
  ['projects-allocation', 'admin'],
  ['utilization', 'employee'],
  ['utilization', 'pm'],
  ['blockers', 'employee'],
  ['blockers', 'pm'],
  ['approvals', 'employee'],
  ['approvals', 'pm'],
  ['reports', 'employee'],
  ['reports', 'pm'],
  ['user-management', 'admin'],
  ['org-masters', 'admin'],
  ['org-masters', 'superadmin'],
  ['business-rules', 'admin'],
  ['business-rules', 'superadmin'],
  ['roles-access', 'admin'],
  ['audit-log', 'admin'],
  ['reportee-pm-projects', 'superadmin'],
  ['reportee-pm-eod', 'superadmin'],
  ['reportee-pm-utilization', 'superadmin'],
  ['ai-assistant-admin', 'superadmin'],
];

const PLACEHOLDER_OR_UNKNOWN: Array<[string, (typeof ALL_ROLES)[number]]> = [
  ['user-management', 'employee'],
  ['audit-log', 'employee'],
  ['not-a-real-page', 'employee'],
];

describe('resolvePageTarget', () => {
  it('resolves every reachable pageId+role pair to a route that is actually in that role\'s live nav', () => {
    for (const [pageId, role] of REACHABLE) {
      const target = resolvePageTarget(pageId, role);
      expect(target, `${pageId} for ${role} should resolve`).not.toBeNull();
      expect(getNavPaths(role).includes(target!.route) || (role === "employee" && getLeadNavPaths().includes(target!.route)) || isSharedRoute(target!.route)).toBe(true);
    }
  });

  it('never resolves a placeholder, unauthorized, or unknown pageId', () => {
    for (const [pageId, role] of PLACEHOLDER_OR_UNKNOWN) {
      expect(resolvePageTarget(pageId, role), `${pageId} for ${role} should NOT resolve`).toBeNull();
    }
  });

  it('resolves shared pages for every role', () => {
    for (const role of ALL_ROLES) {
      for (const pageId of ['notifications', 'profile', 'change-password', 'preferences']) {
        expect(resolvePageTarget(pageId, role), `${pageId} for ${role}`).not.toBeNull();
      }
    }
  });
});

describe('canNavigateTo', () => {
  it('mirrors resolvePageTarget', () => {
    expect(canNavigateTo('eod-submit', 'employee')).toBe(true);
    expect(canNavigateTo('dashboard', 'employee')).toBe(true);
    expect(canNavigateTo('audit-log', 'employee')).toBe(false);
  });
});

describe('pageIdFor', () => {
  it('reverse-resolves a known route to its pageId for that role', () => {
    expect(pageIdFor('employee', '/dashboard')).toBe('dashboard');
    expect(pageIdFor('pm', '/projects/dashboard')).toBe('dashboard');
    expect(pageIdFor('employee', '/team/reports')).toBe('reports');
  });

  it('returns null for a route not in the map', () => {
    expect(pageIdFor('employee', '/nonexistent')).toBeNull();
  });

  it('does not leak one role\'s route mapping onto another role\'s query', () => {
    // "/dashboard" is only the Employee's dashboard route — a PM asking about their own current
    // page must never be told it maps to "dashboard" from an Employee-built cache.
    expect(pageIdFor('pm', '/dashboard')).toBeNull();
    expect(pageIdFor('employee', '/dashboard')).toBe('dashboard');
  });
});

function isSharedRoute(route: string): boolean {
  return ['/notifications', '/profile', '/change-password', '/preferences'].includes(route);
}

describe('Status Report pages (SYNC-832)', () => {
  const none = {
    leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
    hasDirectReports: false, eodForm: null, submitsEod: false,
  } as const;

  it('offers the POC pages only to someone who is a POC', () => {
    const poc = { ...none, pocProjectIds: [7] };
    expect(resolvePageTarget('status-report', 'employee', poc)?.route).toBe('/status-report');
    expect(resolvePageTarget('poc-status-history', 'employee', poc)?.route).toBe('/status-report/history');
    expect(resolvePageTarget('status-report', 'employee', none)).toBeNull();
    expect(resolvePageTarget('status-report', 'employee')).toBeNull();
  });

  it('offers Report Review only when the server says it is visible, and never for an Employee', () => {
    expect(resolvePageTarget('report-review', 'pm', { ...none, statusReviewVisible: true })?.route).toBe('/report-review');
    expect(resolvePageTarget('report-review', 'admin', { ...none, statusReviewVisible: true })?.route).toBe('/report-review');
    expect(resolvePageTarget('report-review', 'pm', none)).toBeNull();
    expect(resolvePageTarget('report-review', 'employee', { ...none, statusReviewVisible: true })).toBeNull();
  });

  it('keeps the Admin and PM list pages tied to their own role', () => {
    expect(resolvePageTarget('admin-status-reports', 'admin')?.route).toBe('/admin/status-reports');
    expect(resolvePageTarget('admin-status-reports', 'pm')).toBeNull();
    expect(resolvePageTarget('pm-status-reports', 'pm')?.route).toBe('/projects/status-reports');
    expect(resolvePageTarget('pm-status-reports', 'employee')).toBeNull();
  });
});
