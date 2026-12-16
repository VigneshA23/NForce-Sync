import { lazy, Suspense, useEffect } from 'react';
import { Navigate, Outlet, Route, Routes, useLocation } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { ThemeProvider } from './lib/theme';
import { AccentColorProvider } from './lib/accentColor';
import { DensityProvider } from './lib/density';
import { FontSizeProvider } from './lib/fontSize';
import { AccessibilityProvider } from './lib/accessibility';
import { AuthProvider, useAuth, ROLE_LANDING, resolveAllowedRoute } from './lib/auth';
import { pathToRestoreAfterReload } from './lib/lastPath';
import { withoutTrailingSlash } from './lib/nav';
import { ToastProvider } from './lib/toast';
import { todayISO } from './lib/date';
import { prefetchTeamLeadLanding } from './api/teamLead';
import { Shell } from './components/Shell';
import { ErrorBoundary } from './components/ErrorBoundary';
import { GlobalLoader } from './components/GlobalLoader';
import { NotAuthorized } from './pages/NotAuthorized';
import Login               from './pages/auth/Login';
import Forgot              from './pages/auth/Forgot';
import Reset               from './pages/auth/Reset';
import LinkExpired         from './pages/auth/LinkExpired';
import Locked              from './pages/auth/Locked';
import Inactive            from './pages/auth/Inactive';
import ForceChangePassword from './pages/auth/ForceChangePassword';

const AdminDashboard      = lazy(() => import('./pages/admin/Dashboard'));
const ExecutiveDashboard  = lazy(() => import('./pages/admin/ExecutiveDashboard'));
const UnallocatedResources = lazy(() => import('./pages/admin/UnallocatedResources'));
const UserManagement      = lazy(() => import('./pages/admin/UserManagement'));
const AuditLog            = lazy(() => import('./pages/admin/AuditLog'));
const StatusReportPocCoverage = lazy(() => import('./pages/admin/StatusReportPocCoverage'));
const StatusReport        = lazy(() => import('./pages/statusReport/StatusReportPage'));
const StatusHistory       = lazy(() => import('./pages/statusReport/StatusHistoryPage'));
const DailyReport          = lazy(() => import('./pages/statusReport/DailyReportPage'));
const WeeklyReport         = lazy(() => import('./pages/statusReport/WeeklyReportPage'));
const ReportReview        = lazy(() => import('./pages/statusReport/ReportReviewPage'));
const TeamReportView      = lazy(() => import('./pages/statusReport/ReportReviewPage').then(m => ({ default: m.TeamReportView })));
const TeamLeadStatusReports = lazy(() => import('./pages/statusReport/ScopedStatusReports').then(m => ({ default: m.TeamLeadStatusReports })));
const PmStatusReports     = lazy(() => import('./pages/statusReport/ScopedStatusReports').then(m => ({ default: m.PmStatusReports })));
const StatusReportApprovals = lazy(() => import('./pages/statusReport/StatusReportApprovalsPage'));
const AdminStatusReports = lazy(() => import('./pages/admin/AdminStatusReports'));
const StatusReportExcuses = lazy(() => import('./pages/admin/StatusReportExcuses'));
const StatusReportAudit   = lazy(() => import('./pages/admin/StatusReportAudit'));
const ProjectWorkspace    = lazy(() => import('./pages/ProjectStatus').then(m => ({ default: m.ProjectWorkspacePage })));
const RolesAccess         = lazy(() => import('./pages/admin/RolesAccess'));
const AiAssistantAdmin    = lazy(() => import('./pages/admin/AiAssistantAdmin'));
const OrganizationMasters = lazy(() => import('./pages/admin/OrganizationMasters'));
const BusinessRules       = lazy(() => import('./pages/admin/BusinessRules'));
const EmployeeDashboard   = lazy(() => import('./pages/employee/Dashboard'));
const EmployeeMyProjects  = lazy(() => import('./pages/employee/MyProjects'));
const MyBlockers          = lazy(() => import('./pages/employee/MyBlockers'));
const EmployeeEodInbox    = lazy(() => import('./pages/employee/EodInbox'));
const MyUtilization       = lazy(() => import('./pages/employee/MyUtilization'));
const SubmitEOD           = lazy(() => import('./pages/employee/SubmitEOD'));
const DailyLogForm        = lazy(() => import('./pages/employee/DailyLogForm'));
const EodHistory          = lazy(() => import('./pages/employee/EodHistory'));
const TeamDashboard       = lazy(() => import('./pages/lead/TeamDashboard'));
const MyProjects          = lazy(() => import('./pages/lead/MyProjects'));
const Approvals           = lazy(() => import('./pages/Approvals'));
const TeamUtilization     = lazy(() => import('./pages/lead/TeamUtilization'));
const Blockers            = lazy(() => import('./pages/lead/Blockers'));
const EodInbox            = lazy(() => import('./pages/lead/EodInbox'));
const ProjectsAllocation  = lazy(() => import('./pages/pm/ProjectsAllocation'));
const ProjectsUtilization = lazy(() => import('./pages/pm/ProjectsUtilization'));
const ApprovalsPM         = lazy(() => import('./pages/pm/ApprovalsPM'));
const ProjectDashboard    = lazy(() => import('./pages/pm/ProjectDashboard'));
const ProjectSettings     = lazy(() => import('./pages/pm/ProjectSettings'));
const StatusReportPocProjects = lazy(() => import('./pages/pm/StatusReportPocProjects'));
const ReportsDashboard    = lazy(() => import('./pages/pm/ReportsDashboard'));
const LeadReportsDashboard = lazy(() => import('./pages/lead/ReportsDashboard'));
const PmBlockers          = lazy(() => import('./pages/pm/Blockers'));
const PmEodInbox          = lazy(() => import('./pages/pm/EodInbox'));

