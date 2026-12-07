import { useQuery } from "@tanstack/react-query";
import { api as apiClient } from "./client";

export interface NotificationDto {
  id: number;
  type: string;
  title: string;
  message: string | null;
  link: string | null;
  read: boolean;
  createdAt: string;
  /** Related-record pointers; null on types without a related page and on rows created before they existed. */
  employeeId?: number | null;
  pieceId?: number | null;
  eodId?: number | null;
  /** yyyy-MM-dd */
  eodDate?: string | null;
  /** Server-assigned category (a NotificationCategoryKey); absent on responses from before it existed. */
  category?: string | null;
}

/** Every filter is optional and applied by the server, so it covers all pages, not just the one on screen. */
export interface NotificationFilters {
  /** A NotificationCategoryKey, or undefined for all categories. */
  category?: string;
  /** 'all' | 'unread' | 'read' (default all). */
  status?: 'all' | 'unread' | 'read';
  /** Inclusive yyyy-MM-dd bounds, read in the business zone. */
  from?: string;
  to?: string;
}

export interface NotificationPage {
  content: NotificationDto[];
  totalElements: number;
  totalPages: number;
  number: number;
}

export async function fetchNotifications(
  page = 0, size = 20, filters: NotificationFilters = {},
): Promise<NotificationPage> {
  const params: Record<string, string | number> = { page, size };
  if (filters.category) params.category = filters.category;
  if (filters.status && filters.status !== "all") params.read = filters.status;
  if (filters.from) params.from = filters.from;
  if (filters.to) params.to = filters.to;
  const { data } = await apiClient.get("/notifications", { params });
  return data;
}

/** Unread count per category key (every category present), for the tab badges. */
export async function fetchUnreadByCategory(): Promise<Record<string, number>> {
  const { data } = await apiClient.get<Record<string, number>>("/notifications/unread-count/by-category");
  return data;
}

export async function fetchUnreadCount(): Promise<number> {
  const { data } = await apiClient.get<{ count: number }>("/notifications/unread-count");
  return data.count;
}

export async function markNotificationRead(id: number): Promise<void> {
  await apiClient.patch(`/notifications/${id}/read`);
}

export async function markAllRead(): Promise<void> {
  await apiClient.patch("/notifications/read-all");
}

/**
 * Live unread-notification count, sharing one query cache entry (same queryKey)
 * across every consumer — topbar bell, sidebar nav badge, and the Notifications
 * page header all read this so they can never disagree. Any mutation that
 * invalidates the `['notifications']` key (mark read / mark all read) or the
 * background poll below refreshes all of them at once.
 */
export function useUnreadNotificationsCount() {
  const { data } = useQuery({
    queryKey: ["notifications", "unread-count"],
    queryFn: fetchUnreadCount,
    refetchInterval: 15_000,
    // staleTime: 0 so tabbing back to the app (refetchOnWindowFocus) always hits the
    // network instead of serving a cached count from before a TL resolved/replied —
    // that gap was why the bell badge needed a hard page refresh to update.
    staleTime: 0,
  });
  return data ?? 0;
}

/** Per-category unread counts; polled with the total so the tab badges never lag the bell. */
export function useUnreadByCategory() {
  const { data } = useQuery({
    queryKey: ["notifications", "unread-by-category"],
    queryFn: fetchUnreadByCategory,
    refetchInterval: 15_000,
    staleTime: 0,
  });
  return data ?? {};
}
