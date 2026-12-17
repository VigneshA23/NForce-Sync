import { useEffect, useMemo, useRef, useState } from 'react';
import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router-dom';
import {
  Bell, CheckCheck, Loader2, AlertCircle, Check,
  UserPlus, KeyRound, ClipboardCheck, XCircle, RefreshCcw, Info, Clock,
  AlertTriangle, FolderKanban, CalendarDays, MessageSquare, Users, Megaphone,
  Search, Inbox, ArrowUpRight, MessageCircleQuestion, FileText, TrendingUp, X,
} from 'lucide-react';
import { useAuth } from '../lib/auth';
import {
  fetchNotifications,
  markNotificationRead,
  markAllRead,
  useUnreadNotificationsCount,
  useUnreadByCategory,
  type NotificationDto,
  type NotificationFilters,
} from '../api/notifications';
import { NotificationCategoryTabs } from '../components/NotificationCategoryTabs';
import {
  categoryLabel, categoryOf, isNotificationCategoryKey, type NotificationCategoryKey,
} from '../lib/notificationCategories';
import { formatDate, formatDateTime, formatTime12h, toLocalISODate, todayISO, yesterdayISO } from '../lib/date';
import { resolveNotificationPriority, type NotificationPriority } from '../lib/notificationPriority';
import { markReadOnOpen, resolveRelatedPageHref } from '../lib/notificationLinks';
import { GlobalLoader } from '../components/GlobalLoader';
import { EmptyState } from '../components/EmptyState';
import { PageHeader } from '../components/PageHeader';
import { btnPrimary, btnSecondary, fieldStyle, selectStyle, statusPillStyle } from '../lib/uiStyles';

// ── Notification metadata ───────────────────────────────────────────────────
// Category/generated-by are derived client-side from `type` — the backend
// only sends type/title/message/link/read/createdAt, so this is a
// display-layer classification, not fabricated per-notification data. Colors
// reference CSS var *values* for the icon glyph; bg is a matching tint —
// semantic role indicators, correct in both themes.
//
// Priority is NOT part of this map — it's computed per-notification by
// `resolveNotificationPriority()` (see ../lib/notificationPriority.ts), which
// applies the actual business-impact rules instead of a flat hardcoded value.

type Priority = NotificationPriority;

interface NotificationMeta {
  icon: React.ReactNode;
  color: string;
  bg: string;
  category: string;
  generatedBy: string;
}