// My Reports (Reporting Manager)
const MyReportsOverview    = lazy(() => import('./pages/my-reports/Overview'));
const MyReportsEodStatus   = lazy(() => import('./pages/my-reports/EodStatus'));
const MyReportsEodStatusDetail = lazy(() => import('./pages/my-reports/EodStatusDetail'));
const MyReportsUtilization = lazy(() => import('./pages/my-reports/Utilization'));
const MyReportsApprovals   = lazy(() => import('./pages/my-reports/Approvals'));
const MyReportsBlockers    = lazy(() => import('./pages/my-reports/Blockers'));
const MyReportsEodInbox    = lazy(() => import('./pages/my-reports/EodInbox'));
const MyReportsReports     = lazy(() => import('./pages/my-reports/Reports'));

// Super Admin Reportee Views — Project Manager Views only (Team Lead Views was removed from
// Super Admin's navigation/access; Team Lead's own navigation/permissions are unaffected).
// Reuses the PM components above at dedicated routes. "Projects" and "Resource Allocation" were
// consolidated into one "Projects & Allocation" entry/route (PmProjects) — the underlying
// ProjectsAllocation page already has its own internal Projects/Allocation tabs, so a second
// route/wrapper for Allocation was redundant. Utilization reuses the same lazy chunk already
// declared above.
const ReporteePmProjects    = lazy(() => import('./pages/admin/reportee/PmProjects'));
const ReporteePmEod         = lazy(() => import('./pages/admin/reportee/PmEod'));
const ReporteePmUtilization = lazy(() => import('./pages/admin/reportee/PmUtilization'));

const Profile             = lazy(() => import('./pages/Profile'));
const Notifications       = lazy(() => import('./pages/Notifications'));
const ChangePassword      = lazy(() => import('./pages/ChangePassword'));
const Preferences         = lazy(() => import('./pages/Preferences'));

