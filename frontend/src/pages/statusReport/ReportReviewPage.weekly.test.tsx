// @vitest-environment jsdom
/**
 * The Report Review page's WEEKLY mode: the Daily / Weekly switch, the weekly queue (asked for with ?type=weekly), a weekly report opened
 * through the weekly endpoint, and approve / send back on a weekly report. The daily mode is covered by ReportReviewPage.test.tsx and is
 * unchanged. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { ReviewRowDto } from '../../api/statusReportReview';
import type { WeeklyReportDto } from '../../api/statusReportWeekly';
import ReportReviewPage from './ReportReviewPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
vi.mock('../../lib/auth', () => ({ useAuth: () => ({ user: { id: 1, role: 'pm' } }) }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;

const DAILY_ROW: ReviewRowDto = {
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED', periodDate: '2026-11-26',
  periodStart: '2026-11-26', reportType: 'DAILY', title: 'Daily - Alpha Platform - 2026-11-26', updatedAt: '2026-11-26T10:00:00Z', canDecide: true,
};
const WEEKLY_ROW: ReviewRowDto = {
  id: 31, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED', periodDate: '2026-11-27',
  periodStart: '2026-11-23', reportType: 'WEEKLY', title: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27', updatedAt: '2026-11-27T10:00:00Z', canDecide: true,
};

const WEEKLY_REPORT = (over: Partial<WeeklyReportDto> = {}): WeeklyReportDto => ({
  id: 31, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', ownedByMe: false, state: 'SUBMITTED',
  title: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27', version: 4, superseded: false, editable: false, readOnlyReason: 'LOCKED',
  body: { projectId: 91, date: '2026-11-23', summary: 'The <b>week</b> in short', defects: { raised: '2' }, plan: ['Next week: ship it'] },
  weekStart: '2026-11-23', weekEnd: '2026-11-27', late: false, reviewComment: null, submittedAt: '2026-11-27T12:00:00Z', decidedAt: null,
  decidedByName: null, updatedAt: '2026-11-27T12:00:00Z', ...over,
});

let weeklyReport: unknown;

type Params = { type?: string; state?: string };
const queueCalls = () => get.mock.calls.filter(c => c[0] === '/status-reports/review').map(c => (c[1] as { params: Params }).params);

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname + l.search}</div>; }

function renderAt(path = '/report-review') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes><Route path="/report-review" element={<><ReportReviewPage /><Where /></>} /></Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  weeklyReport = WEEKLY_REPORT();
  get.mockReset(); post.mockReset();
  get.mockImplementation((url: string, config?: unknown) => {
    if (url === '/status-reports/review') {
      const type = (config as { params?: Params })?.params?.type;
      return respond(type === 'weekly' ? [WEEKLY_ROW] : [DAILY_ROW]);
    }
    if (url === '/status-reports/weekly/31') return respond(weeklyReport);
    return respond(httpError(500));
  });
  post.mockImplementation(() => respond({ ok: true }));
});
afterEach(cleanup);

describe('the Daily / Weekly switch', () => {
  it('starts on Daily, with the daily request exactly as before (no type parameter)', async () => {
    renderAt();
    expect(await screen.findByText('Report date 26-11-2026', { exact: false })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Daily' }).getAttribute('aria-pressed')).toBe('true');
    expect(queueCalls().every(p => p.type === undefined)).toBe(true);
    expect(screen.getByText('Review and act on the daily status reports of your projects')).toBeTruthy();
  });

  it('Weekly asks for the weekly queue, shows each week as a range, and clears the open report', async () => {
    renderAt('/report-review?report=7');
    await screen.findByRole('heading', { name: 'Alpha Platform' });   // opened with ?report=7, so the list starts on All reports
    fireEvent.click(screen.getByRole('button', { name: 'Weekly' }));
    expect(await screen.findByText('Week 23-11-2026 to 27-11-2026', { exact: false })).toBeTruthy();
    expect(screen.queryByText('Report date 26-11-2026', { exact: false })).toBeNull();
    expect(queueCalls().some(p => p.type === 'weekly')).toBe(true);
    expect(screen.getByTestId('where').textContent).toBe('/report-review?type=weekly');            // the daily report id was dropped
    expect(screen.getByText('Review and act on the weekly status reports of your projects')).toBeTruthy();
  });

  it('a link from a notification opens the weekly report directly (?report=ID&type=weekly)', async () => {
    renderAt('/report-review?report=31&type=weekly');
    expect(await screen.findByRole('heading', { name: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27' })).toBeTruthy();
    expect(get.mock.calls.some(c => c[0] === '/status-reports/weekly/31')).toBe(true);
    expect(get.mock.calls.some(c => c[0] === '/status-reports/31')).toBe(false);                    // never the daily endpoint for a weekly id
  });
});

describe('a weekly report in the review pane', () => {
  it('is read as plain text, worded for a week, with its week range', async () => {
    renderAt('/report-review?report=31&type=weekly');
    await screen.findByRole('heading', { name: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27' });
    expect(screen.getByText('The <b>week</b> in short')).toBeTruthy();
    expect(document.querySelector('main b, section b')).toBeNull();
    expect(screen.getByRole('heading', { name: 'Plan for next week' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Defects raised this week' })).toBeTruthy();
    expect(screen.getByText('Week starting')).toBeTruthy();
    expect(screen.getByText(/Alpha Platform · week 23-11-2026 to 27-11-2026 · Filed by Asha Example/)).toBeTruthy();
  });

  it('Approve posts to the shared approve endpoint with the version that was read', async () => {
    renderAt('/report-review?report=31&type=weekly');
    await screen.findByRole('heading', { name: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27' });
    fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).toBe('/status-reports/31/approve');
    expect(post.mock.calls[0][1]).toEqual({ expectedVersion: 4 });
  });

  it('Send back needs a comment and posts it', async () => {
    renderAt('/report-review?report=31&type=weekly');
    await screen.findByRole('heading', { name: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27' });
    fireEvent.click(screen.getByRole('button', { name: 'Reject' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm Reject' }));
    expect(await within(dialog).findByRole('alert')).toBeTruthy();                                  // no comment: stopped here
    expect(post).not.toHaveBeenCalled();
    fireEvent.change(within(dialog).getByLabelText(/Reason for the filer/), { target: { value: 'Add the risks' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm Reject' }));
    await waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).toBe('/status-reports/31/send-back');
    expect(post.mock.calls[0][1]).toEqual({ expectedVersion: 4, comment: 'Add the risks' });
  });

  it('an Admin, Super Admin or Team Lead who is not the project PM (cannot decide) can read it but gets no buttons', async () => {
    get.mockImplementation((url: string, config?: unknown) => {
      if (url === '/status-reports/review') return respond((config as { params?: Params })?.params?.type === 'weekly' ? [{ ...WEEKLY_ROW, canDecide: false }] : []);
      if (url === '/status-reports/weekly/31') return respond(weeklyReport);
      return respond(httpError(500));
    });
    renderAt('/report-review?report=31&type=weekly');
    await screen.findByRole('heading', { name: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27' });
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.getByText(/You can read this report but not decide it\. The Team Lead decides a weekly report, and the Project Manager decides it once it is escalated/)).toBeTruthy();
  });

  it('a superseded weekly report says "week" and cannot be decided', async () => {
    weeklyReport = WEEKLY_REPORT({ superseded: true });
    renderAt('/report-review?report=31&type=weekly');
    expect(await screen.findByText('This report was replaced by a newer report for the same week and cannot be decided.')).toBeTruthy();
  });

  it('a 403 and a 404 on the weekly report are each explained', async () => {
    weeklyReport = httpError(403);
    renderAt('/report-review?report=31&type=weekly');
    expect(await screen.findByText('You cannot see this report')).toBeTruthy();
    cleanup();
    weeklyReport = httpError(404);
    renderAt('/report-review?report=31&type=weekly');
    expect(await screen.findByText('Report not found')).toBeTruthy();
  });
});