const NOTIFICATION_META: Record<string, NotificationMeta> = {
  ACCOUNT_CREATED: {
    icon: <UserPlus size={15} />, color: 'var(--ok)', bg: 'rgba(47,182,124,.12)',
    category: 'Account', generatedBy: 'System',
  },
  PASSWORD_RESET: {
    icon: <KeyRound size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)',
    category: 'Account', generatedBy: 'System',
  },
  EOD_APPROVED: {
    icon: <ClipboardCheck size={15} />, color: 'var(--ok)', bg: 'rgba(47,182,124,.12)',
    category: 'EOD', generatedBy: 'Approval Workflow',
  },
  EOD_REJECTED: {
    icon: <XCircle size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)',
    category: 'EOD', generatedBy: 'Approval Workflow',
  },
  EOD_CHANGES_REQUESTED: {
    icon: <RefreshCcw size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)',
    category: 'EOD', generatedBy: 'Approval Workflow',
  },
  EOD_SUBMITTED: {
    icon: <ClipboardCheck size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'EOD', generatedBy: 'EOD Workflow',
  },
  // Not emitted by the backend yet — kept ready so the icon/category system
  // needs no frontend changes the day these types start arriving.
  EOD_REMINDER: {
    icon: <Clock size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)',
    category: 'Reminder', generatedBy: 'EOD Reminder Service',
  },
  PENDING_CORRECTION: {
    icon: <AlertTriangle size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)',
    category: 'EOD', generatedBy: 'Approval Workflow',
  },
  PROJECT_ASSIGNMENT: {
    icon: <FolderKanban size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'Project', generatedBy: 'Delivery Management',
  },
  LEAVE_APPROVED: {
    icon: <CalendarDays size={15} />, color: 'var(--ok)', bg: 'rgba(47,182,124,.12)',
    category: 'Leave', generatedBy: 'Leave Management',
  },
  LEAVE_REJECTED: {
    icon: <CalendarDays size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)',
    category: 'Leave', generatedBy: 'Leave Management',
  },
  HOLIDAY_ANNOUNCEMENT: {
    icon: <Megaphone size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'System', generatedBy: 'HR',
  },
  MANAGER_COMMENT: {
    icon: <MessageSquare size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'Manager', generatedBy: 'Team Lead',
  },
  BLOCKER_REPLY: {
    icon: <MessageSquare size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)',
    category: 'Blocker', generatedBy: 'Blocker Thread',
  },
  // EOD Clarification — emitted by EodClarificationService. The link is chosen server-side per
  // recipient (employee: /eod/history, reviewer: /team/eod-inbox, PM: /projects/eod-inbox).
  EOD_CLARIFICATION_REQUESTED: {
    icon: <MessageCircleQuestion size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)',
    category: 'Clarification', generatedBy: 'Reviewer',
  },
  EOD_CLARIFICATION_REPLY: {
    icon: <MessageSquare size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'Clarification', generatedBy: 'Clarification Thread',
  },
  EOD_CLARIFICATION_RESOLVED: {
    icon: <ClipboardCheck size={15} />, color: 'var(--ok)', bg: 'rgba(47,182,124,.12)',
    category: 'Clarification', generatedBy: 'Reviewer',
  },
  RESOURCE_ALLOCATION: {
    icon: <Users size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)',
    category: 'Project', generatedBy: 'Delivery Management',
  },
  SYSTEM_ANNOUNCEMENT: {
    icon: <Megaphone size={15} />, color: 'var(--txt-dim)', bg: 'var(--raised2)',
    category: 'System', generatedBy: 'System',
  },
};

function defaultMeta(): NotificationMeta {
  return {
    icon: <Info size={15} />, color: 'var(--txt-dim)', bg: 'var(--raised2)',
    category: 'General', generatedBy: 'System',
  };
}

