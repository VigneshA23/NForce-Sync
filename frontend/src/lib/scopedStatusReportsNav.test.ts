import { describe, expect, it } from 'vitest';
import { PM_STATUS_REPORTS_PATH, TEAM_STATUS_REPORTS_PATH, getNavPaths, getNavSections, isNavGroup, navPathFor } from './nav';
import type { NavItem } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

const base: ServerUserCapabilities = {
  leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [],
  hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
};
const leads: ServerUserCapabilities = { ...base, leadsProjectIds: [1], leadsProjectNames: ['Alpha'] };
const manages: ServerUserCapabilities = { ...base, managesProjectIds: [2], managesProjectNames: ['Beta'] };

const entries = (role: Role, caps: ServerUserCapabilities) =>
  getNavSections(role, caps).flatMap(s => s.items.flatMap(e => (isNavGroup(e) ? e.children : [e])) as NavItem[]);
const sectionOf = (role: Role, caps: ServerUserCapabilities, path: string) =>
  getNavSections(role, caps).find(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === path))?.section;

describe('Team Lead "Status Reports" (SYNC-753)', () => {
  it('has the agreed path and sits in the Team Lead section', () => {
    expect(TEAM_STATUS_REPORTS_PATH).toBe('/team/status-reports');
    expect(sectionOf('employee', leads, TEAM_STATUS_REPORTS_PATH)).toBe('Team Lead');
  });

  it.each<Role>(['employee', 'pm', 'admin', 'superadmin'])('%s sees it only when they lead a project', (role) => {
    expect(entries(role, leads).filter(i => i.path === TEAM_STATUS_REPORTS_PATH)).toHaveLength(1);
    expect(entries(role, base).filter(i => i.path === TEAM_STATUS_REPORTS_PATH)).toHaveLength(0);
    expect(getNavPaths(role, leads)).toContain(TEAM_STATUS_REPORTS_PATH);
    expect(getNavPaths(role, base)).not.toContain(TEAM_STATUS_REPORTS_PATH);
  });
});

describe('PM "Status Reports" (SYNC-725)', () => {
  it('has the agreed path and sits in the Project Manager section', () => {
    expect(PM_STATUS_REPORTS_PATH).toBe('/projects/status-reports');
    expect(sectionOf('pm', manages, PM_STATUS_REPORTS_PATH)).toBe('Projects');
  });

  it.each<Role>(['employee', 'pm', 'admin', 'superadmin'])('%s sees it only when they manage a project', (role) => {
    expect(entries(role, manages).filter(i => i.path === PM_STATUS_REPORTS_PATH)).toHaveLength(1);
    expect(entries(role, base).filter(i => i.path === PM_STATUS_REPORTS_PATH)).toHaveLength(0);
    expect(getNavPaths(role, manages)).toContain(PM_STATUS_REPORTS_PATH);
    expect(getNavPaths(role, base)).not.toContain(PM_STATUS_REPORTS_PATH);
  });

  it('a PM who also leads a project gets both pages, under different paths', () => {
    const both = { ...leads, managesProjectIds: [2], managesProjectNames: ['Beta'] };
    expect(getNavPaths('pm', both)).toEqual(expect.arrayContaining([PM_STATUS_REPORTS_PATH, TEAM_STATUS_REPORTS_PATH]));
  });

  it('its key is its own (other PM and Lead items already share keys such as "reports", which this does not touch)', () => {
    const both = { ...leads, managesProjectIds: [2], managesProjectNames: ['Beta'] };
    const keys = entries('pm', both).map(i => i.key);
    expect(keys.filter(k => k === 'pm-status-reports')).toHaveLength(1);
    expect(keys.filter(k => k === 'lead-status-reports')).toHaveLength(1);
  });
});

describe('Team Lead opens a report from their Status Reports list (SYNC-885)', () => {
  const leadOnly = leads;
  it('the read-only view is allowed exactly when the list is, even without Report Review', () => {
    expect(getNavPaths('employee', leadOnly)).not.toContain('/report-review');
    expect(getNavPaths('employee', leadOnly)).toContain(TEAM_STATUS_REPORTS_PATH);
    expect(navPathFor('/team/status-reports/42')).toBe(TEAM_STATUS_REPORTS_PATH);
    expect(getNavPaths('employee', leadOnly)).toContain(navPathFor('/team/status-reports/42'));
  });
  it('is not allowed for someone who leads nothing', () => {
    expect(getNavPaths('employee', base)).not.toContain(navPathFor('/team/status-reports/42'));
  });
  it('the Review target (Status Report Approvals) is allowed for a lead-only Team Lead', () => {
    expect(getNavPaths('employee', leadOnly)).toContain('/team/status-report-approvals');
  });
});
