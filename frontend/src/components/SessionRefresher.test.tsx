// @vitest-environment jsdom
/**
 * SessionRefresher: re-reads /auth/me on window focus and when a Status Report POC notice arrives. The auth context and the
 * notifications API are mocked; what is asserted is when a refresh is asked for.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { SessionRefresher } from './SessionRefresher';
import * as notificationsApi from '../api/notifications';

const refreshSession = vi.fn(async () => {});
vi.mock('../lib/auth', () => ({ useAuth: () => ({ refreshSession }) }));
vi.mock('../api/notifications', () => ({ fetchUnreadCount: vi.fn(), fetchNotifications: vi.fn() }));

const fetchUnreadCount = vi.mocked(notificationsApi.fetchUnreadCount);
const fetchNotifications = vi.mocked(notificationsApi.fetchNotifications);

const KEY = ['notifications', 'unread-count'];

function notice(id: number, type: string, read = false) {
  return { id, type, title: 't', message: 'm', link: null, read, createdAt: '2026-11-25T10:00:00Z' };
}
const page = (...content: ReturnType<typeof notice>[]) => ({ content, totalElements: content.length, totalPages: 1, number: 0 });

function mount() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><SessionRefresher /></QueryClientProvider>);
  return client;
}

beforeEach(() => {
  refreshSession.mockClear();
  fetchUnreadCount.mockReset();
  fetchNotifications.mockReset();
  fetchUnreadCount.mockResolvedValue(0);
});
afterEach(cleanup);

describe('SessionRefresher', () => {
  it('renders nothing and does not refresh just by mounting (the provider already read /me)', async () => {
    const { container } = render(<QueryClientProvider client={new QueryClient()}><SessionRefresher /></QueryClientProvider>);
    await new Promise(r => setTimeout(r, 20));
    expect(container.innerHTML).toBe('');
    expect(refreshSession).not.toHaveBeenCalled();
  });

  it('refreshes when the window regains focus — and only once a minute', async () => {
    mount();
    await waitFor(() => expect(fetchUnreadCount).toHaveBeenCalled());
    act(() => { window.dispatchEvent(new Event('focus')); });
    await waitFor(() => expect(refreshSession).toHaveBeenCalledTimes(1));

    act(() => { window.dispatchEvent(new Event('focus')); window.dispatchEvent(new Event('focus')); });
    await new Promise(r => setTimeout(r, 30));
    expect(refreshSession).toHaveBeenCalledTimes(1);          // throttled: the second focus waits out the minute
  });

  it('refreshes when the tab becomes visible again', async () => {
    mount();
    await waitFor(() => expect(fetchUnreadCount).toHaveBeenCalled());
    Object.defineProperty(document, 'visibilityState', { value: 'visible', configurable: true });
    act(() => { document.dispatchEvent(new Event('visibilitychange')); });
    await waitFor(() => expect(refreshSession).toHaveBeenCalledTimes(1));
  });

  it('does not refresh when the tab is hidden', async () => {
    mount();
    await waitFor(() => expect(fetchUnreadCount).toHaveBeenCalled());
    Object.defineProperty(document, 'visibilityState', { value: 'hidden', configurable: true });
    act(() => { document.dispatchEvent(new Event('visibilitychange')); });
    await new Promise(r => setTimeout(r, 30));
    expect(refreshSession).not.toHaveBeenCalled();
  });

  it('refreshes when a Status Report POC notice arrives', async () => {
    const client = mount();
    await waitFor(() => expect(client.getQueryData(KEY)).toBe(0));     // baseline reading: no fetch, no refresh
    expect(fetchNotifications).not.toHaveBeenCalled();

    fetchNotifications.mockResolvedValue(page(notice(9, 'STATUS_REPORT_POC_REMOVED')));
    act(() => { client.setQueryData(KEY, 1); });

    await waitFor(() => expect(refreshSession).toHaveBeenCalledTimes(1));
    expect(fetchNotifications).toHaveBeenCalledWith(0, 3);
  });

  it('ignores a new notification that is not a Status Report POC one, and an already-read one', async () => {
    const client = mount();
    await waitFor(() => expect(client.getQueryData(KEY)).toBe(0));

    fetchNotifications.mockResolvedValue(page(notice(9, 'EOD_APPROVED'), notice(8, 'STATUS_REPORT_POC_REMOVED', true)));
    act(() => { client.setQueryData(KEY, 2); });

    await waitFor(() => expect(fetchNotifications).toHaveBeenCalled());
    await new Promise(r => setTimeout(r, 30));
    expect(refreshSession).not.toHaveBeenCalled();
  });

  it('a falling or unchanged unread count never looks at the notifications', async () => {
    fetchUnreadCount.mockResolvedValue(3);
    const client = mount();
    await waitFor(() => expect(client.getQueryData(KEY)).toBe(3));
    act(() => { client.setQueryData(KEY, 1); });
    act(() => { client.setQueryData(KEY, 1); });
    await new Promise(r => setTimeout(r, 30));
    expect(fetchNotifications).not.toHaveBeenCalled();
    expect(refreshSession).not.toHaveBeenCalled();
  });

  it('a failing notifications fetch is ignored (best effort)', async () => {
    const client = mount();
    await waitFor(() => expect(client.getQueryData(KEY)).toBe(0));
    fetchNotifications.mockRejectedValue(new Error('boom'));
    act(() => { client.setQueryData(KEY, 1); });
    await waitFor(() => expect(fetchNotifications).toHaveBeenCalled());
    await new Promise(r => setTimeout(r, 30));
    expect(refreshSession).not.toHaveBeenCalled();
  });
});
