import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Bell, CheckCheck, Loader2 } from 'lucide-react';
import {
  fetchNotifications, markAllRead, markNotificationRead,
  useUnreadByCategory, useUnreadNotificationsCount,
  type NotificationDto, type NotificationFilters,
} from '../api/notifications';
import { useAuth } from '../lib/auth';
import { formatDate } from '../lib/date';
import { markReadOnOpen, resolveRelatedPageHref } from '../lib/notificationLinks';
import { categoryLabel, categoryOf, type NotificationCategoryKey } from '../lib/notificationCategories';
import { NotificationCategoryTabs } from './NotificationCategoryTabs';
import { chipStyle } from '../lib/uiStyles';

const PANEL_SIZE = 10;

/** "Just now" / "5m ago" / "3h ago" / a date — compact, for the narrow panel rows. */
function ago(iso: string): string {
  const d = new Date(iso);
  const mins = Math.floor((Date.now() - d.getTime()) / 60000);
  if (mins < 1) return 'Just now';
  if (mins < 60) return `${mins}m ago`;
  if (mins < 24 * 60) return `${Math.floor(mins / 60)}h ago`;
  return formatDate(d);
}

/**
 * The topbar bell. Opens a panel of recent notifications segregated by category (EOD status, Project
 * status, Approvals, ...) with an All / Unread filter; the chosen filters are asked of the server, so
 * each tab shows that category's real latest items, not a slice of one mixed page. "View all" opens
 * the full Notifications page on the same filters.
 */