// Eagerly trigger dynamic imports for the chunks a role will commonly visit.
// Runs once after login; by the time the user navigates, the chunk is cached.
function ChunkPrefetcher() {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  useEffect(() => {
    if (!user) return;
    // Shared — everyone uses these
    import('./pages/Profile');
    import('./pages/Notifications');
    import('./pages/Preferences');
    import('./pages/employee/Dashboard');
    import('./pages/employee/MyUtilization');
    import('./pages/employee/SubmitEOD');
    import('./pages/employee/EodHistory');
    // Role-specific heavy chunks
    if (user.role === 'employee') {
      import('./pages/employee/Dashboard');
      import('./pages/employee/MyBlockers');
      import('./pages/employee/EodInbox');
    } else if (user.role === 'admin') {
      import('./pages/admin/Dashboard');
      import('./pages/admin/UserManagement');
      import('./pages/pm/ProjectsAllocation');
      import('./pages/admin/AuditLog');
      import('./pages/admin/RolesAccess');
      import('./pages/admin/OrganizationMasters');
      import('./pages/admin/BusinessRules');
    } else if (user.role === 'superadmin') {
      import('./pages/admin/ExecutiveDashboard');
      import('./pages/admin/OrganizationMasters');
      import('./pages/admin/BusinessRules');
      // Reportee Views (Super Admin visibility into PM operational pages — Team Lead Views was
      // removed from Super Admin's navigation/access).
      import('./pages/admin/reportee/PmProjects');
    } else if ((user.capabilities?.leadsProjectIds?.length ?? 0) > 0) {
      import('./pages/lead/TeamDashboard');
      import('./pages/lead/MyProjects');
      import('./pages/Approvals');
      import('./pages/lead/TeamUtilization');
      import('./pages/lead/Blockers');
      import('./pages/lead/EodInbox');
      // Also warm today's dashboard data in parallel with the chunk import, so the landing
      // page renders with data already in flight instead of waiting for chunk-load-then-fetch.
      prefetchTeamLeadLanding(queryClient, todayISO());
    } else if (user.role === 'pm') {
      import('./pages/pm/ProjectsAllocation');
      import('./pages/pm/ApprovalsPM');
      import('./pages/pm/ProjectDashboard');
      import('./pages/pm/ReportsDashboard');
      import('./pages/pm/ProjectsUtilization');
      import('./pages/pm/Blockers');
      import('./pages/pm/EodInbox');
      import('./pages/Approvals');
    }
  }, [user?.role]); // eslint-disable-line react-hooks/exhaustive-deps
  return null;
}

function RequireAuth() {
  const { user, loading } = useAuth();
  const location = useLocation();
  // Saved role/capabilities may be stale until getMe resolves — don't evaluate route guards yet.
  if (loading) return <GlobalLoader />;
  if (!user) return <Navigate to="/login" replace />;
  if (user.mustChangePassword && location.pathname !== '/force-change-password') {
    return <Navigate to="/force-change-password" replace />;
  }
  return (
    <>
      <ChunkPrefetcher />
      <Outlet />
    </>
  );
}

// Reached via RequireAuth's forced-change redirect after login with a temporary password. Kept
// outside the Shell-wrapped RequireAuth block since it renders without Shell chrome.
function ForceChangePasswordRoute() {
  const { user } = useAuth();
  if (!user) return <Navigate to="/login" replace />;
  return <ForceChangePassword />;
}

function RedirectAuth() {
  const { user } = useAuth();
  if (user) return <Navigate to={ROLE_LANDING[user.role]} replace />;
  return <Outlet />;
}

function RoleLanding() {
  const { user } = useAuth();
  // SYNC-894: a refresh that arrived here (the host redirected a deep link to "/") goes back to the page the user was on.
  const restore = pathToRestoreAfterReload(user!.id, user!.role, user!.capabilities);
  return <Navigate to={restore ?? ROLE_LANDING[user!.role]} replace />;
}

/** Legacy /projects URLs: PM dashboard for users who can open it, else the user's own landing page. */
function ProjectsDashboardRedirect() {
  const { user } = useAuth();
  if (!user) return <Navigate to="/login" replace />;
  return <Navigate to={resolveAllowedRoute(user.role, user.capabilities, '/projects/dashboard')} replace />;
}

/** Routes /eod/submit to the correct form based on the user's computed eodForm capability. */
function EodSubmitRoute() {
  const { user } = useAuth();
  const eodForm = user?.capabilities?.eodForm;
  if (eodForm === 'PLAIN_LOG') return <DailyLogForm />;
  return <SubmitEOD />;
}

