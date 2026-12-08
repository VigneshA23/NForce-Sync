import { describe, expect, it } from 'vitest';
import {
  PROJECT_STATUS_SECTION, PROJECT_WORKSPACE_PATH, REPORT_REVIEW_PATH, STATUS_REPORT_APPROVALS_PATH, STATUS_REPORT_PATH, STATUS_REPORT_POC_PATH,
  detailCrumbFor, getNavItem, getNavPaths, getNavSections, isNavGroup, navPathFor, projectStatusSection,
} from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';
import { resolveAllowedRoute } from './auth';

const caps = (over: Partial<ServerUserCapabilities> = {}): ServerUserCapabilities => ({
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true, ...over,
});

const ROLES: Role[] = ['employee', 'pm', 'admin', 'superadmin'];
const section = (role: Role, c: ServerUserCapabilities) => getNavSections(role, c).find(s => s.section === PROJECT_STATUS_SECTION);
const labels = (role: Role, c: ServerUserCapabilities) =>
  (section(role, c)?.items ?? []).map(e => (isNavGroup(e) ? e.label : (e as NavItem).label));

// CHANGED IN P3: the native "Status Report" item follows ONLY pocProjectIds. The old tests drove it with statusReportMenuVisible
// (the per-role rule) and hid the whole section behind statusAppConfigured; now only Report Review / Project Workspace need that.
// CHANGED IN P5: "Report Review" is native too and follows ONLY the server's statusReviewVisible (not the role, not statusAppConfigured,
// not the flag). Only Project Workspace (still the legacy frame) needs statusAppConfigured. The cases that drove Report Review with a role
// plus statusAppConfigured are rewritten below ("Report Review (native)" and the route guard).

describe('Project Status menu section: the items', () => {
  it('has the agreed labels, paths and keys, distinct from the Story 1 "Status Report POC" item', () => {
    const items = section('pm', caps({ statusAppConfigured: true, pocProjectIds: [1], statusReviewVisible: true }))!.items as NavItem[];
    expect(items.map(i => [i.label, i.path, i.key])).toEqual([
      ['Status Report', '/status-report', 'status-report'],
      ['Report Review', '/report-review', 'report-review'],
    ]);
    expect(STATUS_REPORT_PATH).not.toBe(STATUS_REPORT_POC_PATH);
    expect(STATUS_REPORT_PATH).toBe('/status-report');
    expect(REPORT_REVIEW_PATH).toBe('/report-review');
    const all = getNavSections('pm', caps({ statusAppConfigured: true, pocProjectIds: [1] }))
      .flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));
    expect(all.filter(i => i.path === STATUS_REPORT_POC_PATH)).toHaveLength(1);
    expect(new Set(all.map(i => i.key)).size).toBe(all.length);   // keys stay unique
  });

  it('is the LAST section of the menu', () => {
    const sections = getNavSections('admin', caps({ statusAppConfigured: true, pocProjectIds: [1] }));
    expect(sections[sections.length - 1].section).toBe(PROJECT_STATUS_SECTION);
  });
});

describe('the native "Status Report" item: a pure POC rule', () => {
  it.each(ROLES)('%s: shown when pocProjectIds is not empty, whatever else is set', (role) => {
    expect(labels(role, caps({ pocProjectIds: [7] }))).toContain('Status Report');
  });

  it.each(ROLES)('%s: a non-POC (empty, missing or undefined list) does not get it', (role) => {
    expect(labels(role, caps({ pocProjectIds: [] }))).not.toContain('Status Report');
    expect(labels(role, caps())).not.toContain('Status Report');
    expect(labels(role, caps({ pocProjectIds: undefined }))).not.toContain('Status Report');
  });

  it('a POC of several projects gets ONE item', () => {
    const items = section('employee', caps({ pocProjectIds: [3, 4, 9] }))!.items as NavItem[];
    expect(items.filter(i => i.path === STATUS_REPORT_PATH)).toHaveLength(1);
  });

  it('an old POC loses it: the server drops the project from pocProjectIds and the item goes with it', () => {
    const before = caps({ pocProjectIds: [5] });
    const after = caps({ pocProjectIds: [] });
    expect(getNavPaths('employee', before)).toContain(STATUS_REPORT_PATH);
    expect(getNavPaths('employee', after)).not.toContain(STATUS_REPORT_PATH);
    expect(section('employee', after)).toBeUndefined();   // an employee with nothing else: no empty section either
  });

  it('is independent of statusAppConfigured (the legacy connection / STATUS_APP_URL)', () => {
    for (const role of ROLES) {
      for (const configured of [true, false, undefined]) {
        expect(labels(role, caps({ pocProjectIds: [1], statusAppConfigured: configured }))).toContain('Status Report');
        expect(labels(role, caps({ pocProjectIds: [], statusAppConfigured: configured }))).not.toContain('Status Report');
      }
    }
  });

  it('is independent of the legacy per-role flag statusReportMenuVisible (so of enforcement too)', () => {
    for (const role of ROLES) {
      for (const menu of [true, false, undefined]) {
        expect(labels(role, caps({ pocProjectIds: [1], statusReportMenuVisible: menu }))).toContain('Status Report');
        expect(labels(role, caps({ pocProjectIds: [], statusReportMenuVisible: menu }))).not.toContain('Status Report');
      }
    }
  });

  it('is independent of the role: Super Admin and Admin who are POC get it, an employee who is not does not', () => {
    expect(labels('superadmin', caps({ pocProjectIds: [2] }))).toContain('Status Report');
    expect(labels('admin', caps({ pocProjectIds: [2] }))).toContain('Status Report');
    expect(labels('employee', caps({ pocProjectIds: [] }))).not.toContain('Status Report');
  });

  it('extra sections (Team Lead, managed projects) change nothing', () => {
    expect(labels('employee', caps({ pocProjectIds: [1], leadsProjectIds: [3] }))).toEqual(['Status Report']);
    expect(labels('pm', caps({ pocProjectIds: [1], managesProjectIds: [4] }))).toEqual(['Status Report']);
  });
});