export function NotificationBell() {
  const [open, setOpen] = useState(false);
  const [category, setCategory] = useState<NotificationCategoryKey | undefined>(undefined);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const wrapRef = useRef<HTMLDivElement>(null);
  const navigate = useNavigate();
  const location = useLocation();
  const qc = useQueryClient();
  const { user } = useAuth();

  const badge = useUnreadNotificationsCount();
  const unreadByCategory = useUnreadByCategory();

  const filters: NotificationFilters = { category, status: unreadOnly ? 'unread' : 'all' };
  const { data, isLoading, error } = useQuery({
    queryKey: ['notifications', 'list', 'panel', filters],
    queryFn: () => fetchNotifications(0, PANEL_SIZE, filters),
    enabled: open,
    staleTime: 0,
    refetchInterval: open ? 15_000 : false,
    placeholderData: (prev) => prev,
  });

  const markRead = useMutation({
    mutationFn: markNotificationRead,
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['notifications'] }); },
  });
  const markAll = useMutation({
    mutationFn: markAllRead,
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['notifications'] }); },
  });

  // Close on route change, Escape and outside click — same pattern as the profile menu.
  useEffect(() => { setOpen(false); }, [location.pathname]);
  useEffect(() => {
    if (!open) return;
    function onKey(e: KeyboardEvent) { if (e.key === 'Escape') setOpen(false); }
    function onMouse(e: MouseEvent) {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) setOpen(false);
    }
    document.addEventListener('keydown', onKey);
    document.addEventListener('mousedown', onMouse);
    return () => {
      document.removeEventListener('keydown', onKey);
      document.removeEventListener('mousedown', onMouse);
    };
  }, [open]);

  function openItem(n: NotificationDto) {
    markReadOnOpen(n, (id) => markRead.mutate(id));
    setOpen(false);
    const href = resolveRelatedPageHref(user?.role, n, user?.capabilities);
    navigate(href ?? '/notifications');
  }

  const viewAllParams = new URLSearchParams();
  if (category) viewAllParams.set('category', category);
  if (unreadOnly) viewAllParams.set('status', 'unread');
  const viewAllHref = '/notifications' + (viewAllParams.size > 0 ? `?${viewAllParams.toString()}` : '');

  const items = data?.content ?? [];

  return (
    <div ref={wrapRef} style={{ position: 'relative' }}>
      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        aria-label={badge > 0 ? `Notifications, ${badge} unread` : 'Notifications'}
        aria-haspopup="dialog"
        aria-expanded={open}
        className="nf-topbar-item"
        style={{
          position: 'relative', display: 'flex', alignItems: 'center', justifyContent: 'center',
          padding: 7, borderRadius: 6, border: 'none', background: 'transparent', cursor: 'pointer',
          color: 'inherit',
        }}
      >
        <Bell size={22} aria-hidden="true" />
        {badge > 0 && (
          <span
            aria-hidden="true"
            style={{
              position: 'absolute', top: 3, right: 3, minWidth: 16, height: 16,
              background: 'var(--brand-bright)', borderRadius: 8, fontSize: 9, fontWeight: 700, color: '#fff',
              display: 'flex', alignItems: 'center', justifyContent: 'center', padding: '0 3px',
              fontVariantNumeric: 'tabular-nums', border: '1.5px solid #0E0F12',
            }}
          >
            {badge}
          </span>
        )}
      </button>

      {open && (
        <div
          role="dialog"
          aria-label="Notifications"
          className="nf-r-popover"
          style={{
            position: 'absolute', top: 'calc(100% + 8px)', right: 0,
            width: 440, maxWidth: 'calc(100vw - 16px)',
            background: 'var(--raised)', border: '1px solid var(--line)', borderRadius: 10,
            boxShadow: '0 8px 24px rgba(0,0,0,.28)', zIndex: 100, overflow: 'hidden',
            display: 'flex', flexDirection: 'column',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '10px 12px 0' }}>
            <span style={{ fontSize: 14, fontWeight: 700, color: 'var(--txt)', flex: 1 }}>Notifications</span>
            <button
              type="button"
              className="nf-chip"
              aria-pressed={unreadOnly}
              onClick={() => setUnreadOnly((u) => !u)}
              style={chipStyle(unreadOnly)}
            >
              Unread only
            </button>
            {badge > 0 && (
              <button
                type="button"
                onClick={() => markAll.mutate()}
                disabled={markAll.isPending}
                title="Mark all read"
                aria-label="Mark all read"
                style={{ ...chipStyle(false), gap: 4 }}
              >
                {markAll.isPending ? <Loader2 size={12} style={{ animation: 'spin 1s linear infinite' }} /> : <CheckCheck size={13} />}
                Mark all read
              </button>
            )}
          </div>

          <div style={{ padding: '6px 4px 0' }}>
            <NotificationCategoryTabs
              compact
              value={category}
              onChange={setCategory}
              unreadByCategory={unreadByCategory}
              totalUnread={badge}
            />
          </div>

          <div style={{ maxHeight: 380, overflowY: 'auto' }}>
            {isLoading ? (
              <div style={{ padding: 20, fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</div>
            ) : error ? (
              <div style={{ padding: 20, fontSize: 12.5, color: 'var(--risk)' }}>Could not load notifications.</div>
            ) : items.length === 0 ? (
              <div style={{ padding: 20, fontSize: 12.5, color: 'var(--txt-dim)' }}>
                {category || unreadOnly ? 'Nothing matches this filter.' : "You're all caught up."}
              </div>
            ) : (
              items.map((n) => (
                <button
                  key={n.id}
                  type="button"
                  onClick={() => openItem(n)}
                  className="nf-notif-row"
                  style={{
                    display: 'block', width: '100%', textAlign: 'left', cursor: 'pointer',
                    padding: '10px 12px 10px 11px', border: 'none',
                    borderBottom: '1px solid var(--line)',
                    borderLeft: n.read ? '3px solid transparent' : '3px solid var(--brand-bright)',
                    background: n.read ? 'transparent' : 'color-mix(in srgb, var(--brand-bright) 5%, transparent)',
                    color: 'inherit', fontFamily: 'inherit',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'baseline', gap: 8 }}>
                    <span style={{
                      flex: 1, minWidth: 0, fontSize: 12.5, fontWeight: n.read ? 500 : 650,
                      color: n.read ? 'var(--txt-mut)' : 'var(--txt)',
                      overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
                    }}>{n.title}</span>
                    <span style={{ fontSize: 10, color: 'var(--txt-dim)', flexShrink: 0 }}>{ago(n.createdAt)}</span>
                  </div>
                  {n.message && (
                    <div style={{
                      fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 2,
                      overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
                    }}>{n.message}</div>
                  )}
                  <div style={{ fontSize: 10.5, color: 'var(--txt-dim)', marginTop: 4 }}>
                    {categoryLabel(categoryOf(n))}
                  </div>
                </button>
              ))
            )}
          </div>

          <Link
            to={viewAllHref}
            onClick={() => setOpen(false)}
            style={{
              display: 'block', textAlign: 'center', padding: '10px 12px', fontSize: 12.5, fontWeight: 600,
              color: 'var(--brand-bright)', textDecoration: 'none', borderTop: '1px solid var(--line)',
            }}
          >
            View all notifications
          </Link>
        </div>
      )}
    </div>
  );
}