function AppRoutes() {
  const { pathname, search, hash } = useLocation();
  // SYNC-894: the host redirects a deep link to its slashed form ("/eod/history/"); keep one canonical URL so every path check agrees.
  if (pathname.length > 1 && pathname.endsWith('/')) {
    return <Navigate to={withoutTrailingSlash(pathname) + search + hash} replace />;
  }
  return (
    <Routes>
      {/* Auth routes — redirect to dashboard if already signed in */}
      <Route element={<RedirectAuth />}>
        <Route path="/login"  element={<Login />} />
        <Route path="/forgot" element={<Forgot />} />
        <Route path="/request-new-link" element={<Forgot variant="newLink" />} />
        <Route path="/link-expired" element={<LinkExpired />} />
        <Route path="/reset"  element={<Reset />} />
      </Route>

      {/* Lockout / inactive — always accessible */}
      <Route path="/locked"   element={<Locked />} />
      <Route path="/inactive" element={<Inactive />} />

      {/* Force-change-password: reachable via a reset-token link (no session) or, once
          logged in, via RequireAuth's forced-change redirect. No Shell chrome either way. */}
      <Route path="/force-change-password" element={<ForceChangePasswordRoute />} />

      {/* App shell — requires auth */}
      <Route element={<RequireAuth />}>
        <Route element={<Shell />}>
          <Route index element={<RoleLanding />} />

          {/* All feature routes wrapped in a single Suspense boundary for lazy chunks */}
          <Route element={<Suspense fallback={<GlobalLoader fullScreen={false} />}><Outlet /></Suspense>}>

            {/* ── Employee ───────────────────────────── */}
            <Route path="/dashboard"    element={<EmployeeDashboard />} />
            <Route path="/my-projects"  element={<EmployeeMyProjects />} />
            <Route path="/blockers"     element={<MyBlockers />} />
            <Route path="/employee/blockers" element={<MyBlockers />} />
            <Route path="/employee/eod-inbox" element={<EmployeeEodInbox />} />
            <Route path="/eod/submit"  element={<EodSubmitRoute />} />
            <Route path="/eod/history" element={<EodHistory />} />
            <Route path="/utilization" element={<MyUtilization />} />

            {/* ── Team Lead ──────────────────────────── */}
            <Route path="/team/dashboard"   element={<TeamDashboard />} />
            <Route path="/team/projects"    element={<MyProjects />} />
            <Route path="/team/approvals"   element={<Approvals />} />
            <Route path="/team/status-report-approvals" element={<StatusReportApprovals />} />
            <Route path="/team/utilization" element={<TeamUtilization />} />
            <Route path="/team/blockers"    element={<Blockers />} />
            <Route path="/team/eod-inbox"   element={<EodInbox />} />
            <Route path="/team/reports"     element={<LeadReportsDashboard />} />
            <Route path="/team/status-reports" element={<TeamLeadStatusReports />} />
            <Route path="/team/status-reports/:id" element={<TeamReportView />} />

            {/* ── Project Manager ────────────────────── */}
            <Route path="/projects/dashboard"      element={<ProjectDashboard />} />
            <Route path="/projects/status-report-poc" element={<StatusReportPocProjects />} />
            <Route path="/projects/status-reports" element={<PmStatusReports />} />
            <Route path="/projects/:id/settings"   element={<ProjectSettings />} />
            {/* Projects & Allocation is Admin-only (/admin/projects); old PM URLs go to the PM dashboard. */}
            <Route path="/projects"                element={<ProjectsDashboardRedirect />} />
            <Route path="/projects/allocation"     element={<ProjectsDashboardRedirect />} />
            <Route path="/projects/utilization"     element={<ProjectsUtilization />} />
            <Route path="/projects/blockers"       element={<PmBlockers />} />
            <Route path="/projects/eod-inbox"      element={<PmEodInbox />} />
            <Route path="/projects/approvals"      element={<ApprovalsPM />} />
            <Route path="/projects/reports"        element={<ReportsDashboard />} />

            {/* ── Admin (user administration) ───────── */}
            <Route path="/admin/dashboard"    element={<AdminDashboard />} />
            <Route path="/admin/users"        element={<UserManagement />} />
            <Route path="/admin/projects"     element={<ProjectsAllocation />} />
            <Route path="/admin/roles"        element={<RolesAccess />} />
            <Route path="/admin/audit"        element={<AuditLog />} />
            <Route path="/admin/status-report-poc" element={<StatusReportPocCoverage />} />
            <Route path="/admin/status-reports" element={<AdminStatusReports />} />
            <Route path="/admin/status-report-excuses" element={<StatusReportExcuses />} />
            <Route path="/admin/status-report-audit" element={<StatusReportAudit />} />
            {/* ── Super Admin (executive oversight) ──── */}
            <Route path="/admin/executive-dashboard" element={<ExecutiveDashboard />} />
            <Route path="/admin/unallocated-resources" element={<UnallocatedResources />} />

            {/* ── Super Admin (system configuration) ─── */}
            <Route path="/admin/org-masters"  element={<OrganizationMasters />} />
            <Route path="/admin/rules"        element={<BusinessRules />} />
            <Route path="/admin/ai"           element={<AiAssistantAdmin />} />

            {/* ── Super Admin Reportee Views (Project Manager Views only) ── */}
            <Route path="/admin/reportee/pm/projects"      element={<ReporteePmProjects />} />
            <Route path="/admin/reportee/pm/eod"           element={<ReporteePmEod />} />
            <Route path="/admin/reportee/pm/utilization"   element={<ReporteePmUtilization />} />

            {/* ── My Reports (Reporting Manager) ─────── */}
            <Route path="/my-reports/overview"    element={<MyReportsOverview />} />
            <Route path="/my-reports/eod-status"  element={<MyReportsEodStatus />} />
            <Route path="/my-reports/eod-status/:employeeId" element={<MyReportsEodStatusDetail />} />
            <Route path="/my-reports/utilization" element={<MyReportsUtilization />} />
            <Route path="/my-reports/approvals"   element={<MyReportsApprovals />} />
            <Route path="/my-reports/blockers"    element={<MyReportsBlockers />} />
            <Route path="/my-reports/eod-inbox"   element={<MyReportsEodInbox />} />
            <Route path="/my-reports/reports"     element={<MyReportsReports />} />

            {/* ── Project Status (NForce One), opened inside Sync. Reachable only when the "Project Status" menu item is
                 offered to the user (the Shell guard, from the server's capabilities); the launch endpoint's 403 is the authority. ── */}
            <Route path="/status-report"   element={<StatusReport />} />
            <Route path="/status-report/history" element={<StatusHistory />} />
            <Route path="/status-report/new" element={<DailyReport />} />
            <Route path="/status-report/weekly/new" element={<WeeklyReport />} />
            <Route path="/status-report/weekly/:id" element={<WeeklyReport />} />
            <Route path="/status-report/:id" element={<DailyReport />} />
            <Route path="/report-review"   element={<ReportReview />} />
            <Route path="/project-workspace" element={<ProjectWorkspace />} />

            {/* ── Shared ─────────────────────────────── */}
            <Route path="/notifications"   element={<Notifications />} />
            <Route path="/profile"         element={<Profile />} />
            <Route path="/change-password" element={<ChangePassword />} />
            <Route path="/preferences"     element={<Preferences />} />

            {/* Catch-all → 403 inside shell */}
            <Route path="*" element={<NotAuthorized />} />
          </Route>
        </Route>
      </Route>
    </Routes>
  );
}

export default function App() {
  return (
    <ThemeProvider>
      <AccentColorProvider>
        <DensityProvider>
          <FontSizeProvider>
            <AccessibilityProvider>
              <AuthProvider>
                <ToastProvider>
                  {/* Inside the providers so the fallback picks up the theme variables. */}
                  <ErrorBoundary>
                    <AppRoutes />
                  </ErrorBoundary>
                </ToastProvider>
              </AuthProvider>
            </AccessibilityProvider>
          </FontSizeProvider>
        </DensityProvider>
      </AccentColorProvider>
    </ThemeProvider>
  );
}