// Status report / project notices (previously rendered as "General" with a generic icon). The
// `category` here is overwritten by resolveMeta() with the shared category label.
const STATUS_REPORT_META: Record<string, Omit<NotificationMeta, 'category'>> = {
  STATUS_REPORT_SUBMITTED: { icon: <FileText size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Status Report' },
  STATUS_REPORT_RESUBMITTED: { icon: <RefreshCcw size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Status Report' },
  STATUS_REPORT_APPROVED: { icon: <ClipboardCheck size={15} />, color: 'var(--ok)', bg: 'rgba(47,182,124,.12)', generatedBy: 'Status Report' },
  STATUS_REPORT_SENT_BACK: { icon: <XCircle size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)', generatedBy: 'Status Report' },
  STATUS_REPORT_ESCALATED: { icon: <TrendingUp size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'Escalation' },
  STATUS_REPORT_NO_PM: { icon: <AlertTriangle size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'Status Report' },
  STATUS_REPORT_WEEKLY_DUE: { icon: <Clock size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'Status Report Reminder' },
  STATUS_REPORT_WEEKLY_LAST_CALL: { icon: <Clock size={15} />, color: 'var(--risk)', bg: 'rgba(228,55,61,.12)', generatedBy: 'Status Report Reminder' },
  STATUS_REPORT_DAILY_MISSING: { icon: <Clock size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'Status Report Reminder' },
  STATUS_REPORT_POC_NUDGE: { icon: <Users size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'Admin' },
  STATUS_REPORT_POC_ASSIGNED: { icon: <Users size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
  STATUS_REPORT_POC_REMOVED: { icon: <Users size={15} />, color: 'var(--txt-dim)', bg: 'var(--raised2)', generatedBy: 'Project' },
  STATUS_REPORT_POC_CHANGED: { icon: <Users size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
  STATUS_REPORT_POC_AUTO_CLEARED: { icon: <Users size={15} />, color: 'var(--warn)', bg: 'rgba(224,169,59,.12)', generatedBy: 'System' },
  PROJECT_PM_ASSIGNED: { icon: <FolderKanban size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
  PROJECT_PM_REMOVED: { icon: <FolderKanban size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
  PROJECT_LEAD_ASSIGNED: { icon: <FolderKanban size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
  PROJECT_LEAD_REMOVED: { icon: <FolderKanban size={15} />, color: 'var(--info)', bg: 'rgba(76,141,214,.12)', generatedBy: 'Project' },
};

/** Icon/colour per type, with the category pill taken from the shared category map so it always matches the tabs. */
function resolveMeta(n: NotificationDto): NotificationMeta {
  const base = NOTIFICATION_META[n.type] ?? (STATUS_REPORT_META[n.type]
    ? { ...STATUS_REPORT_META[n.type], category: '' }
    : defaultMeta());
  return { ...base, category: categoryLabel(categoryOf(n)) };
}

const PRIORITY_META: Record<Priority, { color: string; bg: string }> = {
  High:   { color: 'var(--risk)',   bg: 'rgba(228,55,61,.12)' },
  Medium: { color: 'var(--warn)',   bg: 'rgba(224,169,59,.12)' },
  Low:    { color: 'var(--txt-dim)', bg: 'var(--raised2)' },
};

function timeAgo(iso: string): string {
  const d = new Date(iso);
  const diff = Date.now() - d.getTime();
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return 'Just now';
  if (mins < 60) return `${mins}m ago`;

  const dateISO = toLocalISODate(d);
  if (dateISO === todayISO()) {
    const hrs = Math.floor(mins / 60);
    return `${hrs}h ago`;
  }
  const time = formatTime12h(`${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`);
  if (dateISO === yesterdayISO()) return `Yesterday, ${time}`;
  return `${formatDate(d)}, ${time}`;
}

/** Groups notifications into Today / Yesterday / Earlier buckets, preserving
 *  the incoming order within each bucket. */
function groupByDate(list: NotificationDto[]): { label: string; items: NotificationDto[] }[] {
  const buckets = new Map<string, NotificationDto[]>();
  for (const n of list) {
    const dateISO = toLocalISODate(new Date(n.createdAt));
    const label = dateISO === todayISO() ? 'Today' : dateISO === yesterdayISO() ? 'Yesterday' : 'Earlier';
    if (!buckets.has(label)) buckets.set(label, []);
    buckets.get(label)!.push(n);
  }
  return ['Today', 'Yesterday', 'Earlier']
    .filter((label) => buckets.has(label))
    .map((label) => ({ label, items: buckets.get(label)! }));
}

/** True at/above `breakpoint`px — used to switch between the master-detail
 *  layout (desktop/tablet) and the single-column list (mobile), matching the
 *  same 900px threshold the shell already uses to collapse its own sidebar. */
function useIsWide(breakpoint = 900): boolean {
  const [isWide, setIsWide] = useState(() => window.matchMedia(`(min-width: ${breakpoint}px)`).matches);
  useEffect(() => {
    const mq = window.matchMedia(`(min-width: ${breakpoint}px)`);
    const handler = () => setIsWide(mq.matches);
    handler();
    mq.addEventListener('change', handler);
    return () => mq.removeEventListener('change', handler);
  }, [breakpoint]);
  return isWide;
}

// ── Small pieces ────────────────────────────────────────────────────────────

function Pill({ color, bg, children }: { color: string; bg: string; children: React.ReactNode }) {
  return (
    <span style={{ ...statusPillStyle(color), background: bg, flexShrink: 0 }}>
      {children}
    </span>
  );
}

function DateGroupHeader({ label }: { label: string }) {
  return (
    <div style={{
      position: 'sticky', top: 0, zIndex: 2,
      padding: '9px 4px 7px',
      fontSize: 10.5, fontWeight: 700, letterSpacing: '0.08em', textTransform: 'uppercase',
      color: 'var(--txt-dim)', background: 'var(--shell)',
    }}>
      {label}
    </div>
  );
}

// ── Compact list row (master pane) ──────────────────────────────────────────

function NotificationListItem({
  n, selected, onSelect, onMarkRead, navigable,
}: {
  n: NotificationDto;
  selected: boolean;
  onSelect: (n: NotificationDto) => void;
  onMarkRead: (id: number) => void;
  navigable: boolean;
}) {
  const meta = resolveMeta(n);
  const priorityValue = resolveNotificationPriority(n);
  const priority = PRIORITY_META[priorityValue];

  function handleMarkRead(e: React.MouseEvent) {
    e.preventDefault();
    e.stopPropagation();
    if (!n.read) onMarkRead(n.id);
  }

  const row = (
    <div
      className="nf-notif-row"
      role="button"
      tabIndex={0}
      aria-current={selected ? 'true' : undefined}
      onClick={() => onSelect(n)}
      onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onSelect(n); } }}
      style={{
        position: 'relative',
        display: 'flex', alignItems: 'flex-start', gap: 10,
        padding: '10px 30px 10px 11px',
        marginBottom: 4,
        borderRadius: 8,
        border: '1px solid ' + (selected ? 'var(--line2)' : 'transparent'),
        borderLeft: n.read ? (selected ? '1px solid var(--line2)' : '3px solid transparent') : '3px solid var(--brand-bright)',
        background: selected ? 'var(--raised2)' : n.read ? 'transparent' : 'color-mix(in srgb, var(--brand-bright) 5%, transparent)',
        cursor: 'pointer',
        transition: 'background 120ms ease, border-color 120ms ease',
      }}
    >
      <div style={{
        width: 30, height: 30, borderRadius: 8, background: meta.bg, color: meta.color,
        display: 'flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0,
      }}>
        {meta.icon}
      </div>

      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ display: 'flex', alignItems: 'baseline', gap: 6 }}>
          <span style={{
            fontSize: 12.5, fontWeight: n.read ? 500 : 650,
            color: n.read ? 'var(--txt-mut)' : 'var(--txt)',
            flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
          }}>
            {n.title}
          </span>
          <span style={{
            fontSize: 10, color: 'var(--txt-dim)', flexShrink: 0,
            fontVariantNumeric: 'tabular-nums',
          }}>
            {timeAgo(n.createdAt)}
          </span>
        </div>

        {n.message && (
          <div style={{
            fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 2,
            overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
          }}>
            {n.message}
          </div>
        )}

        <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginTop: 5 }}>
          <Pill color={meta.color} bg={meta.bg}>{meta.category}</Pill>
          <Pill color={priority.color} bg={priority.bg}>{priorityValue}</Pill>
          {!n.read && (
            <span aria-hidden="true" style={{ width: 6, height: 6, borderRadius: '50%', background: 'var(--brand-bright)' }} />
          )}
        </div>
      </div>

      {!n.read && (
        <button
          onClick={handleMarkRead}
          aria-label="Mark as read"
          title="Mark as read"
          className="nf-notif-mark-read"
          style={{
            position: 'absolute', top: 8, right: 8,
            width: 22, height: 22, borderRadius: 6,
            border: '1px solid var(--line)', background: 'var(--raised2)',
            color: 'var(--txt-mut)', display: 'flex', alignItems: 'center', justifyContent: 'center',
            cursor: 'pointer', padding: 0,
          }}
        >
          <Check size={11} />
        </button>
      )}
    </div>
  );

  if (navigable && n.link) {
    return <Link to={n.link} onClick={() => onSelect(n)} style={{ display: 'block', textDecoration: 'none' }}>{row}</Link>;
  }
  return row;
}

