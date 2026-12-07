import { useEffect, useMemo, useRef } from 'react';
import { useQuery } from '@tanstack/react-query';
import { fetchNotifications, fetchUnreadCount } from '../api/notifications';
import { useAuth } from '../lib/auth';
import { createThrottledRefresher, isPocNotificationType } from '../lib/sessionRefresh';

/**
 * Renders nothing. Re-reads /api/auth/me (quietly, at most once a minute) when the window regains focus and when a Status Report
 * POC notice arrives, so a person who just lost (or gained) the POC role sees the effect without reloading. Best effort: the
 * server's 403 is the authority, and a failed refresh is ignored.
 */
export function SessionRefresher() {
  const { refreshSession } = useAuth();
  const refresher = useMemo(() => createThrottledRefresher(refreshSession), [refreshSession]);

  // window focus / tab becomes visible
  useEffect(() => {
    const onFocus = () => refresher.trigger();
    const onVisible = () => { if (document.visibilityState === 'visible') refresher.trigger(); };
    window.addEventListener('focus', onFocus);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      window.removeEventListener('focus', onFocus);
      document.removeEventListener('visibilitychange', onVisible);
      refresher.cancel();
    };
  }, [refresher]);

  // a Status Report POC notice arrives: the unread count (already polled every 15s, same cache entry as the bell) goes up, so
  // look at the newest few notices once and refresh if one of them is a STATUS_REPORT_POC_* notice
  const { data: unread } = useQuery({
    queryKey: ['notifications', 'unread-count'],
    queryFn: fetchUnreadCount,
    refetchInterval: 15_000,
    staleTime: 0,
  });
  const previous = useRef<number | undefined>(undefined);
  useEffect(() => {
    if (unread === undefined) return;
    const before = previous.current;
    previous.current = unread;
    if (before === undefined || unread <= before) return;   // first reading, or nothing new
    let cancelled = false;
    fetchNotifications(0, Math.min(unread - before + 2, 10))
      .then(page => {
        if (!cancelled && page.content.some(n => !n.read && isPocNotificationType(n.type))) refresher.trigger();
      })
      .catch(() => { /* best effort */ });
    return () => { cancelled = true; };
  }, [unread, refresher]);

  return null;
}
