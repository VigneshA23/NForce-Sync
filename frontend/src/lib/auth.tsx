import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import axios from 'axios';
import type { Role } from './types';
import { getMe, toRole } from '../api/auth';
import type { ServerUser, ServerUserCapabilities } from '../api/auth';
import { clearStoredDateFilter } from './teamDashboardDateFilter';
import { getNavPaths } from './nav';
import { sameSessionUser } from './sessionRefresh';

const SESSION_KEY = 'nfsync_session';

interface StoredSession {
  token: string;
  user: AuthUser;
}

function loadSession(): StoredSession | null {
  try {
    const raw = localStorage.getItem(SESSION_KEY);
    return raw ? (JSON.parse(raw) as StoredSession) : null;
  } catch {
    return null;
  }
}

function saveSession(s: StoredSession | null): void {
  try {
    if (s) localStorage.setItem(SESSION_KEY, JSON.stringify(s));
    else localStorage.removeItem(SESSION_KEY);
  } catch {}
}

function initials(name: string): string {
  return name
    .split(' ')
    .filter(Boolean)
    .slice(0, 2)
    .map((w) => w[0].toUpperCase())
    .join('');
}

export type { ServerUserCapabilities };

export interface AuthUser {
  id: number;
  name: string;
  initials: string;
  email: string;
  role: Role;
  employeeCode: string;
  mustChangePassword: boolean;
  capabilities: ServerUserCapabilities;
}

const EMPTY_CAPABILITIES: ServerUserCapabilities = {
  leadsProjectIds: [],
  leadsProjectNames: [],
  managesProjectIds: [],
  managesProjectNames: [],
  hasDirectReports: false,
  eodForm: null,
  submitsEod: false,
  pocProjectIds: [],
  pocViewProjectIds: [],
  statusReportMenuVisible: false,
  statusAppConfigured: false,
  statusReviewVisible: false,
  statusApprovalsPending: false,
  eodApprovalsHeld: false,
};

export function buildAuthUser(serverUser: ServerUser, mustChangePassword?: boolean): AuthUser {
  return {
    id:                 serverUser.id,
    name:               serverUser.fullName,
    initials:           initials(serverUser.fullName),
    email:              serverUser.email,
    role:               toRole(serverUser.role),
    employeeCode:       serverUser.employeeCode,
    mustChangePassword: mustChangePassword ?? serverUser.mustChangePassword,
    capabilities:       serverUser.capabilities ?? EMPTY_CAPABILITIES,
  };
}

// No failed-attempt counter here: sign-in lockout is enforced per account by the backend
// (see AccountLockoutService). A client-side tally was global across emails, reset on refresh,
// and could be skipped entirely by calling the API directly.
interface AuthContextValue {
  user: AuthUser | null;
  token: string | null;
  /** True while a saved session is still being re-validated with getMe (its role/capabilities may be stale). */
  loading: boolean;
  loginWithCredentials: (token: string, user: AuthUser) => void;
  logout: () => void;
  /**
   * Re-reads /api/auth/me quietly (no loading flag, no logout on failure) and replaces the user only if something changed, so
   * the page the person is on keeps its state. Used by SessionRefresher; best effort.
   */
  refreshSession: () => Promise<void>;
}

export const ROLE_LANDING: Record<Role, string> = {
  employee:   '/dashboard',
  pm:         '/projects/dashboard',
  admin:      '/admin/dashboard',
  // Super Admin no longer owns the Admin Dashboard (user-administration stats) — it lands on
  // its own Executive Dashboard (organization-wide oversight) instead.
  superadmin: '/admin/executive-dashboard',
};

/** Landing route for a role — the screen shown after login; also the target of the sidebar logo. */
export function getHomeRouteForRole(role: Role): string {
  return ROLE_LANDING[role];
}

/**
 * `preferred` when this user can actually open it, otherwise their role's landing page — so a
 * legacy/shared URL never sends someone to a screen that would only show "Not authorized".
 */
export function resolveAllowedRoute(role: Role, capabilities: ServerUserCapabilities, preferred: string): string {
  return getNavPaths(role, capabilities).includes(preferred) ? preferred : ROLE_LANDING[role];
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const initSession = useRef(loadSession());
  const [user, setUser]   = useState<AuthUser | null>(initSession.current?.user ?? null);
  const [token, setToken] = useState<string | null>(initSession.current?.token ?? null);
  // A saved session's role/capabilities can be out of date (e.g. the account was promoted since
  // last login). Hold protected routes until getMe has confirmed or replaced them.
  const [loading, setLoading] = useState<boolean>(!!initSession.current?.token);
  const tokenRef = useRef<string | null>(token);
  tokenRef.current = token;

  useEffect(() => {
    const savedToken = initSession.current?.token;
    if (!savedToken) return;
    getMe(savedToken)
      .then((serverUser) => {
        const freshUser = buildAuthUser(serverUser);
        setUser(freshUser);
        setToken(savedToken);
        saveSession({ token: savedToken, user: freshUser });
      })
      .catch((err) => {
        // A 403 means the token is valid but the account is restricted — currently only the
        // force-change-password gate in JwtFilter. Keep the session so a refresh on that
        // screen doesn't bounce the user back to /login. Only clear on 401 / bad token.
        if (axios.isAxiosError(err) && err.response?.status === 403) return;
        if (initSession.current?.user) clearStoredDateFilter(initSession.current.user.id);
        saveSession(null);
        setUser(null);
        setToken(null);
      })
      .finally(() => setLoading(false));
  }, []);

  function loginWithCredentials(newToken: string, newUser: AuthUser) {
    setLoading(false);
    saveSession({ token: newToken, user: newUser });
    setToken(newToken);
    setUser(newUser);
  }

  const refreshSession = useCallback(async () => {
    const current = tokenRef.current;
    if (!current) return;
    try {
      const fresh = buildAuthUser(await getMe(current));
      setUser((prev) => {
        if (prev && sameSessionUser(prev, fresh)) return prev;      // nothing changed: same object, nothing re-renders
        saveSession({ token: current, user: fresh });
        return fresh;
      });
    } catch {
      // best effort: a 401/403/network error here is handled by the normal flows, never by a background refresh
    }
  }, []);

  function logout() {
    if (user) clearStoredDateFilter(user.id);
    saveSession(null);
    setToken(null);
    setUser(null);
  }

  return (
    <AuthContext.Provider value={{ user, token, loading, loginWithCredentials, logout, refreshSession }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
