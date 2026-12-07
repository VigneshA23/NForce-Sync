import { NOTIFICATION_CATEGORIES, type NotificationCategoryKey } from '../lib/notificationCategories';
import { tabBarStyle, tabCountStyle, tabStyle } from '../lib/uiStyles';

/**
 * "All" plus one tab per notification category, each with its unread count. Shared by the bell panel
 * and the Notifications page so both segregate notifications the same way. `value` undefined = All.
 */
export function NotificationCategoryTabs({
  value, onChange, unreadByCategory, totalUnread, compact = false,
}: {
  value: NotificationCategoryKey | undefined;
  onChange: (next: NotificationCategoryKey | undefined) => void;
  unreadByCategory: Record<string, number>;
  totalUnread: number;
  /** Tighter padding for the dropdown panel. */
  compact?: boolean;
}) {
  const tabs: { key: NotificationCategoryKey | undefined; label: string; count: number }[] = [
    { key: undefined, label: 'All', count: totalUnread },
    ...NOTIFICATION_CATEGORIES.map((c) => ({ key: c.key, label: c.label, count: unreadByCategory[c.key] ?? 0 })),
  ];
  return (
    <div role="tablist" aria-label="Notification categories" style={tabBarStyle}>
      {tabs.map((t) => {
        const active = t.key === value;
        return (
          <button
            key={t.key ?? 'ALL'}
            type="button"
            role="tab"
            aria-selected={active}
            className="nf-tab"
            onClick={() => onChange(t.key)}
            style={compact ? { ...tabStyle(active), padding: '7px 10px', fontSize: 12 } : tabStyle(active)}
          >
            {t.label}
            {t.count > 0 && <span style={tabCountStyle(active)} aria-label={`${t.count} unread`}>{t.count}</span>}
          </button>
        );
      })}
    </div>
  );
}
