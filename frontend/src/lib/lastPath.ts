import { getNavPaths, navPathFor } from './nav';
import type { Role } from './types';
import type { ServerUserCapabilities } from './auth';

/**
 * SYNC-894: a browser refresh must reopen the page the user was on. The app itself keeps the URL on a refresh; but when the host answers a
 * deep link by redirecting to "/" (a rewrite set up as a redirect), the app starts at "/" and the role landing page (the Dashboard) wins. So
 * the page being viewed is remembered per tab, and a RELOAD that arrives at "/" reopens it, only if this user may open it, and only once per
 * page load (so clicking through to "/" later behaves as before).
 */
const KEY = 'nfsync_last_path';
const EXTRA_ALLOWED = ['/notifications', '/profile', '/preferences', '/change-password'];

let consumed = false;

/** Test hook: a new page load. */
export function resetLastPathForTests(): void { consumed = false; }

export function rememberPath(userId: number, pathname: string, search = '', hash = ''): void {
  if (pathname === '/' || pathname === '' || pathname === '/login') return;
  try { sessionStorage.setItem(KEY, JSON.stringify({ userId, path: pathname + search + hash })); } catch { /* storage unavailable */ }
}

function navigationType(): string | undefined {
  try {
    return (performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming | undefined)?.type;
  } catch {
    return undefined;
  }
}

/** The page to reopen after a reload that landed on "/", or null (not a reload, nothing saved, someone else's, or not allowed for this user). */
export function pathToRestoreAfterReload(
  userId: number, role: Role, caps: ServerUserCapabilities, navType: string | undefined = navigationType(),
): string | null {
  if (consumed) return null;
  consumed = true;
  if (navType !== 'reload') return null;
  try {
    const raw = sessionStorage.getItem(KEY);
    if (!raw) return null;
    const saved = JSON.parse(raw) as { userId?: number; path?: string };
    if (saved.userId !== userId || !saved.path || !saved.path.startsWith('/')) return null;
    const pathname = saved.path.split(/[?#]/)[0];
    const allowed = getNavPaths(role, caps).includes(navPathFor(pathname)) || EXTRA_ALLOWED.includes(pathname);
    return allowed ? saved.path : null;
  } catch {
    return null;
  }
}
