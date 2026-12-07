// @vitest-environment jsdom
/**
 * AuthProvider.refreshSession: a quiet re-read of /auth/me. It must not flip the loading flag, must keep the same user object when
 * nothing changed (so nothing re-renders), must apply real changes (a POC losing their projects), and must never log anyone out.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { AuthProvider, useAuth, type AuthUser } from './auth';
import type { ServerUser } from '../api/auth';
import * as authApi from '../api/auth';

vi.mock('../api/auth', async () => {
  const actual = await vi.importActual<typeof import('../api/auth')>('../api/auth');
  return { ...actual, getMe: vi.fn() };
});
const getMe = vi.mocked(authApi.getMe);

function server(over: Partial<ServerUser['capabilities']> = {}): ServerUser {
  return {
    id: 7, fullName: 'Asha Rao', email: 'asha@x.com', role: 'EMPLOYEE', employeeCode: 'NF-1', status: 'ACTIVE', mustChangePassword: false,
    capabilities: {
      leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [], hasDirectReports: false,
      eodForm: 'PROJECT_GROUPED', submitsEod: true, pocProjectIds: [3], statusReportMenuVisible: true, ...over,
    },
  };
}

let seen: { user: AuthUser | null; loading: boolean; refresh: () => Promise<void> } | null = null;
let renders = 0;
const users: (AuthUser | null)[] = [];

function Probe() {
  const { user, loading, refreshSession } = useAuth();
  renders += 1;
  users.push(user);
  seen = { user, loading, refresh: refreshSession };
  return <div data-testid="menu">{String(user?.capabilities.statusReportMenuVisible)}</div>;
}

function mount() {
  localStorage.setItem('nfsync_session', JSON.stringify({ token: 'tok', user: { id: 7, name: 'Asha Rao', initials: 'AR', email: 'asha@x.com', role: 'employee', employeeCode: 'NF-1', mustChangePassword: false, capabilities: server().capabilities } }));
  render(<AuthProvider><Probe /></AuthProvider>);
}

beforeEach(() => { getMe.mockReset(); seen = null; renders = 0; users.length = 0; localStorage.clear(); });
afterEach(cleanup);

describe('AuthProvider.refreshSession', () => {
  it('applies a change — the POC lost the project and the menu — without ever showing a loading state', async () => {
    getMe.mockResolvedValueOnce(server());                                   // the initial validation
    mount();
    await waitFor(() => expect(seen?.loading).toBe(false));

    getMe.mockResolvedValueOnce(server({ pocProjectIds: [], statusReportMenuVisible: false }));
    const loadingFlags: boolean[] = [];
    await act(async () => { await seen!.refresh(); loadingFlags.push(seen!.loading); });

    expect(screen.getByTestId('menu').textContent).toBe('false');
    expect(seen!.user!.capabilities.pocProjectIds).toEqual([]);
    expect(loadingFlags).toEqual([false]);
    expect(JSON.parse(localStorage.getItem('nfsync_session')!).user.capabilities.statusReportMenuVisible).toBe(false);
  });

  it('keeps the very same user object when nothing changed, so no component re-renders', async () => {
    getMe.mockResolvedValue(server());
    mount();
    await waitFor(() => expect(seen?.loading).toBe(false));
    const before = seen!.user;
    const rendersBefore = renders;

    await act(async () => { await seen!.refresh(); });

    expect(seen!.user).toBe(before);
    expect(renders).toBe(rendersBefore);
  });

  it('is ignored when the read fails: the user stays signed in with what they had', async () => {
    getMe.mockResolvedValueOnce(server());
    mount();
    await waitFor(() => expect(seen?.loading).toBe(false));
    const before = seen!.user;

    getMe.mockRejectedValueOnce(Object.assign(new Error('401'), { isAxiosError: true, response: { status: 401 } }));
    await act(async () => { await seen!.refresh(); });

    expect(seen!.user).toBe(before);
    expect(localStorage.getItem('nfsync_session')).not.toBeNull();
  });

  it('does nothing without a token', async () => {
    render(<AuthProvider><Probe /></AuthProvider>);
    await act(async () => { await seen!.refresh(); });
    expect(getMe).not.toHaveBeenCalled();
    expect(seen!.user).toBeNull();
  });
});
