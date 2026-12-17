import { getLeadNavPaths, getNavPaths } from "../nav";
import type { ServerUserCapabilities } from "../../api/auth";
import type { Role } from "../types";

/**
 * Resolves an assistant `pageId` (from `AssistantResponse.navigation.pageId`, already validated
 * server-side by `NavigationValidator` against `registry.yaml`) to an actual Sync route, for
 * *this* role. Nothing here trusts a route from the model or the backend directly — a `pageId`
 * is the only thing that ever crosses that boundary.
 *
 * `PAGE_TARGETS` mirrors `backend/src/main/resources/ai-knowledge/pages/registry.yaml` (kept in
 * sync by that file's own build-time parity test against `nav.ts`/`App.tsx`). Every lookup here
 * is still re-validated at runtime against `getNavPaths(role)` (or the shared-page allowlist) —
 * the live, current nav — so a route can never resolve to something this role can no longer
 * reach, even if this map briefly drifts from a nav.ts change before the next deploy.
 *
 * Sync's own nav `key`s are not safe to key this table by: the same registry pageId maps to a
 * *different* nav.ts key per role (e.g. "utilization" is `my-util` for Employee, `pm-util` for
 * PM), and a few keys collide across roles entirely (e.g. `eod-inbox`
 * means different pages per role). Routes, not keys, are the stable cross-role identifier here.
 */
const PAGE_TARGETS: Partial<Record<string, Partial<Record<Role, { route: string; label: string }>>>> = {
  dashboard: {
    employee: { route: "/dashboard", label: "My Dashboard" },
    pm: { route: "/projects/dashboard", label: "Project Dashboard" },
    admin: { route: "/admin/dashboard", label: "Admin Dashboard" },
    superadmin: { route: "/admin/executive-dashboard", label: "Executive Dashboard" },
  },
  "eod-submit": {
    employee: { route: "/eod/submit", label: "Submit EOD" },
  },
  "eod-history": {
    employee: { route: "/eod/history", label: "My EOD History" },
  },
  "eod-inbox": {
    employee: { route: "/employee/eod-inbox", label: "EOD Inbox" },
    pm: { route: "/projects/eod-inbox", label: "EOD Inbox" },
  },
  "team-eod-inbox": {
    employee: { route: "/team/eod-inbox", label: "Team Inbox" },
  },
  // SYNC-832: Status Report pages. Whether a person has one in their menu depends on assignments (POC / Team Lead / PM), so
  // the runtime check against the live nav (below) is what decides if the link is offered.
  "status-report": {
    employee: { route: "/status-report", label: "Status Report" },
    pm: { route: "/status-report", label: "Status Report" },
    admin: { route: "/status-report", label: "Status Report" },
    superadmin: { route: "/status-report", label: "Status Report" },
  },
  "poc-status-history": {
    employee: { route: "/status-report/history", label: "Daily Project Status History" },
    pm: { route: "/status-report/history", label: "Daily Project Status History" },
    admin: { route: "/status-report/history", label: "Daily Project Status History" },
    superadmin: { route: "/status-report/history", label: "Daily Project Status History" },
  },
  "team-status-reports": {
    employee: { route: "/team/status-reports", label: "Status Reports" },
  },
  "team-status-report-approvals": {
    employee: { route: "/team/status-report-approvals", label: "Status Report Approvals" },
  },
  "pm-status-reports": {
    pm: { route: "/projects/status-reports", label: "Status Reports" },
  },
  "report-review": {
    pm: { route: "/report-review", label: "Report Review" },
    admin: { route: "/report-review", label: "Report Review" },
    superadmin: { route: "/report-review", label: "Report Review" },
  },
  "admin-status-reports": {
    admin: { route: "/admin/status-reports", label: "Status Reports" },
    superadmin: { route: "/admin/status-reports", label: "Status Reports" },
  },
  "admin-status-report-audit": {
    admin: { route: "/admin/status-report-audit", label: "Status Report Audit" },
    superadmin: { route: "/admin/status-report-audit", label: "Status Report Audit" },
  },
  "my-projects": {
    employee: { route: "/my-projects", label: "My Projects" },
  },
  "projects-allocation": {
    admin: { route: "/admin/projects", label: "Projects & Allocation" },
  },
  utilization: {
    employee: { route: "/utilization", label: "My Utilization" },
    pm: { route: "/projects/utilization", label: "Projects Utilization" },
  },
  blockers: {
    employee: { route: "/blockers", label: "My Blockers" },
    pm: { route: "/projects/blockers", label: "Blockers" },
  },
  approvals: {
    // Employee entry covers team leads (EMPLOYEE role who leads a project). Non-leads
    // navigated here will see an empty approvals page — acceptable; the route is valid.
    employee: { route: "/team/approvals", label: "Approvals" },
    pm: { route: "/projects/approvals", label: "Escalated Approvals" },
  },
  reports: {
    employee: { route: "/team/reports", label: "Reports" },
    pm: { route: "/projects/reports", label: "Reports" },
  },
  "user-management": {
    admin: { route: "/admin/users", label: "User Management" },
  },
  "org-masters": {
    admin: { route: "/admin/org-masters", label: "Organization Masters" },
    superadmin: { route: "/admin/org-masters", label: "Organization Masters" },
  },
  "business-rules": {
    admin: { route: "/admin/rules", label: "Business Rules" },
    superadmin: { route: "/admin/rules", label: "Business Rules" },
  },
  "roles-access": {
    admin: { route: "/admin/roles", label: "Roles & Access" },
  },
  "audit-log": {
    admin: { route: "/admin/audit", label: "Audit Log" },
  },
  "reportee-pm-projects": {
    superadmin: { route: "/admin/reportee/pm/projects", label: "Projects & Allocation" },
  },
  "reportee-pm-eod": {
    superadmin: { route: "/admin/reportee/pm/eod", label: "EOD Reports" },
  },
  "reportee-pm-utilization": {
    superadmin: { route: "/admin/reportee/pm/utilization", label: "Project Utilization" },
  },
  "ai-assistant-admin": {
    superadmin: { route: "/admin/ai", label: "AI & Automation" },
  },

  // Shared pages: reachable via the topbar for every role, not through getNavPaths(role) — see
  // Shell.tsx's own allowlist (`isAllowed`), which resolveSharedTarget below mirrors.
  notifications: { employee: { route: "/notifications", label: "Notifications" } },
  profile: { employee: { route: "/profile", label: "Profile" } },
  "change-password": { employee: { route: "/change-password", label: "Change Password" } },
  preferences: { employee: { route: "/preferences", label: "Preferences" } },
};