/** What the server answers (statusReviewVisible) for each kind of person: Admin / Super Admin, a PM with a project, a Team Lead (employee role), anyone else. */
const REVIEWERS: { who: string; role: Role; visible: boolean }[] = [
  { who: 'project manager',  role: 'pm',         visible: true },
  { who: 'admin',            role: 'admin',      visible: true },
  { who: 'super admin',      role: 'superadmin', visible: true },
  { who: 'team lead (read-only)', role: 'employee', visible: true },
  { who: 'plain employee',   role: 'employee',   visible: false },
  { who: 'old POC (employee, no project of their own to review)', role: 'employee', visible: false },
];

describe('Report Review (native): follows only the server\'s statusReviewVisible', () => {
  it.each(REVIEWERS)('$who: $visible', ({ role, visible }) => {
    const c = caps({ statusReviewVisible: visible });
    expect(labels(role, c).includes('Report Review')).toBe(visible);
    expect(getNavPaths(role, c).includes(REPORT_REVIEW_PATH)).toBe(visible);
  });

  it('an old POC (still a POC on paper, pocProjectIds empty now) gets neither Status Report nor Report Review', () => {
    const c = caps({ pocProjectIds: [], statusReviewVisible: false, statusAppConfigured: true });
    expect(labels('employee', c)).toEqual(['Project Workspace']);
    expect(getNavPaths('employee', c)).not.toContain(REPORT_REVIEW_PATH);
  });

  it.each(ROLES)('%s: independent of statusAppConfigured, of the POC state and of the old per-role flag', (role) => {
    for (const configured of [true, false, undefined]) {
      for (const poc of [[1], []]) {
        for (const menu of [true, false, undefined]) {
          expect(labels(role, caps({ statusReviewVisible: true, statusAppConfigured: configured, pocProjectIds: poc, statusReportMenuVisible: menu }))).toContain('Report Review');
          expect(labels(role, caps({ statusReviewVisible: false, statusAppConfigured: configured, pocProjectIds: poc, statusReportMenuVisible: menu }))).not.toContain('Report Review');
        }
      }
    }
  });

  it('an older server that does not send the field (undefined) shows no Report Review, whatever the role', () => {
    for (const role of ROLES) expect(labels(role, caps({ statusAppConfigured: true }))).not.toContain('Report Review');
  });

  it('the role alone no longer opens it (an Admin or PM answered false by the server has no item)', () => {
    expect(labels('admin', caps({ statusReviewVisible: false, statusAppConfigured: true }))).not.toContain('Report Review');
    expect(labels('pm', caps({ statusReviewVisible: false, statusAppConfigured: true }))).not.toContain('Report Review');
  });

  it('is ONE item, between Status Report and Project Workspace', () => {
    expect(labels('superadmin', caps({ statusAppConfigured: true, pocProjectIds: [1], statusReviewVisible: true }))).toEqual(['Status Report', 'Report Review', 'Project Workspace']);
    expect(labels('employee', caps({ statusAppConfigured: true, pocProjectIds: [1], statusReviewVisible: true }))).toEqual(['Status Report', 'Report Review', 'Project Workspace']);
  });
});

