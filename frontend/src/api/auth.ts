import axios from 'axios';
import { api } from './client';
import type { Role } from '../lib/types';

const BACKEND_ROLE_MAP: Record<string, Role> = {
  EMPLOYEE:   'employee',
  SUPERADMIN: 'superadmin',
  PM:         'pm',
  ADMIN:      'admin',
};

export interface ServerUserCapabilities {
  leadsProjectIds: number[];
  leadsProjectNames: string[];
  managesProjectIds: number[];
  managesProjectNames: string[];
  hasDirectReports: boolean;
  /** null = no EOD submission; 'PROJECT_GROUPED' = task-based; 'PLAIN_LOG' = daily log */
  eodForm: 'PROJECT_GROUPED' | 'PLAIN_LOG' | null;
  /** Convenience: true when eodForm is non-null */
  submitsEod: boolean;
  /** True only for an EMPLOYEE on the bench today (server's BenchModePolicy). Optional for older servers. */
  benchMode?: boolean;
  /** The bench Working-day total before any time adjustment — the server's one constant (BenchModePolicy). */
  benchDailyHours?: number;
  /** Status Report POC: projects this user is POC of and may file for today (project ACTIVE), recomputed by the server on every read. Optional for older servers. */
  pocProjectIds?: number[];
  /** SYNC-922: every project this user is POC of, in any status (pocProjectIds is the ACTIVE ones, the ones they can file for). The Status Report page stays for these, view-only. */
  pocViewProjectIds?: number[];
  /** Whether the Status Report (filing) item is shown: today's per-role rule while enforcement is off, else "pocProjectIds is not empty". A pure POC rule. */
  statusReportMenuVisible?: boolean;
  /** Whether the Project Status connection is set up on the server (address and secret). The Project Status menu section is hidden while false. Optional for older servers. */
  statusAppConfigured?: boolean;
  /** Whether the native Report Review is shown: Admin / Super Admin, a PM with a project of any status, or a Team Lead (read-only). The server computes it with the review queue's own scope. Optional for older servers. */
  statusReviewVisible?: boolean;
  /** SYNC-773: a daily report is still waiting on this person as the approver fixed at submit time, even if they no longer lead its project (a replaced Team Lead). The server also sets statusReviewVisible for them, so Report Review is offered. Optional for older servers. */
  statusApprovalsPending?: boolean;
  /** SYNC-773 (EOD): this person was the approver of at least one EOD piece, in any status, and may no longer lead the project (a replaced Team Lead). Keeps "Approvals" in their menu. Optional for older servers. */
  eodApprovalsHeld?: boolean;
}

export interface ServerUser {
  id: number;
  fullName: string;
  email: string;
  role: string;
  employeeCode: string;
  status: string;
  mustChangePassword: boolean;
  capabilities: ServerUserCapabilities;
}

export function toRole(serverRole: string): Role {
  return BACKEND_ROLE_MAP[serverRole] ?? (serverRole.toLowerCase() as Role);
}

export async function login(
  email: string,
  password: string,
): Promise<{ token: string; user: ServerUser; mustChangePassword: boolean }> {
  const res = await api.post<{ token: string; user: ServerUser; mustChangePassword: boolean }>(
    '/auth/login',
    { email, password },
  );
  return res.data;
}

// ── Sign-in failure shapes ────────────────────────────────────────────────────
// The server distinguishes two failures: 401 (bad credentials, with how many tries are left before
// the account locks) and 423 (Account Lockout in force, with the seconds until it lifts). Both are
// read straight off the axios error, so the UI never has to guess at the policy.

/** HTTP 423 Locked. */
export const LOCKED_STATUS = 423;

export interface LoginLockedError {
  retryAfterSeconds: number;
}

/** Returns the lockout details when the error is a 423, otherwise null. */
export function asLockedError(err: unknown): LoginLockedError | null {
  if (!axios.isAxiosError(err) || err.response?.status !== LOCKED_STATUS) return null;
  const seconds = Number(err.response?.data?.retryAfterSeconds);
  return { retryAfterSeconds: Number.isFinite(seconds) && seconds > 0 ? seconds : 0 };
}

/** Attempts left before lockout, from a 401 body. Null when the server didn't say. */
export function attemptsRemainingFrom(err: unknown): number | null {
  if (!axios.isAxiosError(err) || err.response?.status !== 401) return null;
  const remaining = Number(err.response?.data?.attemptsRemaining);
  return Number.isFinite(remaining) ? remaining : null;
}

/**
 * currentPassword is omitted for the forced-password-change flow (temporary password from a
 * Super Admin reset or the forgot-password email) — the backend already knows the caller
 * authenticated with it via /login and does not ask for it again. A voluntary change (from the
 * account settings page) must still pass it.
 */
export async function changePassword(
  newPassword: string,
  currentPassword?: string,
): Promise<{ token: string; user: ServerUser; mustChangePassword: boolean }> {
  const res = await api.post<{ token: string; user: ServerUser; mustChangePassword: boolean }>(
    '/auth/change-password',
    { currentPassword, newPassword },
  );
  return res.data;
}

/**
 * True when /login rejected a correct temporary password because it has passed its expiry
 * (HTTP 401 with code TEMP_PASSWORD_EXPIRED) — the UI sends the user to the "Link expired" page.
 */
export function isTempPasswordExpiredError(err: unknown): boolean {
  return axios.isAxiosError(err) && err.response?.status === 401
    && err.response?.data?.code === 'TEMP_PASSWORD_EXPIRED';
}

export type NewLinkResult = 'sent' | 'throttled' | 'unreachable';

/**
 * Asks for a fresh reset link. The server answers the same way whether or not the address is
 * registered. Two failures are safe to surface because neither depends on the account: 429 (too
 * many requests for this address) and no response at all (server down / network). Any other
 * server answer is reported as 'sent' on purpose — the generic confirmation must not hint at
 * whether the address exists.
 */
export async function requestNewLink(email: string): Promise<NewLinkResult> {
  try {
    await api.post('/auth/forgot-password', { email: email.trim().toLowerCase() });
  } catch (err) {
    if (axios.isAxiosError(err)) {
      if (!err.response) return 'unreachable';
      if (err.response.status === 429) return 'throttled';
    }
  }
  return 'sent';
}

/**
 * Checked when the sign-in screen is opened from the password-reset email link, so the email
 * field can be pre-filled and an expired/used/unknown link can be reported. Never returns a
 * password or a session — actual authentication still happens through the normal login() call.
 */
export async function checkResetTokenValid(
  token: string,
): Promise<{ valid: boolean; firstName?: string; email?: string }> {
  const res = await api.get<{ valid: boolean; firstName?: string; email?: string }>(
    '/auth/reset-password-token-status',
    { params: { token } },
  );
  return res.data;
}

export async function getMe(token: string): Promise<ServerUser> {
  const res = await api.get<ServerUser>('/auth/me', {
    headers: { Authorization: `Bearer ${token}` },
  });
  return res.data;
}
