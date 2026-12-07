import { describe, expect, it, vi } from 'vitest';
import {
  SESSION_REFRESH_MIN_INTERVAL_MS, createThrottledRefresher, isPocNotificationType, sameSessionUser,
} from './sessionRefresh';

/** A fake clock and timer so "60 seconds" costs nothing: advance() moves time and fires due timers. */
function fakeTime() {
  let t = 1_000_000;
  const timers: { at: number; fn: () => void; id: number }[] = [];
  let nextId = 1;
  return {
    now: () => t,
    setTimer: (fn: () => void, ms: number) => { const id = nextId++; timers.push({ at: t + ms, fn, id }); return id as unknown as ReturnType<typeof setTimeout>; },
    clearTimer: (id: ReturnType<typeof setTimeout>) => { const i = timers.findIndex(x => x.id === (id as unknown as number)); if (i >= 0) timers.splice(i, 1); },
    advance(ms: number) {
      t += ms;
      for (const due of timers.filter(x => x.at <= t).sort((a, b) => a.at - b.at)) {
        timers.splice(timers.indexOf(due), 1);
        due.fn();
      }
    },
    pending: () => timers.length,
  };
}

const flush = () => new Promise(resolve => setTimeout(resolve, 0));

describe('createThrottledRefresher: at most once per minute, quiet and best effort', () => {
  it('the minimum interval is 60 seconds', () => {
    expect(SESSION_REFRESH_MIN_INTERVAL_MS).toBe(60_000);
  });

  it('runs at once the first time', async () => {
    const time = fakeTime();
    const run = vi.fn().mockResolvedValue(undefined);
    createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer).trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(1);
  });

  it('a trigger inside the minute does not run now but once, when the minute is up — however many arrive', async () => {
    const time = fakeTime();
    const run = vi.fn().mockResolvedValue(undefined);
    const r = createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer);
    r.trigger();
    await flush();

    time.advance(10_000);
    r.trigger(); r.trigger(); r.trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(1);
    expect(time.pending()).toBe(1);                       // exactly one trailing run is waiting

    time.advance(50_000);
    await flush();
    expect(run).toHaveBeenCalledTimes(2);
    expect(time.pending()).toBe(0);
  });

  it('after a quiet minute the next trigger runs immediately again', async () => {
    const time = fakeTime();
    const run = vi.fn().mockResolvedValue(undefined);
    const r = createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer);
    r.trigger();
    await flush();
    time.advance(61_000);
    r.trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(2);
  });

  it('never starts a second refresh while one is still running', async () => {
    const time = fakeTime();
    let finish: () => void = () => {};
    const run = vi.fn(() => new Promise<void>(resolve => { finish = resolve; }));
    const r = createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer);
    r.trigger();
    await flush();
    time.advance(120_000);
    r.trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(1);
    finish();
    await flush();
    r.trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(2);
  });

  it('a failed refresh is swallowed and does not stop later ones', async () => {
    const time = fakeTime();
    const run = vi.fn().mockRejectedValueOnce(new Error('network down')).mockResolvedValue(undefined);
    const r = createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer);
    r.trigger();
    await flush();
    time.advance(61_000);
    r.trigger();
    await flush();
    expect(run).toHaveBeenCalledTimes(2);
  });

  it('cancel drops the waiting trailing refresh', async () => {
    const time = fakeTime();
    const run = vi.fn().mockResolvedValue(undefined);
    const r = createThrottledRefresher(run, 60_000, time.now, time.setTimer, time.clearTimer);
    r.trigger();
    await flush();
    time.advance(5_000);
    r.trigger();
    r.cancel();
    time.advance(60_000);
    await flush();
    expect(run).toHaveBeenCalledTimes(1);
  });
});

describe('isPocNotificationType', () => {
  it('is every STATUS_REPORT_POC_* type and nothing else', () => {
    for (const t of ['STATUS_REPORT_POC_ASSIGNED', 'STATUS_REPORT_POC_REMOVED', 'STATUS_REPORT_POC_AUTO_CLEARED', 'STATUS_REPORT_POC_NUDGE']) {
      expect(isPocNotificationType(t), t).toBe(true);
    }
    for (const t of ['PROJECT_PM_ASSIGNED', 'EOD_APPROVED', 'STATUS_REPORT', 'POC_ASSIGNED']) {
      expect(isPocNotificationType(t), t).toBe(false);
    }
  });
});

describe('sameSessionUser', () => {
  const base = { id: 1, name: 'Asha', role: 'employee', mustChangePassword: false, capabilities: { pocProjectIds: [3], statusReportMenuVisible: true } };
  it('is true when nothing relevant differs, so the user object is kept and nothing re-renders', () => {
    expect(sameSessionUser(base, { ...base, capabilities: { pocProjectIds: [3], statusReportMenuVisible: true } })).toBe(true);
  });
  it('is false when the POC projects, the menu flag, the role or the name change', () => {
    expect(sameSessionUser(base, { ...base, capabilities: { pocProjectIds: [], statusReportMenuVisible: false } })).toBe(false);
    expect(sameSessionUser(base, { ...base, role: 'pm' })).toBe(false);
    expect(sameSessionUser(base, { ...base, name: 'Asha R' })).toBe(false);
    expect(sameSessionUser(base, { ...base, mustChangePassword: true })).toBe(false);
  });
});