describe('Project Workspace (still the legacy frame): unchanged rule, still needs the connection', () => {
  const cases: { role: Role; expected: string[] }[] = [
    { role: 'employee',   expected: ['Project Workspace'] },
    { role: 'pm',         expected: [] },
    { role: 'admin',      expected: [] },
    { role: 'superadmin', expected: ['Project Workspace'] },
  ];
  it.each(cases)('$role, connected, not a POC, nothing to review: $expected', ({ role, expected }) => {
    expect(labels(role, caps({ statusAppConfigured: true }))).toEqual(expected);
  });

  it.each(ROLES)('%s: not connected means no Project Workspace, whatever the POC state', (role) => {
    for (const poc of [[1], []]) expect(labels(role, caps({ statusAppConfigured: false, pocProjectIds: poc }))).not.toContain('Project Workspace');
    expect(getNavPaths(role, caps({ pocProjectIds: [1] }))).not.toContain(PROJECT_WORKSPACE_PATH);
  });

  it('Workspace ignores the POC state and the review answer', () => {
    for (const role of ROLES) {
      for (const poc of [[1], []]) {
        for (const review of [true, false]) {
          const l = labels(role, caps({ statusAppConfigured: true, pocProjectIds: poc, statusReviewVisible: review }));
          expect(l.includes('Project Workspace')).toBe(role === 'employee' || role === 'superadmin');
        }
      }
    }
  });
});

describe('the section is hidden when it has nothing to show', () => {
  it.each(ROLES)('%s: not connected and not a POC: no section at all', (role) => {
    expect(section(role, caps({ statusAppConfigured: false }))).toBeUndefined();
    expect(section(role, caps())).toBeUndefined();   // an older server without either field
    expect(projectStatusSection(role, caps())).toBeNull();
  });

  it('an empty section is never rendered, in any combination', () => {
    for (const role of ROLES) {
      for (const configured of [true, false]) {
        for (const poc of [[1], []]) {
          const sections = getNavSections(role, caps({ statusAppConfigured: configured, pocProjectIds: poc }));
          expect(sections.every(s => s.items.length > 0)).toBe(true);
        }
      }
    }
  });

  it('an employee who is not a POC keeps the section only for the Project Workspace, and only when connected', () => {
    expect(labels('employee', caps({ statusAppConfigured: true }))).toEqual(['Project Workspace']);
    expect(section('employee', caps({ statusAppConfigured: false }))).toBeUndefined();
  });

  it('with no capabilities at all (a role-only lookup) nothing Project Status is offered', () => {
    for (const role of ROLES) {
      expect(getNavPaths(role)).not.toContain(STATUS_REPORT_PATH);
      expect(getNavPaths(role)).not.toContain(REPORT_REVIEW_PATH);
    }
  });
});

describe('the route guard (the Shell allows a path only when it is one of the user\'s nav paths)', () => {
  const allowed = (role: Role, c: ServerUserCapabilities, path: string) => getNavPaths(role, c).includes(navPathFor(path));

  it('/status-report: POC yes, non-POC no, with the legacy connection off', () => {
    for (const role of ROLES) {
      expect(allowed(role, caps({ pocProjectIds: [1], statusAppConfigured: false }), '/status-report')).toBe(true);
      expect(allowed(role, caps({ pocProjectIds: [], statusAppConfigured: true }), '/status-report')).toBe(false);
    }
  });

  it('/report-review (P5): allowed exactly when the server says statusReviewVisible, with the legacy connection on or off', () => {
    for (const { role, visible } of REVIEWERS) {
      for (const configured of [true, false]) {
        expect(allowed(role, caps({ statusReviewVisible: visible, statusAppConfigured: configured }), '/report-review')).toBe(visible);
      }
    }
    expect(allowed('employee', caps({ statusAppConfigured: true }), '/report-review')).toBe(false);   // no answer = no route
  });

  it('a blocked /report-review falls back to the user\'s own landing page', () => {
    expect(resolveAllowedRoute('employee', caps({ statusReviewVisible: false }), '/report-review')).not.toBe('/report-review');
    expect(resolveAllowedRoute('employee', caps({ statusReviewVisible: true }), '/report-review')).toBe('/report-review');
  });

  it('a report page and the new-report page are allowed exactly when the Status Report item is', () => {
    for (const path of ['/status-report/12', '/status-report/new']) {
      expect(navPathFor(path)).toBe('/status-report');
      expect(allowed('employee', caps({ pocProjectIds: [1] }), path)).toBe(true);
      expect(allowed('employee', caps({ pocProjectIds: [] }), path)).toBe(false);
    }
    expect(navPathFor('/status-report/abc')).toBe('/status-report/abc');   // anything else is not a registered detail route
    expect(detailCrumbFor('/status-report/new')).toBe('New daily report');
  });

  it('a blocked route falls back to the user\'s own landing page (resolveAllowedRoute)', () => {
    expect(resolveAllowedRoute('employee', caps({ pocProjectIds: [] }), '/status-report')).not.toBe('/status-report');
    expect(resolveAllowedRoute('employee', caps({ pocProjectIds: [2] }), '/status-report')).toBe('/status-report');
  });

  it('the breadcrumb label comes from the item', () => {
    const c = caps({ statusAppConfigured: true, pocProjectIds: [1], statusReviewVisible: true });
    expect(getNavItem('pm', '/status-report', c)?.item.label).toBe('Status Report');
    expect(getNavItem('pm', '/report-review', c)?.item.label).toBe('Report Review');
    expect(getNavItem('employee', '/report-review', caps({ statusAppConfigured: true }))).toBeUndefined();
  });
});