// ── Detail pane ──────────────────────────────────────────────────────────────

function NotificationDetailPane({ n, onMarkRead }: { n: NotificationDto | null; onMarkRead: (id: number) => void }) {
  // PM: notifications are informational only here — no "open related page" action, per
  // role-specific request — except the EOD Clarification types (see lib/notificationLinks.ts),
  // because an escalated PM must be able to reach the thread. Every other role keeps the link.
  const { user } = useAuth();

  if (!n) {
    return (
      <div style={{
        height: '100%', display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 24,
      }}>
        <EmptyState
          icon={Inbox}
          title="No notification selected"
          hint="Choose a notification from the list to view its full details here."
          style={{ width: '100%', maxWidth: 420 }}
        />
      </div>
    );
  }

  const meta = resolveMeta(n);
  const priorityValue = resolveNotificationPriority(n);
  const priority = PRIORITY_META[priorityValue];
  const relatedHref = resolveRelatedPageHref(user?.role, n, user?.capabilities);

  return (
    <div style={{ height: '100%', overflowY: 'auto', padding: '26px 30px' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 16, flexWrap: 'wrap' }}>
        <div style={{
          width: 42, height: 42, borderRadius: 10, background: meta.bg, color: meta.color,
          display: 'flex', alignItems: 'center', justifyContent: 'center', marginRight: 6,
        }}>
          {meta.icon}
        </div>
        <Pill color={meta.color} bg={meta.bg}>{meta.category}</Pill>
        <Pill color={priority.color} bg={priority.bg}>{priorityValue} priority</Pill>
        <Pill
          color={n.read ? 'var(--txt-dim)' : 'var(--brand-bright)'}
          bg={n.read ? 'var(--raised2)' : 'color-mix(in srgb, var(--brand-bright) 14%, transparent)'}
        >
          {n.read ? 'Read' : 'Unread'}
        </Pill>
      </div>

      <h2 style={{
        fontFamily: '"Inter", "Segoe UI", "Roboto", "Helvetica Neue", Arial, sans-serif',
        fontSize: 19, fontWeight: 700, color: 'var(--txt)',
        margin: '0 0 6px', lineHeight: 1.35, overflowWrap: 'break-word',
      }}>
        {n.title}
      </h2>

      <div style={{ fontSize: 12, color: 'var(--txt-dim)', marginBottom: 18 }}>
        via {meta.generatedBy} &middot; {formatDateTime(n.createdAt)}
      </div>

      <div style={{ height: 1, background: 'var(--line)', margin: '0 0 18px' }} />

      <p style={{
        fontSize: 13.5, color: 'var(--txt-mut)', lineHeight: 1.7,
        whiteSpace: 'pre-wrap', overflowWrap: 'break-word', margin: '0 0 24px',
      }}>
        {n.message || 'No additional details were provided for this notification.'}
      </p>

      {relatedHref && (
        <Link
          to={relatedHref}
          onClick={() => markReadOnOpen(n, onMarkRead)}
          className="nf-btn nf-btn--primary"
          style={{ ...btnPrimary, textDecoration: 'none' }}
        >
          Open related page <ArrowUpRight size={14} aria-hidden="true" />
        </Link>
      )}
    </div>
  );
}

