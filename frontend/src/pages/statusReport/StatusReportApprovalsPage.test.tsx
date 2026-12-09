// @vitest-environment jsdom
/**
 * The Team Lead's "Status Report Approvals": a Daily / Weekly switch like Report Review's, so the Team Lead finds the weekly reports
 * of the projects they lead (the Team Lead decides a weekly report first, as for a daily one). @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { ReviewRowDto } from '../../api/statusReportReview';
import StatusReportApprovalsPage from './StatusReportApprovalsPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

let leadsProjectIds: number[] = [91];
vi.mock('../../lib/auth', () => ({
  useAuth: () => ({
    user: {
      id: 4, name: 'Lena Lead', role: 'employee', email: 'lena@example.test',
      capabilities: { leadsProjectIds, leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [], hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true, pocProjectIds: [] },
    },
  }),
}));

const get = vi.mocked(api.get);
const respond = (v: unknown) => Promise.resolve({ data: v }) as never;

const WEEKLY_ROW: ReviewRowDto = {
  id: 31, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED', periodDate: '2026-11-27',
  periodStart: '2026-11-23', reportType: 'WEEKLY', title: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27', updatedAt: '2026-11-27T10:00:00Z', canDecide: true,
};

type Params = { type?: string };
const queueTypes = () => get.mock.calls.filter(c => c[0] === '/status-reports/review').map(c => (c[1] as { params: Params }).params.type);

function renderAt(path = '/status-report-approvals') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes><Route path="/status-report-approvals" element={<StatusReportApprovalsPage />} /></Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  leadsProjectIds = [91];
  get.mockReset();
  get.mockImplementation((url: string, config?: unknown) => {
    if (url === '/status-reports/review') return respond((config as { params?: Params })?.params?.type === 'weekly' ? [WEEKLY_ROW] : []);
    return respond([]);
  });
});
afterEach(cleanup);

describe('Status Report Approvals for a Team Lead', () => {
  it('has a Daily and a Weekly choice, starting on Daily', async () => {
    renderAt();
    expect(await screen.findByText('Review and act on the daily status reports of the projects you lead')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Daily' }).getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByRole('button', { name: 'Weekly' }).getAttribute('aria-pressed')).toBe('false');
  });

  it('Weekly shows the weekly reports of the projects the person leads, and the weekly queue is what is asked for', async () => {
    renderAt();
    await screen.findByText(/daily status reports of the projects you lead/);
    fireEvent.click(screen.getByRole('button', { name: 'Weekly' }));
    expect(await screen.findByText('Review and act on the weekly status reports of the projects you lead')).toBeTruthy();
    await waitFor(() => expect(queueTypes()).toContain('weekly'));
    expect(await screen.findByText(/Alpha Platform/)).toBeTruthy();
  });

  it('each choice shows how many reports of that kind wait for the person', async () => {
    get.mockImplementation((url: string, config?: unknown) => {
      if (url === '/status-reports/review') return respond((config as { params?: Params })?.params?.type === 'weekly' ? [WEEKLY_ROW, { ...WEEKLY_ROW, id: 32 }] : [{ ...WEEKLY_ROW, id: 40, reportType: 'DAILY' }]);
      return respond([]);
    });
    renderAt();
    expect((await screen.findByTestId('pending-weekly')).textContent).toBe('2');
    expect((await screen.findByTestId('pending-daily')).textContent).toBe('1');
  });

  it('?type=weekly (a link in a notification) opens on Weekly', async () => {
    renderAt('/status-report-approvals?type=weekly');
    expect(await screen.findByText('Review and act on the weekly status reports of the projects you lead')).toBeTruthy();
  });

  it('someone who leads no project is not authorised', async () => {
    leadsProjectIds = [];
    renderAt();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });
});