describe('Project Workspace: its own item, its own rule (unchanged)', () => {
  const allowed = (role: Role, c: ServerUserCapabilities, path: string) => getNavPaths(role, c).includes(navPathFor(path));
  const items = (role: Role, c: ServerUserCapabilities) => (section(role, c)?.items ?? []) as NavItem[];

  it('has the checkpoint\'s label, path and key, distinct from the two Status items', () => {
    const item = items('employee', caps({ statusAppConfigured: true }))[0];
    expect([item.label, item.path, item.key]).toEqual(['Project Workspace', '/project-workspace', 'project-workspace']);
    expect(new Set([PROJECT_WORKSPACE_PATH, STATUS_REPORT_PATH, REPORT_REVIEW_PATH]).size).toBe(3);
    const all = getNavSections('superadmin', caps({ statusAppConfigured: true, pocProjectIds: [1] }))
      .flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])));
    expect(new Set(all.map(i => i.key)).size).toBe(all.length);
  });

  it('the route guard lets in only Employee and Super Admin, and only when connected', () => {
    const on = caps({ statusAppConfigured: true });
    expect(allowed('employee', on, '/project-workspace')).toBe(true);
    expect(allowed('superadmin', on, '/project-workspace')).toBe(true);
    expect(allowed('pm', on, '/project-workspace')).toBe(false);
    expect(allowed('admin', on, '/project-workspace')).toBe(false);
    expect(allowed('employee', caps({ statusAppConfigured: false }), '/project-workspace')).toBe(false);
  });
});

describe('SYNC-705: "Status Report Approvals" in the Team Lead section', () => {
  const leadItems = (role: Role, c: ServerUserCapabilities) =>
    (getNavSections(role, c).find(s => s.section === 'Team Lead')?.items ?? []).map(e => (e as NavItem).path);

  it.each(['employee', 'admin', 'superadmin'] as Role[])('%s: appears only for a user who leads at least one project', (role) => {
    expect(leadItems(role, caps({ leadsProjectIds: [91], leadsProjectNames: ['Alpha'] }))).toContain(STATUS_REPORT_APPROVALS_PATH);
    expect(leadItems(role, caps())).not.toContain(STATUS_REPORT_APPROVALS_PATH);
  });

  it('is a Team Lead path, distinct from the EOD Approvals and from Report Review', () => {
    expect(STATUS_REPORT_APPROVALS_PATH).toBe('/team/status-report-approvals');
    expect(STATUS_REPORT_APPROVALS_PATH).not.toBe('/team/approvals');
    expect(STATUS_REPORT_APPROVALS_PATH).not.toBe(REPORT_REVIEW_PATH);
  });

  it('a Team Lead who manages no project does not also get "Report Review" (one place for the same reports)', () => {
    const c = caps({ leadsProjectIds: [91], leadsProjectNames: ['Alpha'], statusReviewVisible: true });
    expect(labels('employee', c)).not.toContain('Report Review');
  });

  it.each(['pm', 'admin', 'superadmin'] as Role[])('%s keeps "Report Review" when the server says they review', (role) => {
    expect(labels(role, caps({ leadsProjectIds: [91], leadsProjectNames: ['Alpha'], managesProjectIds: [91], statusReviewVisible: true }))).toContain('Report Review');
  });

  it('the route is allowed exactly when the person leads a project', () => {
    expect(getNavPaths('employee', caps({ leadsProjectIds: [91], leadsProjectNames: ['Alpha'] }))).toContain(STATUS_REPORT_APPROVALS_PATH);
    expect(getNavPaths('employee', caps())).not.toContain(STATUS_REPORT_APPROVALS_PATH);
  });
});
