// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';

const get = vi.fn();
vi.mock('../api/client', () => ({ api: { get: (...a: unknown[]) => get(...a), patch: vi.fn() } }));
vi.mock('../lib/auth', () => ({ useAuth: () => ({ user: { role: 'employee' } }) }));

import { NotificationBell } from './NotificationBell';

const row = (id: number, type: string, category: string, read = false) => ({
  id, type, category, title: `Title ${id}`, message: `Message ${id}`, link: '/status-report?report=1',
  read, createdAt: new Date().toISOString(),
});

function page(content: unknown[]) {
  return { data: { content, totalElements: content.length, totalPages: 1, number: 0 } };
}

beforeEach(() => {
  get.mockImplementation((url: string, opts?: { params?: Record<string, unknown> }) => {
    if (url === '/notifications/unread-count') return Promise.resolve({ data: { count: 3 } });
    if (url === '/notifications/unread-count/by-category') {
      return Promise.resolve({ data: { EOD_STATUS: 1, PROJECT_STATUS: 0, APPROVALS: 2, REMINDERS: 0, CLARIFICATIONS: 0, ACCOUNT_SYSTEM: 0 } });
    }
    const category = opts?.params?.category;
    if (category === 'APPROVALS') return Promise.resolve(page([row(2, 'STATUS_REPORT_APPROVED', 'APPROVALS')]));
    return Promise.resolve(page([row(1, 'EOD_SUBMITTED', 'EOD_STATUS'), row(2, 'STATUS_REPORT_APPROVED', 'APPROVALS')]));
  });
});
afterEach(() => { cleanup(); get.mockReset(); });

function renderBell() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter><NotificationBell /></MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('NotificationBell panel', () => {
  it('shows the unread badge and opens a panel with category tabs and their counts', async () => {
    renderBell();
    await waitFor(() => expect(screen.getByLabelText('Notifications, 3 unread')).toBeTruthy());
    fireEvent.click(screen.getByLabelText('Notifications, 3 unread'));
    const tabs = await screen.findAllByRole('tab');
    expect(tabs.map((t) => t.textContent)).toEqual([
      'All3', 'EOD status1', 'Project status', 'Approvals2', 'Reminders', 'Clarifications & blockers', 'Account & system',
    ]);
    expect(await screen.findByText('Title 1')).toBeTruthy();
  });

  it('picking a category asks the server for that category and updates "View all"', async () => {
    renderBell();
    fireEvent.click(await screen.findByLabelText('Notifications, 3 unread'));
    fireEvent.click(await screen.findByRole('tab', { name: /Approvals/ }));
    await waitFor(() => {
      const called = get.mock.calls.some(([u, o]) => u === '/notifications' && o?.params?.category === 'APPROVALS');
      expect(called).toBe(true);
    });
    await waitFor(() => expect(screen.queryByText('Title 1')).toBeNull());
    const viewAll = screen.getByText('View all notifications') as HTMLAnchorElement;
    expect(viewAll.getAttribute('href')).toBe('/notifications?category=APPROVALS');
  });

  it('"Unread only" is sent to the server as read=unread and carried to "View all"', async () => {
    renderBell();
    fireEvent.click(await screen.findByLabelText('Notifications, 3 unread'));
    fireEvent.click(await screen.findByText('Unread only'));
    await waitFor(() => {
      const called = get.mock.calls.some(([u, o]) => u === '/notifications' && o?.params?.read === 'unread');
      expect(called).toBe(true);
    });
    const viewAll = screen.getByText('View all notifications') as HTMLAnchorElement;
    expect(viewAll.getAttribute('href')).toBe('/notifications?status=unread');
  });

  it('Escape closes the panel', async () => {
    renderBell();
    fireEvent.click(await screen.findByLabelText('Notifications, 3 unread'));
    await screen.findByRole('dialog');
    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });
});