const SHARED_PAGE_IDS = new Set(["notifications", "profile", "change-password", "preferences"]);

export interface PageTarget {
  route: string;
  label: string;
}

/** Resolves pageId -> route for this role, or null if unreachable, placeholder, or unknown — never falls back to a guess. */
export function resolvePageTarget(pageId: string, role: Role, capabilities?: ServerUserCapabilities): PageTarget | null {
  if (SHARED_PAGE_IDS.has(pageId)) {
    const shared = PAGE_TARGETS[pageId]?.employee; // route/label are role-independent for shared pages
    return shared ?? null;
  }

  const entry = PAGE_TARGETS[pageId]?.[role];
  if (!entry) {
    return null;
  }
  // Re-validated against the live nav, not just this static map — see module javadoc.
  // An employee who leads a project also sees the Team Lead section; the role alone cannot tell, so those routes count.
  const leadRoute = role === "employee" && getLeadNavPaths().includes(entry.route);
  // Status Report pages (POC, Report Review) are in the menu by assignment, not by role: when the caller's capabilities are known they decide.
  const byCapability = capabilities !== undefined && getNavPaths(role, capabilities).includes(entry.route);
  if (!leadRoute && !byCapability && !getNavPaths(role).includes(entry.route)) {
    return null;
  }
  return entry;
}

export function canNavigateTo(pageId: string, role: Role, capabilities?: ServerUserCapabilities): boolean {
  return resolvePageTarget(pageId, role, capabilities) !== null;
}

/**
 * The registry pageId for the current pathname, for this role — or null if it isn't one of the
 * assistant's known pages. Rebuilt on every call rather than cached: the map is 32 entries, cheap
 * to scan, and a per-role cache keyed only by pathname would risk serving one role's mapping to
 * another if this were ever called for more than one role in the same session.
 */
export function pageIdFor(role: Role, pathname: string): string | null {
  for (const [pageId, byRole] of Object.entries(PAGE_TARGETS)) {
    const entry = SHARED_PAGE_IDS.has(pageId) ? byRole?.employee : byRole?.[role];
    if (entry && entry.route === pathname) {
      return pageId;
    }
  }
  return null;
}
