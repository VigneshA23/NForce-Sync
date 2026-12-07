/**
 * Keeping the signed-in session's capabilities current without a reload (Status Report POC): when someone stops being a project's
 * POC the server drops it from /api/auth/me on the next read, so the client re-reads /me when the window regains focus and when a
 * Status Report POC notice arrives. Best effort only — the server's 403 stays the authority — and deliberately quiet: no loading
 * flag, no route reset, and the user object is replaced only if something in it actually changed.
 */

/** At most one refresh per this long, whatever triggered it. */
export const SESSION_REFRESH_MIN_INTERVAL_MS = 60_000;

/** The notice types that mean "your Status Report POC situation just changed": STATUS_REPORT_POC_*. */
export function isPocNotificationType(type: string): boolean {
  return type.startsWith('STATUS_REPORT_POC_');
}

export interface ThrottledRefresher {
  /** Ask for a refresh. Runs now if the last one was at least the minimum interval ago, else once when that interval has passed. */
  trigger(): void;
  /** Drop a refresh that is waiting for its interval to pass. */
  cancel(): void;
}

type Timer = ReturnType<typeof setTimeout>;

export function createThrottledRefresher(
  run: () => Promise<unknown>,
  minIntervalMs: number = SESSION_REFRESH_MIN_INTERVAL_MS,
  now: () => number = Date.now,
  setTimer: (fn: () => void, ms: number) => Timer = setTimeout,
  clearTimer: (t: Timer) => void = clearTimeout,
): ThrottledRefresher {
  let lastStartedAt = Number.NEGATIVE_INFINITY;
  let running = false;
  let waiting: Timer | null = null;

  function start() {
    running = true;
    lastStartedAt = now();
    Promise.resolve()
      .then(run)
      .catch(() => { /* best effort: a failed refresh is simply not applied */ })
      .finally(() => { running = false; });
  }

  return {
    trigger() {
      if (running) return;
      const elapsed = now() - lastStartedAt;
      if (elapsed >= minIntervalMs) {
        start();
      } else if (waiting === null) {
        waiting = setTimer(() => { waiting = null; if (!running) start(); }, minIntervalMs - elapsed);
      }
    },
    cancel() {
      if (waiting !== null) {
        clearTimer(waiting);
        waiting = null;
      }
    },
  };
}

/** True when two session users would render the same: nothing visible or permission-relevant differs. */
export function sameSessionUser(
  a: { id: number; name: string; role: string; mustChangePassword: boolean; capabilities: unknown },
  b: { id: number; name: string; role: string; mustChangePassword: boolean; capabilities: unknown },
): boolean {
  return a.id === b.id && a.name === b.name && a.role === b.role && a.mustChangePassword === b.mustChangePassword
    && JSON.stringify(a.capabilities) === JSON.stringify(b.capabilities);
}
