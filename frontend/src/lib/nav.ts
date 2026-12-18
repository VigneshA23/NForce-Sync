import {
  LayoutDashboard, ClipboardList, BarChart3, Activity,
  ClipboardCheck, AlertOctagon, Inbox,
  FolderKanban, Users,
  Lock, Settings, Bot, ScrollText, Building2, UserCheck, CalendarOff, FileText, FileSearch,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import type { Role } from './types';
import type { ServerUserCapabilities } from '../api/auth';

/**
 * A searchable sub-heading within a nav item's page — a status filter, a section of a
 * long-scrolling dashboard, etc. Deliberately nested under NavItem rather than tracked in a
 * parallel list, so Global Search (and anything else that walks NAV) picks these up for free
 * and can never drift out of sync with what a role can actually reach.
 *
 * Exactly one of `query`/`anchor` should be set: `query` deep-links a page that already reads
 * the param on mount (e.g. EodHistory's `?status=`), `anchor` scrolls to a DOM id on a page
 * that renders every section at once (e.g. the Dashboard's "Month Overview" heading).
 */
export interface NavSubItem {
  key: string;
  label: string;
  query?: Record<string, string>;
  anchor?: string;
}

export interface NavItem {
  key: string;
  label: string;
  path: string;
  icon: LucideIcon;
  badge?: number;
  phase?: 2 | 3 | 4;
  subItems?: NavSubItem[];
}

/**
 * An expandable navigation group — e.g. Super Admin's "Project Manager Views" / "Team Lead
 * Views" (Reportee Views enhancement). Renders as a collapsible parent with a down-arrow
 * indicator; it is not itself a routable page (no `path`), only its `children` are.
 */
export interface NavGroup {
  key: string;
  label: string;
  icon: LucideIcon;
  children: NavItem[];
}

export type NavEntry = NavItem | NavGroup;

export function isNavGroup(entry: NavEntry): entry is NavGroup {
  return 'children' in entry;
}

/** Builds the URL a NavSubItem's search result should navigate to. */
export function navSubItemPath(item: NavItem, sub: NavSubItem): string {
  if (sub.query) return `${item.path}?${new URLSearchParams(sub.query).toString()}`;
  if (sub.anchor) return `${item.path}#${sub.anchor}`;
  return item.path;
}

export interface NavSection {
  section: string;
  items: NavEntry[];
}

export type RoleNav = NavSection[];

/** The Project Manager's "Status Report POC" page (Story 1) — the parent of every project's /projects/:id/settings. */
export const STATUS_REPORT_POC_PATH = '/projects/status-report-poc';

/** Admin / Super Admin: the read-only list of projects with no usable Status Report POC. */
export const ADMIN_POC_COVERAGE_PATH = '/admin/status-report-poc';

/** Admin / Super Admin: excuse a missed Status Report day (with a reason) and take the excuse back. */
export const ADMIN_EXCUSES_PATH = '/admin/status-report-excuses';

/** Admin / Super Admin: every submitted Status Report across all projects (Daily and Weekly tabs, filters, PDF / Excel downloads). */
export const ADMIN_STATUS_REPORTS_PATH = '/admin/status-reports';

/** Team Lead (leads at least one project): the Daily status reports of the projects they lead, with the missing-reports tab. */
export const TEAM_STATUS_REPORTS_PATH = '/team/status-reports';

/** Project Manager (manages at least one project): every submitted Daily status report of the projects they manage. */
export const PM_STATUS_REPORTS_PATH = '/projects/status-reports';

/** The assigned POC (pocProjectIds not empty): every Daily report they filed, with filters, View and Edit and resubmit. */
export const POC_STATUS_HISTORY_PATH = '/status-report/history';

/** Admin / Super Admin: the read-only audit trail of every status-report action (separate from the general Audit Log). */
export const ADMIN_STATUS_AUDIT_PATH = '/admin/status-report-audit';
/**
 * The "Project Status" section, gated here (what the menu shows) and on the server (the server's 403 is the authority):
 *  - "Status Report" (filing, NATIVE page): shown whenever `pocProjectIds` is not empty (a filing POC of any role, Super Admin
 *    included), independent of statusAppConfigured, enforcement, STATUS_APP_URL and the old per-role rule (`statusReportMenuVisible`
 *    is no longer read here). Distinct from the Story 1 "Status Report POC" item.
 *  - "Report Review" (NATIVE page): shown when the server says `statusReviewVisible`: an Admin / Super Admin, a PM with a project, or a Team Lead
 *    (who only reads). Independent of statusAppConfigured and of the old per-role flag. The server stays the authority (a 403 shows not-authorized).
 *  - "Project Workspace": the checkpoint's per-role rule (commit 75521a8), unchanged and independent of the Status Report POC flag:
 *    Employee and Super Admin. Admin and Project Manager do not have it.
 * Only Project Workspace (still the legacy app in a frame) needs the connection (`statusAppConfigured`).
 * The whole section is hidden whenever it would be empty.
 */
export const STATUS_REPORT_PATH = '/status-report';
export const REPORT_REVIEW_PATH = '/report-review';
/** The Team Lead's own page for daily status reports (Team Lead section; only for a user who leads at least one project). */
export const STATUS_REPORT_APPROVALS_PATH = '/team/status-report-approvals';
export const PROJECT_WORKSPACE_PATH = '/project-workspace';
export const PROJECT_STATUS_SECTION = 'Project Status';
const STATUS_REPORT_ITEM: NavItem = { key: 'status-report', label: 'Status Report', path: STATUS_REPORT_PATH, icon: ClipboardList };
const POC_HISTORY_ITEM: NavItem = { key: 'status-history', label: 'Daily Project Status History', path: POC_STATUS_HISTORY_PATH, icon: FileText };
const REPLACED_LEAD_STATUS_REPORTS_ITEM: NavItem = { key: 'lead-status-reports', label: 'Status Reports', path: TEAM_STATUS_REPORTS_PATH, icon: FileText };
const REPORT_REVIEW_ITEM: NavItem = { key: 'report-review', label: 'Report Review', path: REPORT_REVIEW_PATH, icon: ClipboardCheck };

/** The Project Status section for this user, or null when it has nothing to show (not connected, or no item applies). */
export function projectStatusSection(role: Role, capabilities: ServerUserCapabilities): NavSection | null {
  const items: NavItem[] = [];
  // The native Status Report: a pure POC rule (the server's pocProjectIds), independent of the connection to the legacy app,
  // of enforcement, of STATUS_APP_URL and of the role. The server stays the authority on every call the page makes.
  // SYNC-922: a POC of an On Hold, Inactive or Completed project keeps the page (view-only): pocViewProjectIds lists every project they keep.
  if (((capabilities.pocViewProjectIds ?? capabilities.pocProjectIds)?.length ?? 0) > 0) items.push(STATUS_REPORT_ITEM);
  // The native Report Review: the server's own answer (statusReviewVisible), computed with the review queue's scope; not the role alone.
  // A Team Lead who manages no project and is not an Admin / Super Admin has their own page (Team Lead > Status Report Approvals),
  // so the same reports are not offered twice. A PM, an Admin or a Super Admin keeps this one.
  const hasOwnApprovalsPage = capabilities.leadsProjectIds.length > 0 && capabilities.managesProjectIds.length === 0 && role !== 'admin' && role !== 'superadmin';
  if (capabilities.statusReviewVisible && !hasOwnApprovalsPage) items.push(REPORT_REVIEW_ITEM);
  // SYNC-773: a report was routed to this person as the approver but they lead no project any more (a replaced Team Lead), so the Team Lead
  // section that normally holds "Status Reports" is not built for them: offer that list here, or they could not see the reports they own.
  if (capabilities.statusApprovalsPending && capabilities.leadsProjectIds.length === 0 && capabilities.managesProjectIds.length === 0
    && role !== 'admin' && role !== 'superadmin') items.push(REPLACED_LEAD_STATUS_REPORTS_ITEM);
  // "Project Workspace" is no longer offered in the menu (removed on request); its route and page still exist.
  return items.length > 0 ? { section: PROJECT_STATUS_SECTION, items } : null;
}

export const ROLE_COLORS: Record<Role, string> = {
  employee:   '#4C8DD6',
  pm:         '#E0A93B',
  admin:      '#6366F1',
  superadmin: '#A78BFA',
};

export const ROLE_LABELS: Record<Role, string> = {
  employee:   'Employee',
  pm:         'Project Manager',
  admin:      'Admin',
  superadmin: 'Super Admin',
};

export const ALL_ROLES: Role[] = [
  'employee', 'pm', 'admin', 'superadmin',
];

export const NAV: Record<Role, RoleNav> = {
  employee: [
    {
      // Employee has only this one section now (Account was removed once Notifications/Profile
      // dropped off the sidebar), so a "Work" heading no longer distinguishes anything — see
      // Shell.tsx's SidebarContent, which skips rendering an empty section label.
      section: '',
      items: [
        {
          key: 'emp-dash', label: 'My Dashboard', path: '/dashboard', icon: LayoutDashboard,
          subItems: [
            { key: 'month-overview',    label: 'Month Overview',    anchor: 'month-overview' },
            { key: 'assigned-projects', label: 'Assigned Projects', anchor: 'assigned-projects' },
            { key: 'holiday-calendar',  label: 'Holiday Calendar',  anchor: 'holiday-calendar' },
            { key: 'dashboard-blockers', label: 'My Blockers',      anchor: 'dashboard-blockers' },
            { key: 'recent-entries',    label: 'Recent Entries',    anchor: 'recent-entries' },
            { key: 'monthly-activity',  label: 'Monthly Activity',  anchor: 'monthly-activity' },
          ],
        },
        { key: 'my-projects', label: 'My Projects',     path: '/my-projects', icon: FolderKanban },
        { key: 'my-blockers', label: 'My Blockers',     path: '/blockers',    icon: AlertOctagon },
        { key: 'eod-inbox',   label: 'EOD Inbox',       path: '/employee/eod-inbox', icon: Inbox },
        { key: 'eod-submit',  label: 'Submit EOD',      path: '/eod/submit',  icon: ClipboardList },
        {
          key: 'eod-history', label: 'My EOD History', path: '/eod/history', icon: BarChart3,
          // Query values match EodHistory.tsx's STATUS_FILTERS exactly — that page already reads
          // ?status= on mount, so these are plain links, not new page behavior.
          subItems: [
            { key: 'eod-submitted', label: 'Submitted', query: { status: 'SUBMITTED' } },
            { key: 'eod-approved',  label: 'Approved',  query: { status: 'APPROVED' } },
            { key: 'eod-rejected',  label: 'Rejected',  query: { status: 'REJECTED' } },
            { key: 'eod-draft',     label: 'Draft',     query: { status: 'DRAFT' } },
            { key: 'eod-missing',   label: 'Missing',   query: { status: 'MISSED' } },
          ],
        },
        {
          key: 'my-util', label: 'My Utilization', path: '/utilization', icon: Activity,
          subItems: [
            { key: 'util-weekly-trend',    label: 'Weekly Trend',    anchor: 'weekly-trend' },
            { key: 'util-period-summary',  label: 'Period Summary',  anchor: 'period-summary' },
            { key: 'util-hours-breakdown', label: 'Hours Breakdown', anchor: 'hours-breakdown' },
            { key: 'util-daily-history',   label: 'Daily History',   anchor: 'daily-history' },
          ],
        },
      ],
    },
  ],

  pm: [
    {
      section: 'Projects',
      items: [
        { key: 'pm-dash',        label: 'Project Dashboard',    path: '/projects/dashboard',    icon: LayoutDashboard },
        // Story 1: the PM's own projects with their Status Report POC. NOT the Story 4 "Status Report" item (that one is for POCs,
        // under Project Status, and is not built here). PM role only: getNavSections strips it from the PM nav appended to other roles.
        { key: 'pm-poc',         label: 'Status Report POC',    path: STATUS_REPORT_POC_PATH,   icon: UserCheck },
        { key: 'pm-util',       label: 'Projects Utilization', path: '/projects/utilization',  icon: Activity },
        { key: 'blockers',       label: 'Blockers',             path: '/projects/blockers',      icon: AlertOctagon },
        { key: 'eod-inbox',      label: 'EOD Inbox',            path: '/projects/eod-inbox',     icon: Inbox },
        { key: 'approvals',      label: 'Escalated Approvals',  path: '/projects/approvals',     icon: ClipboardCheck },
        { key: 'reports',        label: 'Reports',              path: '/projects/reports',       icon: BarChart3 },
        // SYNC-725: only for someone who manages at least one project (getNavSections strips it from a PM with none).
        { key: 'pm-status-reports', label: 'Status Reports',    path: PM_STATUS_REPORTS_PATH,   icon: FileText },
      ],
    },
  ],

  // Admin owns user administration — split off from Super Admin (see the Reportee Views
  // block below for Super Admin's system-wide operational visibility). Organization Masters is
  // additionally shared with Admin (Department/Designation/Location/Project Type are attributes
  // on a user record, so Admin manages them as part of user administration too — see
  // OrgController, now hasAnyRole('SUPERADMIN','ADMIN') on writes). Business Rules is likewise
  // shared with Admin (BusinessRuleController, now hasAnyRole('SUPERADMIN','ADMIN')) — same page,
  // same API, same data as Super Admin's. Admin does not get AI & Automation (still Super Admin-
  // only system config), and does not get Reportee Views (operational oversight, not
  // user-administration).
  admin: [
    {
      section: 'Administration',
      items: [
        { key: 'admin-dash',     label: 'Admin Dashboard',      path: '/admin/dashboard',    icon: LayoutDashboard },
        { key: 'user-mgmt',      label: 'User Management',      path: '/admin/users',        icon: Users },
        { key: 'admin-projects', label: 'Projects & Allocation', path: '/admin/projects',   icon: FolderKanban },
        { key: 'org-masters',    label: 'Organization Masters', path: '/admin/org-masters',  icon: Building2 },
        { key: 'business-rules', label: 'Business Rules',       path: '/admin/rules',        icon: Settings },
        { key: 'role-mgmt',      label: 'Roles & Access',       path: '/admin/roles',        icon: Lock },
        { key: 'audit',          label: 'Audit Log',            path: '/admin/audit',        icon: ScrollText },
        // Read-only: projects with no usable Status Report POC (Admin and Super Admin; the server enforces the same).
        { key: 'poc-coverage',   label: 'Status Report POC',    path: ADMIN_POC_COVERAGE_PATH, icon: UserCheck },
        { key: 'sr-admin',       label: 'Status Reports',       path: ADMIN_STATUS_REPORTS_PATH, icon: FileText },
        { key: 'sr-excuses',     label: 'Report Excuses',       path: ADMIN_EXCUSES_PATH,      icon: CalendarOff },
        { key: 'sr-audit',       label: 'Status Report Audit',  path: ADMIN_STATUS_AUDIT_PATH, icon: FileSearch },
      ],
    },
  ],

  superadmin: [
    {
      // Super Admin's primary landing surface — organization-wide executive oversight
      // (workforce/projects/EOD/utilization/allocation), distinct from Admin's user-
      // administration-focused Admin Dashboard.
      section: 'Executive / Organization',
      items: [
        { key: 'exec-dash', label: 'Executive Dashboard', path: '/admin/executive-dashboard', icon: LayoutDashboard },
      ],
    },
    {
      // User administration (Admin Dashboard, User Management, Roles & Access, Audit Log) has
      // moved to the Admin role. Super Admin keeps system/business-level configuration.
      section: 'Administration',
      items: [
        { key: 'org-masters',    label: 'Organization Masters', path: '/admin/org-masters',  icon: Building2 },
        { key: 'business-rules', label: 'Business Rules',       path: '/admin/rules',        icon: Settings },
        { key: 'ai-settings',    label: 'AI & Automation',  path: '/admin/ai',           icon: Bot },
        { key: 'poc-coverage',   label: 'Status Report POC', path: ADMIN_POC_COVERAGE_PATH, icon: UserCheck },
        { key: 'sr-admin',       label: 'Status Reports',    path: ADMIN_STATUS_REPORTS_PATH, icon: FileText },
        { key: 'sr-excuses',     label: 'Report Excuses',    path: ADMIN_EXCUSES_PATH,      icon: CalendarOff },
        { key: 'sr-audit',       label: 'Status Report Audit', path: ADMIN_STATUS_AUDIT_PATH, icon: FileSearch },
      ],
    },
    {
      // Read-only, system-wide visibility into the operational views Project Managers use day to
      // day — reuses their exact page components/business logic (already resolves a SUPERADMIN
      // caller to system-wide data server-side; see ProjectDashboardService/AllocationService's
      // SUPERADMIN branches), at dedicated /admin/reportee/* routes rather than the PM's own
      // paths, so each has its own URL for direct-link/refresh/active-highlighting purposes.
      // Does not change PM workflow ownership: write actions remain scoped to their existing
      // owners. Blockers/Approvals/Reports are deliberately excluded (out of scope for this
      // visibility-only enhancement — see the Super Admin Reportee Views spec). Team Lead Views
      // was removed from here — Super Admin no longer has a Reportee Views entry point into
      // Team Lead's operational pages; Team Lead's own navigation/permissions are unaffected.
      section: 'Reportee Views',
      items: [
        // Shown directly (no "Project Manager Views" expand/collapse group) so they are always
        // visible. Projects and Resource Allocation share one page (ProjectsAllocation, which has
        // its own internal Projects/Allocation tabs), matching PM's single nav item.
        { key: 'ro-pm-projects', label: 'Projects & Allocation', path: '/admin/reportee/pm/projects',    icon: FolderKanban },
        { key: 'ro-pm-eod',      label: 'EOD Reports',          path: '/admin/reportee/pm/eod',         icon: ClipboardList },
        { key: 'ro-pm-util',     label: 'Project Utilization',  path: '/admin/reportee/pm/utilization', icon: Activity },
        { key: 'ro-unallocated', label: 'Unallocated Resources', path: '/admin/unallocated-resources', icon: Users },
      ],
    },
  ],
};

const MY_REPORTS_SECTIONS: RoleNav = [
  {
    section: 'My Reporting Team',
    items: [
      { key: 'rm-overview',    label: 'Team Overview',         path: '/my-reports/overview',    icon: LayoutDashboard },
      { key: 'rm-eod-status',  label: 'Team EOD Status',       path: '/my-reports/eod-status',  icon: ClipboardList },
      { key: 'rm-utilization', label: 'Team Utilization',      path: '/my-reports/utilization', icon: Activity },
      { key: 'rm-reports',     label: 'Reports',               path: '/my-reports/reports',     icon: BarChart3 },
      { key: 'rm-approvals',   label: 'Pending Approvals',     path: '/my-reports/approvals',   icon: ClipboardCheck },
      // A lead's own blockers on projects he leads are handled by his reporting manager here; they are
      // excluded from Team Blockers. Shown to everyone with direct reports, leads included.
      { key: 'rm-blockers',    label: 'Blockers',              path: '/my-reports/blockers',    icon: AlertOctagon },
      // Clarification threads on entries whose frozen manager is this user — its OWN list, separate from the
      // lead's Team Inbox (which holds only threads on projects he leads). Shown to everyone with direct
      // reports, leads included: the two sets are disjoint, so nothing appears twice. Its path is also what
      // the clarification notification link for a reporting manager needs (the route guard compares
      // against nav paths).
      { key: 'rm-eod-inbox',   label: 'EOD Inbox',             path: '/my-reports/eod-inbox',   icon: Inbox },
    ],
  },
];

// Employee pages shown under "My Work" for any user who leads at least one project.
// The EOD Inbox key is intentionally `emp-eod-inbox` (not `eod-inbox`) so the team inbox
// badge logic doesn't bleed onto this entry.
const MY_WORK_SECTIONS: RoleNav = [
  {
    section: 'My Work',
    items: [
      {
        key: 'emp-dash', label: 'My Dashboard', path: '/dashboard', icon: LayoutDashboard,
        subItems: [
          { key: 'month-overview',    label: 'Month Overview',    anchor: 'month-overview' },
          { key: 'assigned-projects', label: 'Assigned Projects', anchor: 'assigned-projects' },
          { key: 'holiday-calendar',  label: 'Holiday Calendar',  anchor: 'holiday-calendar' },
          { key: 'dashboard-blockers', label: 'My Blockers',      anchor: 'dashboard-blockers' },
          { key: 'recent-entries',    label: 'Recent Entries',    anchor: 'recent-entries' },
          { key: 'monthly-activity',  label: 'Monthly Activity',  anchor: 'monthly-activity' },
        ],
      },
      { key: 'my-projects',   label: 'My Projects',     path: '/my-projects',        icon: FolderKanban },
      { key: 'my-blockers',   label: 'My Blockers',     path: '/blockers',           icon: AlertOctagon },
      { key: 'emp-eod-inbox', label: 'EOD Inbox',       path: '/employee/eod-inbox', icon: Inbox },
      { key: 'eod-submit',    label: 'Submit EOD',      path: '/eod/submit',         icon: ClipboardList },
      {
        key: 'eod-history', label: 'My EOD History', path: '/eod/history', icon: BarChart3,
        subItems: [
          { key: 'eod-submitted', label: 'Submitted', query: { status: 'SUBMITTED' } },
          { key: 'eod-approved',  label: 'Approved',  query: { status: 'APPROVED' } },
          { key: 'eod-rejected',  label: 'Rejected',  query: { status: 'REJECTED' } },
          { key: 'eod-draft',     label: 'Draft',     query: { status: 'DRAFT' } },
          { key: 'eod-missing',   label: 'Missing',   query: { status: 'MISSED' } },
        ],
      },
      {
        key: 'my-util', label: 'My Utilization', path: '/utilization', icon: Activity,
        subItems: [
          { key: 'util-weekly-trend',    label: 'Weekly Trend',    anchor: 'weekly-trend' },
          { key: 'util-period-summary',  label: 'Period Summary',  anchor: 'period-summary' },
          { key: 'util-hours-breakdown', label: 'Hours Breakdown', anchor: 'hours-breakdown' },
          { key: 'util-daily-history',   label: 'Daily History',   anchor: 'daily-history' },
        ],
      },
    ],
  },
];

// Lead pages shown under "Team Lead" for any user who leads at least one project.
// Labels differ from NAV.lead where names would clash with the "My Work" set:
//   "My Projects" → "Projects I Lead", "Blockers" → "Team Blockers", "EOD Inbox" → "Team Inbox".
// Submit EOD is omitted — it already appears in MY_WORK_SECTIONS above.
const LEAD_COMBINED_SECTIONS: RoleNav = [
  {
    section: 'Team Lead',
    items: [
      { key: 'lead-dash',     label: 'Team Dashboard',   path: '/team/dashboard',   icon: LayoutDashboard },
      { key: 'lead-projects', label: 'Projects I Lead',  path: '/team/projects',    icon: FolderKanban },
      { key: 'approvals',     label: 'Approvals',        path: '/team/approvals',   icon: ClipboardCheck },
      { key: 'sr-approvals',  label: 'Status Report Approvals', path: STATUS_REPORT_APPROVALS_PATH, icon: ClipboardCheck },
      { key: 'team-util',     label: 'Team Utilization', path: '/team/utilization', icon: Activity },
      { key: 'blockers',      label: 'Team Blockers',    path: '/team/blockers',    icon: AlertOctagon },
      { key: 'eod-inbox',     label: 'Team Inbox',       path: '/team/eod-inbox',   icon: Inbox },
      { key: 'reports',       label: 'Reports',          path: '/team/reports',     icon: BarChart3 },
      // Only built from LEAD_COMBINED_SECTIONS, i.e. for someone who leads at least one project.
      { key: 'lead-status-reports', label: 'Status Reports', path: TEAM_STATUS_REPORTS_PATH, icon: FileText },
    ],
  },
];

// The employee-side EOD items for anyone who submits EODs but is not the EMPLOYEE role and has no
// "My Work" section: Submit EOD, My EOD History, plus My Blockers and EOD Inbox — where their reviewer's
// replies and clarification requests arrive. Gated on submitsEod (has a reporting manager), not on role.
// Employee and employee-with-lead already get these via NAV.employee / MY_WORK_SECTIONS.
const MY_EOD_SECTIONS: RoleNav = [
  {
    section: 'My EOD',
    items: [
      { key: 'eod-submit',  label: 'Submit EOD',      path: '/eod/submit',  icon: ClipboardList },
      // Same keys and paths as the employee nav, so the same badge lookups (by path) apply.
      { key: 'my-blockers',   label: 'My Blockers',   path: '/blockers',           icon: AlertOctagon },
      { key: 'emp-eod-inbox', label: 'EOD Inbox',     path: '/employee/eod-inbox', icon: Inbox },
      {
        key: 'eod-history', label: 'My EOD History', path: '/eod/history', icon: BarChart3,
        subItems: [
          { key: 'eod-submitted', label: 'Submitted', query: { status: 'SUBMITTED' } },
          { key: 'eod-approved',  label: 'Approved',  query: { status: 'APPROVED' } },
          { key: 'eod-rejected',  label: 'Rejected',  query: { status: 'REJECTED' } },
          { key: 'eod-draft',     label: 'Draft',     query: { status: 'DRAFT' } },
        ],
      },
    ],
  },
];

function sectionPaths(sections: RoleNav): string[] {
  return sections.flatMap(s => s.items.flatMap(entry =>
    isNavGroup(entry) ? entry.children.map(c => c.path) : [entry.path]));
}

/**
 * Builds the full nav section list for a user, combining their role-based sections with any
 * capability-based sections they qualify for.
 *
 * Phase 7b rule: any user with leadsProjectIds > 0 sees BOTH sets in one sidebar —
 * "My Work" (employee pages) and "Team Lead" (lead pages, relabeled). For the `lead` role,
 * MY_WORK_SECTIONS + LEAD_COMBINED_SECTIONS replaces NAV.lead entirely. For other roles,
 * the two sections are appended after the role's own base.
 *
 * - `pm` sections appear when capabilities.managesProjectIds.length > 0 (any role)
 * - `my-reports` section appears when capabilities.hasDirectReports (any role)
 */
export function getNavSections(role: Role, capabilities: ServerUserCapabilities): NavSection[] {
  const hasLeadCaps = capabilities.leadsProjectIds.length > 0;

  let sections: NavSection[];
  if (role === 'employee' && hasLeadCaps) {
    sections = [...MY_WORK_SECTIONS, ...LEAD_COMBINED_SECTIONS];
  } else {
    sections = [...NAV[role]];
    if (hasLeadCaps) {
      sections.push(...MY_WORK_SECTIONS, ...LEAD_COMBINED_SECTIONS);
    }
  }

  if (capabilities.managesProjectIds.length > 0) {
    // Non-PM roles that manage projects get the full PM nav appended.
    // PM role already has NAV.pm as its base — never push again to avoid duplication.
    if (role !== 'pm') {
      // ...except the Status Report POC item: the server allows that page to the PM ROLE only (an Admin, Super Admin or
      // Employee who merely holds pm_id on a project gets 403), so it must not be offered to them.
      sections.push(...NAV.pm.map(s => ({
        ...s,
        items: s.items.filter(e => !('path' in e) || (e as NavItem).path !== STATUS_REPORT_POC_PATH),
      })));
    }
  } else if (role === 'pm') {
    // PM role but manages no projects: strip the Approvals entry (it has nothing to show).
    // All other PM pages (Projects, Utilization, etc.) stay as they serve general oversight.
    sections = sections.map(s => ({
      ...s,
      items: s.items.filter(e => !('path' in e) || ((e as NavItem).path !== '/projects/approvals' && (e as NavItem).path !== PM_STATUS_REPORTS_PATH)),
    }));
  }

  // SYNC-773 (EOD): a Team Lead who was replaced and now leads nothing still owns the EOD entries routed to them, so the Team Lead section
  // (which only exists while leading a project) is not there to hold "Approvals": offer that one page, unless the role's own menu has it.
  if (capabilities.eodApprovalsHeld && !hasLeadCaps
    && !sections.some(s => s.items.some(e => !isNavGroup(e) && (e as NavItem).path === '/team/approvals'))) {
    sections.push({ section: 'Team Lead', items: [{ key: 'approvals', label: 'Approvals', path: '/team/approvals', icon: ClipboardCheck }] });
  }

  if (capabilities.hasDirectReports) {
    sections.push(...MY_REPORTS_SECTIONS);
  }

  // Non-employee roles that submit EODs get their own section so the form and history
  // are reachable without crowding the role's primary work sections.
  if (role !== 'employee' && capabilities.submitsEod) {
    const alreadyHasEodSubmit = sections.some(s =>
      s.items.some(e => !isNavGroup(e) && (e as NavItem).path === '/eod/submit'));
    if (!alreadyHasEodSubmit) {
      sections.push(...MY_EOD_SECTIONS);
    }
  }

  // Anyone on the Daily Log form (eodForm PLAIN_LOG) — an employee on the bench, or a PM/Admin with no active project —
  // files the Daily Log, not the project-grouped EOD,
  // so the item is named for what the page is. Done here, once, so the sidebar, the breadcrumb (getNavItem)
  // and Global Search all agree. Everyone on the project form keeps "Submit EOD".
  if (capabilities.eodForm === 'PLAIN_LOG') {
    sections = relabelEodSubmit(sections, DAILY_LOG_LABEL);
  }

  // "Daily Project Status History": only while the person is POC of at least one project (the server's pocProjectIds, never the role).
  // It goes right after "My EOD History" (My Work, or the employee's main group); a POC without one (a PM, an Admin) finds it in Project Status.
  const isPoc = ((capabilities.pocViewProjectIds ?? capabilities.pocProjectIds)?.length ?? 0) > 0;
  let historyPlaced = false;
  if (isPoc) {
    sections = sections.map(sec => {
      const i = sec.items.findIndex(e => !isNavGroup(e) && (e as NavItem).key === 'eod-history');
      if (i < 0 || historyPlaced) return sec;
      historyPlaced = true;
      return { ...sec, items: [...sec.items.slice(0, i + 1), POC_HISTORY_ITEM, ...sec.items.slice(i + 1)] };
    });
  }

  // Last, so it sits at the bottom of the menu. Only the server's flags decide it: nothing here is derived from the role alone.
  const projectStatus = projectStatusSection(role, capabilities);
  if (projectStatus) {
    sections = [...sections, isPoc && !historyPlaced ? { ...projectStatus, items: [...projectStatus.items, POC_HISTORY_ITEM] } : projectStatus];
  }

  return sections;
}

export const DAILY_LOG_LABEL = 'Daily Log';

/** A copy of `sections` with the /eod/submit item renamed; the route is unchanged, so links keep working. */
function relabelEodSubmit(sections: NavSection[], label: string): NavSection[] {
  const rename = (item: NavItem): NavItem => (item.path === '/eod/submit' ? { ...item, label } : item);
  return sections.map(s => ({
    ...s,
    items: s.items.map(e => (isNavGroup(e) ? { ...e, children: e.children.map(rename) } : rename(e))),
  }));
}

/**
 * Does this user have the employee-side EOD items — My Blockers and EOD Inbox — in his sidebar? The EMPLOYEE
 * role, anyone who leads a project (My Work), or anyone who submits EODs. One question, so an unread-count
 * fetch is never made for an item that is not shown, nor skipped for one that is.
 */
export function hasEmployeeEodItems(role: Role, capabilities: ServerUserCapabilities): boolean {
  return role === 'employee' || capabilities.leadsProjectIds.length > 0 || capabilities.submitsEod;
}

// Detail routes that have no sidebar entry of their own but belong to one that does. The guard,
// breadcrumb and sidebar highlight all compare against exact nav paths, so a detail URL is mapped
// back to its parent first: it is then allowed exactly when the parent is (same role/capability
// gating), and keeps the parent's sidebar item highlighted.
const NAV_DETAIL_ROUTES: { pattern: RegExp; parent: string; /** a third breadcrumb level: "Sync / <parent label> / <crumb>" */ crumb?: string }[] = [
  { pattern: /^\/my-reports\/eod-status\/\d+$/, parent: '/my-reports/eod-status' },
  // The employee API lives under /employee/blockers; a link written in that shape lands on My Blockers
  // and is allowed exactly when My Blockers is (see the redirect route in App.tsx).
  { pattern: /^\/employee\/blockers$/, parent: '/blockers' },
  // A Project Manager's project settings (Status Report POC). It hangs under the "Status Report POC" page, so it is allowed exactly
  // when that item is (the PM role only), the sidebar keeps that item highlighted, and the breadcrumb reads
  // "Sync / Status Report POC / Project settings". The dashboard's row link and filter button lead here too. The server's own
  // project-scoped check is the real authority.
  { pattern: /^\/projects\/\d+\/settings$/, parent: STATUS_REPORT_POC_PATH, crumb: 'Project settings' },
  // A report or a new report (placeholder until the editor exists): allowed exactly when the Status Report item is.
  { pattern: /^\/status-report\/\d+$/, parent: STATUS_REPORT_PATH, crumb: 'Report' },
  { pattern: /^\/status-report\/new$/, parent: STATUS_REPORT_PATH, crumb: 'New daily report' },
  // The weekly report: governed by the same "Status Report" item (allowed exactly when it is), so a weekly page is never reachable
  // by anyone who cannot see the Status Report item. The server's own project-scoped check stays the authority.
  { pattern: /^\/status-report\/weekly\/\d+$/, parent: STATUS_REPORT_PATH, crumb: 'Weekly report' },
  { pattern: /^\/status-report\/weekly\/new$/, parent: STATUS_REPORT_PATH, crumb: 'New weekly report' },
  // SYNC-885: the read-only view a Team Lead opens from their Status Reports list. It hangs under that item, so it is allowed exactly when the list is
  // (a Team Lead without Report Review used to be bounced to the Dashboard from /report-review). The server's own scope check stays the authority.
  { pattern: /^\/team\/status-reports\/\d+$/, parent: TEAM_STATUS_REPORTS_PATH, crumb: 'Report' },
];

/** The extra breadcrumb level for a registered detail route (e.g. "Project settings"), if it has one. */
export function detailCrumbFor(pathname: string): string | undefined {
  const path = withoutTrailingSlash(pathname);
  return NAV_DETAIL_ROUTES.find(r => r.pattern.test(path))?.crumb;
}

/**
 * SYNC-894: "/eod/history/" is the same page as "/eod/history" (the router matches both, and the host redirects a deep link to the slashed form).
 * A path that kept its slash was not in any role's allowed list, so the shell bounced it to the Dashboard.
 */
export function withoutTrailingSlash(pathname: string): string {
  return pathname.length > 1 ? pathname.replace(/\/+$/, '') || '/' : pathname;
}

/** The nav path a URL path is governed by — itself, unless it is a registered detail route. */
export function navPathFor(pathname: string): string {
  const path = withoutTrailingSlash(pathname);
  return NAV_DETAIL_ROUTES.find(r => r.pattern.test(path))?.parent ?? path;
}

/** Paths of the "Team Lead" section: shown to any employee who leads a project, so not in the static employee nav. */
export function getLeadNavPaths(): string[] {
  return sectionPaths(LEAD_COMBINED_SECTIONS);
}

export function getNavPaths(role: Role, capabilities?: ServerUserCapabilities): string[] {
  if (!capabilities) return sectionPaths(NAV[role]);
  return [...new Set(sectionPaths(getNavSections(role, capabilities)))];
}

export function getNavItem(role: Role, path: string, capabilities?: ServerUserCapabilities): { item: NavItem; section: NavSection } | undefined {
  const sections = capabilities ? getNavSections(role, capabilities) : NAV[role];
  for (const section of sections) {
    for (const entry of section.items) {
      if (isNavGroup(entry)) {
        const child = entry.children.find(c => c.path === path);
        if (child) return { item: child, section };
      } else if (entry.path === path) {
        return { item: entry, section };
      }
    }
  }
}
