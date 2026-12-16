// @vitest-environment jsdom
/**
 * SYNC-894: a browser refresh on any page must reopen that same page, not the Dashboard. A refresh starts the app from a saved session
 * (localStorage) at the current URL; the session is re-validated with /auth/me and the route guards then run. The URL must survive that.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import App from './App';
import * as authApi from './api/auth';
import { api } from './api/client';
import type { ServerUser } from './api/auth';
import { resetLastPathForTests } from './lib/lastPath';

vi.mock('./api/auth', async () => {
  const actual = await vi.importActual<typeof import('./api/auth')>('./api/auth');
  return { ...actual, getMe: vi.fn() };
});
const getMe = vi.mocked(authApi.getMe);
vi.setConfig({ testTimeout: 30_000 });   // the first lazy page chunk can be slow when the whole suite runs in parallel

function caps(over: Partial<ServerUser['capabilities']> = {}): ServerUser['capabilities'] {
  return {
    leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [], hasDirectReports: false,
    eodForm: 'PROJECT_GROUPED', submitsEod: true, pocProjectIds: [], statusReportMenuVisible: true, ...over,
  } as ServerUser['capabilities'];
}
function serverUser(role: ServerUser['role'], over: Partial<ServerUser['capabilities']> = {}): ServerUser {
  return { id: 7, fullName: 'Asha Rao', email: 'asha@x.com', role, employeeCode: 'NF-1', status: 'ACTIVE', mustChangePassword: false, capabilities: caps(over) } as ServerUser;
}

let path = '';
function Probe() { path = useLocation().pathname; return null; }

async function refreshOn(url: string, role: 'employee' | 'pm' | 'admin' | 'superadmin', user: ServerUser) {
  // what the previous page load saved: the same user, as the login stored it
  localStorage.setItem('nfsync_session', JSON.stringify({ token: 'tok', user: {
    id: 7, name: 'Asha Rao', initials: 'AR', email: 'asha@x.com', role, employeeCode: 'NF-1', mustChangePassword: false, capabilities: user.capabilities } }));
  getMe.mockResolvedValue(user);
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[url]}><Probe /><App /></MemoryRouter>
    </QueryClientProvider>,
  );
  await waitFor(() => expect(getMe).toHaveBeenCalled());
  await new Promise(r => setTimeout(r, 400));       // let the guards and any redirect settle
}

beforeEach(() => {
  localStorage.clear(); sessionStorage.clear(); resetLastPathForTests(); getMe.mockReset(); path = '';
  vi.spyOn(api, 'get').mockRejectedValue(new Error('offline'));
  vi.spyOn(api, 'post').mockRejectedValue(new Error('offline'));
});
afterEach(() => { cleanup(); vi.restoreAllMocks(); });

describe('refreshing keeps the current page (SYNC-894)', () => {
  it('an employee on My EOD History', async () => {
    await refreshOn('/eod/history', 'employee', serverUser('EMPLOYEE', { pocProjectIds: [3] }));
    expect(path).toBe('/eod/history');
  });
  it('an employee who is a Status Report POC on Status Reports', async () => {
    await refreshOn('/status-report', 'employee', serverUser('EMPLOYEE', { pocProjectIds: [3] }));
    expect(path).toBe('/status-report');
  });
  it('a Team Lead on Status Reports', async () => {
    await refreshOn('/team/status-reports', 'employee', serverUser('EMPLOYEE', { leadsProjectIds: [10], leadsProjectNames: ['Alpha'] }));
    expect(path).toBe('/team/status-reports');
  });
  it('a Project Manager on Status Reports', async () => {
    await refreshOn('/projects/status-reports', 'pm', serverUser('PM', { managesProjectIds: [10], managesProjectNames: ['Alpha'] }));
    expect(path).toBe('/projects/status-reports');
  });
  it('an Admin on Users', async () => {
    await refreshOn('/admin/users', 'admin', serverUser('ADMIN'));
    expect(path).toBe('/admin/users');
  });
  it('a Super Admin on Status Reports', async () => {
    await refreshOn('/admin/status-reports', 'superadmin', serverUser('SUPERADMIN'));
    expect(path).toBe('/admin/status-reports');
  });

  // the host answered the deep link by redirecting to "/": the app starts at "/" on a reload and must go back to the page, not the Dashboard
  it('a reload that lands on "/" reopens the page the user was on', async () => {
    sessionStorage.setItem('nfsync_last_path', JSON.stringify({ userId: 7, path: '/eod/history' }));
    vi.spyOn(performance, 'getEntriesByType').mockReturnValue([{ type: 'reload' } as unknown as PerformanceEntry]);
    await refreshOn('/', 'employee', serverUser('EMPLOYEE', { pocProjectIds: [3] }));
    expect(path).toBe('/eod/history');
  });
  it('opening "/" normally (not a reload) still lands on the Dashboard', async () => {
    sessionStorage.setItem('nfsync_last_path', JSON.stringify({ userId: 7, path: '/eod/history' }));
    await refreshOn('/', 'employee', serverUser('EMPLOYEE'));
    expect(path).toBe('/dashboard');
  });

  // SYNC-894 (the real cause): the host redirects /eod/history to /eod/history/, and a path that kept its slash was bounced to the Dashboard
  it('a deep link that arrives with a trailing slash stays on the page (and loses the slash)', async () => {
    await refreshOn('/eod/history/', 'employee', serverUser('EMPLOYEE', { pocProjectIds: [3] }));
    expect(path).toBe('/eod/history');
  });
  it('trailing slash: a Team Lead, a PM and an Admin too', async () => {
    await refreshOn('/team/status-reports/', 'employee', serverUser('EMPLOYEE', { leadsProjectIds: [10], leadsProjectNames: ['Alpha'] }));
    expect(path).toBe('/team/status-reports');
    cleanup(); resetLastPathForTests();
    await refreshOn('/projects/status-reports/', 'pm', serverUser('PM', { managesProjectIds: [10], managesProjectNames: ['Alpha'] }));
    expect(path).toBe('/projects/status-reports');
    cleanup(); resetLastPathForTests();
    await refreshOn('/admin/users/', 'admin', serverUser('ADMIN'));
    expect(path).toBe('/admin/users');
  });
});