// ── Page ───────────────────────────────────────────────────────────────────────

const PAGE_SIZE = 20;
type StatusFilter = 'all' | 'unread' | 'read';
type SortOrder = 'newest' | 'oldest';

// Compact toolbar select — the shared field frame at toolbar height.
const toolbarSelectStyle: React.CSSProperties = { ...selectStyle, width: 'auto', height: 34 };

export default function Notifications() {
  // PM: no "open related page" action anywhere on this page — see NotificationDetailPane's own
  // canNavigate for the detail-pane link; this one gates the list row's BLOCKER_REPLY shortcut
  // that otherwise skips the detail pane and navigates straight to the thread.
  const { user } = useAuth();
  const canNavigate = user?.role !== 'pm';

  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [search, setSearch] = useState('');
  // The filters live in the URL (?category=&status=&from=&to=) so a deep link — Global Search's
  // "Unread notifications" / "Read notifications" results, or the bell panel's "View all" — opens
  // the page already filtered, and a refresh keeps the selection. They are sent to the server, so
  // each one filters every page of results, not just the 20 rows on screen.
  const [searchParams, setSearchParams] = useSearchParams();
  const categoryParam = searchParams.get('category');
  const category: NotificationCategoryKey | undefined = isNotificationCategoryKey(categoryParam) ? categoryParam : undefined;
  const statusParam = searchParams.get('status');
  const statusFilter: StatusFilter = statusParam === 'unread' || statusParam === 'read' ? statusParam : 'all';
  const fromDate = searchParams.get('from') ?? '';
  const toDate = searchParams.get('to') ?? '';
  const filters = useMemo<NotificationFilters>(() => ({
    category,
    status: statusFilter,
    from: fromDate || undefined,
    to: toDate || undefined,
  }), [category, statusFilter, fromDate, toDate]);
  const hasFilters = !!category || statusFilter !== 'all' || !!fromDate || !!toDate;

  /** Changes one filter, starts the list again from the newest, and clears the open detail row. */
  function setFilter(key: 'category' | 'status' | 'from' | 'to', value: string | undefined) {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      if (value && value !== 'all') next.set(key, value); else next.delete(key);
      return next;
    }, { replace: true });
    setSelectedId(null);
  }
  function clearFilters() {
    setSearchParams(new URLSearchParams(), { replace: true });
    setSelectedId(null);
  }
  const [sortOrder, setSortOrder] = useState<SortOrder>('newest');
  const qc = useQueryClient();
  const isWide = useIsWide(900);

  // The list loads PAGE_SIZE at a time and asks for the next batch when the end of the list scrolls into view
  // (no page buttons); a refresh re-reads every batch already loaded.
  const { data, isLoading, error, fetchNextPage, hasNextPage, isFetchingNextPage } = useInfiniteQuery({
    queryKey: ['notifications', 'list', 'page', filters],
    queryFn: ({ pageParam }) => fetchNotifications(pageParam, PAGE_SIZE, filters),
    initialPageParam: 0,
    getNextPageParam: (last) => (last.number + 1 < last.totalPages ? last.number + 1 : undefined),
    // staleTime: 0 so arriving on this page (refetchOnMount) or tabbing back to it
    // (refetchOnWindowFocus) always hits the network — a cached page from before a TL
    // resolved/replied was why a new notification needed a hard page refresh to appear.
    staleTime: 0,
    refetchOnMount: 'always',
    // Polled on the same cadence as the unread count (useUnreadNotificationsCount) so a
    // new blocker-reply/resolve notification appears in the list without a manual refresh.
    refetchInterval: 15_000,
    placeholderData: (prev) => prev,
  });

  const unread = useUnreadNotificationsCount();
  const unreadByCategory = useUnreadByCategory();

  const markRead = useMutation({
    mutationFn: markNotificationRead,
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['notifications'] }); },
  });

  const markAll = useMutation({
    mutationFn: markAllRead,
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['notifications'] }); },
  });

  const notifications = useMemo(() => data?.pages.flatMap((p) => p.content) ?? [], [data]);
  const total         = data?.pages[0]?.totalElements ?? 0;

  // Load the next batch when the marker at the end of the list scrolls into view.
  const endRef = useRef<HTMLDivElement | null>(null);
  useEffect(() => {
    const el = endRef.current;
    if (!el || !hasNextPage || typeof IntersectionObserver === 'undefined') return;
    const io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting) && !isFetchingNextPage) void fetchNextPage();
    }, { rootMargin: '120px' });
    io.observe(el);
    return () => io.disconnect();
  }, [hasNextPage, isFetchingNextPage, fetchNextPage, notifications.length]);

  // Category, read status and date range are filtered by the server (see `filters`). Text search
  // and sort still refine only the page already fetched.
  const visible = useMemo(() => {
    let list = notifications;
    if (search.trim()) {
      const q = search.trim().toLowerCase();
      list = list.filter((n) => n.title.toLowerCase().includes(q) || (n.message ?? '').toLowerCase().includes(q));
    }
    if (sortOrder === 'oldest') list = [...list].reverse();
    return list;
  }, [notifications, search, sortOrder]);

  const groups = groupByDate(visible);
  const selected = notifications.find((n) => n.id === selectedId) ?? null;

  function handleSelect(n: NotificationDto) {
    if (!n.read) markRead.mutate(n.id);
    if (isWide) setSelectedId(n.id);
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column' }} className="nf-notif-page">

      {/* Title row */}
      <PageHeader
        icon={Bell}
        style={{ marginBottom: 14 }}
        title={
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
            Notifications
            {unread > 0 && (
              <span style={{
                padding: '2px 9px',
                background: 'color-mix(in srgb, var(--brand-bright) 15%, transparent)',
                border: '1px solid color-mix(in srgb, var(--brand-bright) 30%, transparent)',
                borderRadius: 10, fontSize: 12, fontWeight: 700,
                color: 'var(--brand-bright)',
                fontFamily: 'Inter, sans-serif',
                fontVariantNumeric: 'tabular-nums',
              }}>
                {unread} unread
              </span>
            )}
          </span>
        }
        subtitle={total > 0 ? `${total} total notification${total !== 1 ? 's' : ''}` : 'All caught up'}
        actions={<>
          {unread > 0 && (
            <button
              onClick={() => markAll.mutate()}
              disabled={markAll.isPending}
              className="nf-btn nf-btn--secondary"
              style={{ ...btnSecondary, flexShrink: 0 }}
            >
              {markAll.isPending
                ? <Loader2 size={12} style={{ animation: 'spin 1s linear infinite' }} />
                : <CheckCheck size={13} />}
              Mark all read
            </button>
          )}
        </>}
      />

      {/* Category tabs — EOD status, Project status, Approvals, ... with unread counts */}
      <div style={{ marginBottom: 12 }}>
        <NotificationCategoryTabs
          value={category}
          onChange={(c) => setFilter('category', c)}
          unreadByCategory={unreadByCategory}
          totalUnread={unread}
        />
      </div>

      {/* Toolbar: search, filter, sort */}
      <div style={{
        display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center', marginBottom: 14,
        padding: '10px 12px', background: 'var(--panel)',
        border: '1px solid var(--line)', borderRadius: 10,
      }}>
        <div style={{
          ...fieldStyle, display: 'flex', alignItems: 'center', gap: 6, flex: '1 1 200px', maxWidth: 320,
          height: 34, padding: '0 12px',
        }}>
          <Search size={13} style={{ color: 'var(--txt-dim)', flexShrink: 0 }} aria-hidden="true" />
          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Search notifications..."
            aria-label="Search notifications"
            style={{ flex: 1, minWidth: 0, background: 'transparent', border: 'none', outline: 'none', color: 'var(--txt)', fontSize: 12, fontFamily: 'Inter, sans-serif' }}
          />
        </div>

        <select
          value={statusFilter}
          onChange={(e) => setFilter('status', e.target.value)}
          aria-label="Filter by status"
          style={toolbarSelectStyle}
        >
          <option value="all">All notifications</option>
          <option value="unread">Unread only</option>
          <option value="read">Read only</option>
        </select>

        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
          From
          <input
            type="date"
            value={fromDate}
            max={toDate || undefined}
            onChange={(e) => setFilter('from', e.target.value)}
            aria-label="From date"
            style={{ ...fieldStyle, width: 'auto', height: 34 }}
          />
        </label>
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
          To
          <input
            type="date"
            value={toDate}
            min={fromDate || undefined}
            onChange={(e) => setFilter('to', e.target.value)}
            aria-label="To date"
            style={{ ...fieldStyle, width: 'auto', height: 34 }}
          />
        </label>

        {hasFilters && (
          <button
            type="button"
            onClick={clearFilters}
            className="nf-btn nf-btn--secondary"
            style={{ ...btnSecondary, flexShrink: 0 }}
          >
            <X size={12} /> Clear filters
          </button>
        )}

        <select
          value={sortOrder}
          onChange={(e) => setSortOrder(e.target.value as SortOrder)}
          aria-label="Sort order"
          style={toolbarSelectStyle}
        >
          <option value="newest">Newest first</option>
          <option value="oldest">Oldest first</option>
        </select>
      </div>

      {/* Master-detail body */}
      {isLoading ? (
        <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10 }}>
          <GlobalLoader fullScreen={false} compact label="Loading notifications..." />
        </div>
      ) : error ? (
        <div style={{
          display: 'flex', alignItems: 'center', gap: 8, padding: '28px 20px',
          background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10,
          color: 'var(--risk)', fontSize: 13,
        }}>
          <AlertCircle size={15} />
          Failed to load notifications. Please refresh.
        </div>
      ) : notifications.length === 0 ? (
        <div style={{
          padding: 16,
          background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10,
        }}>
          {hasFilters ? (
            <EmptyState
              icon={Search}
              title="No notifications match these filters"
              hint="Try another category or date range, or clear the filters."
            />
          ) : (
            <EmptyState
              icon={CheckCheck}
              tone="var(--ok)"
              title="You're all caught up"
              hint="EOD approvals, reminders, and account updates will show up here as they happen."
            />
          )}
        </div>
      ) : (
        <div className="nf-notif-body" style={{
          display: 'flex', border: '1px solid var(--line)', borderRadius: 10,
          background: 'var(--panel)', overflow: 'hidden', flex: 1, minHeight: 0,
        }}>
          {/* Master pane */}
          <div className="nf-notif-list-pane" style={{ overflowY: 'auto', padding: '8px 8px 8px 10px', minWidth: 0 }}>
            {groups.length === 0 ? (
              <div style={{ padding: '8px 2px' }}>
                <EmptyState icon={Search} title="No notifications match your search or filter." />
              </div>
            ) : (
              groups.map((group) => (
                <div key={group.label}>
                  <DateGroupHeader label={group.label} />
                  {group.items.map((n) => (
                    <NotificationListItem
                      key={n.id}
                      n={n}
                      selected={isWide && n.id === selectedId}
                      onSelect={handleSelect}
                      onMarkRead={(id) => markRead.mutate(id)}
                      // Blocker replies always navigate straight to the conversation's side
                      // panel on click, even on wide screens — the master/detail preview
                      // pane doesn't apply since the useful "detail" is the live thread,
                      // not a text summary. Except for PM (canNavigate), which never gets an
                      // "open related page" shortcut — it just selects, like every other type.
                      navigable={!isWide || (canNavigate && n.type === 'BLOCKER_REPLY')}
                    />
                  ))}
                </div>
              ))
            )}
            {hasNextPage && (
              <div ref={endRef} aria-hidden="true" style={{ display: 'flex', justifyContent: 'center', padding: '10px 0', minHeight: 24 }}>
                {isFetchingNextPage && <Loader2 size={14} style={{ animation: 'spin 1s linear infinite', color: 'var(--txt-dim)' }} />}
              </div>
            )}
          </div>

          {/* Detail pane — desktop/tablet only */}
          {isWide && (
            <div className="nf-notif-detail-pane" style={{ borderLeft: '1px solid var(--line)', minWidth: 0 }}>
              <NotificationDetailPane n={selected} onMarkRead={(id) => markRead.mutate(id)} />
            </div>
          )}
        </div>
      )}

      <style>{`
        @keyframes spin { to { transform: rotate(360deg); } }

        .nf-notif-row:hover { background: var(--raised2) !important; }
        .nf-notif-mark-read { opacity: 0; transition: opacity 120ms ease, border-color 120ms ease, color 120ms ease; }
        .nf-notif-row:hover .nf-notif-mark-read,
        .nf-notif-mark-read:focus-visible { opacity: 1; }
        .nf-notif-mark-read:hover { color: var(--txt); border-color: var(--brand-bright); }

        .nf-notif-list-pane { flex: 1 1 auto; }
        .nf-notif-detail-pane { flex: 1 1 auto; }

        /* Wide screens: fixed page height so only the list/detail panes scroll,
           not the whole page — this is the core ask (stop scrolling the page
           when there's unused horizontal space to use instead). */
        @media (min-width: 900px) {
          .nf-notif-page { height: calc(100dvh - 112px); }
          .nf-notif-body { flex: 1 1 auto; }
          .nf-notif-list-pane { flex: 0 0 380px; border-right: 1px solid var(--line); }
          .nf-notif-detail-pane { flex: 1 1 auto; }
        }
        @media (min-width: 1180px) {
          .nf-notif-list-pane { flex: 0 0 420px; }
        }
      `}</style>
    </div>
  );
}
