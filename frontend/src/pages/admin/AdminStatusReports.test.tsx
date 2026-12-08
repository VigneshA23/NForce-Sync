// @vitest-environment jsdom
/**
 * The Admin / Super Admin "Status Reports" page. The API client is mocked at the HTTP layer so the real react-query hooks run; what is
 * asserted is which requests are made and what the person sees. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { api } from '../../api/client';
import type { AdminMissingToday, AdminReportList, AdminReportRow, AdminSummary } from '../../api/adminStatusReports';
import AdminStatusReports from './AdminStatusReports';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
const download = vi.fn();
vi.mock('../../api/reports', () => ({ downloadBlob: (...a: unknown[]) => download(...a), filenameFromResponse: (_h: unknown, f: string) => f }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v, headers: {} })) as never;

const row = (id: number, over: Partial<AdminReportRow> = {}): AdminReportRow => ({
  id, projectId: 91, projectName: 'Alpha Platform', tlName: 'Tara Lead', pmName: 'Pat Manager', pocId: 7, pocName: 'Olu Poc',
  periodStart: '2026-11-24', periodDate: '2026-11-24', state: 'PENDING_TL', decidedByName: null, decidedByRole: null, decidedAt: null, rejectionComment: null, ...over,
});

const list = (type: 'daily' | 'weekly', rows: AdminReportRow[], over: Partial<AdminReportList> = {}): AdminReportList => ({
  type, rows, counts: {
    PENDING: rows.filter(r => ['PENDING_TL', 'PENDING_PM', 'ESCALATED'].includes(r.state)).length,
    PENDING_TL: rows.filter(r => r.state === 'PENDING_TL').length, PENDING_PM: rows.filter(r => r.state === 'PENDING_PM').length,
    ESCALATED: rows.filter(r => r.state === 'ESCALATED').length, APPROVED: rows.filter(r => r.state === 'APPROVED').length,
    REJECTED: rows.filter(r => r.state === 'REJECTED').length, ALL: rows.length },
  options: { projects: [{ id: 91, name: 'Alpha Platform' }], pocs: [{ id: 7, name: 'Olu Poc' }], tls: [{ id: 5, name: 'Tara Lead' }], pms: [{ id: 3, name: 'Pat Manager' }] },
  truncated: false, exportLimit: 500, ...over,
});

let answers: { daily: AdminReportList | Error; weekly: AdminReportList | Error };

const summaryOf = (over: Partial<AdminSummary> = {}): AdminSummary => ({
  asOf: '2026-11-26T05:00:00Z', zone: 'Asia/Kolkata', workingDay: true,
  submittedToday: 2, pending: 1, pendingWithTl: 1, pendingWithPm: 0, escalated: 0, approved: 1, rejected: 1, missingToday: 2, ...over,
});
const missingOf = (over: Partial<AdminMissingToday> = {}): AdminMissingToday => ({
  asOf: '2026-11-26T05:00:00Z', zone: 'Asia/Kolkata', workingDay: true,
  projects: [
    { projectId: 91, projectName: 'Alpha Platform', pocId: 7, pocName: 'Olu Poc', tlName: 'Tara Lead', pmName: 'Pat Manager' },
    { projectId: 92, projectName: 'Beta Portal', pocId: 8, pocName: 'Bea Poc', tlName: null, pmName: 'Pat Manager' },
  ], ...over,
});
let summaryAnswer: AdminSummary | Error;
let missingAnswer: AdminMissingToday | Error;

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<MemoryRouter><QueryClientProvider client={client}><AdminStatusReports /></QueryClientProvider></MemoryRouter>);
}

beforeEach(() => {
  answers = {
    daily: list('daily', [row(1), row(2, { state: 'APPROVED', decidedByName: 'Pat Manager', decidedByRole: 'PM', decidedAt: '2026-11-25T04:30:00Z', periodStart: '2026-11-23', periodDate: '2026-11-23' }),
      row(3, { state: 'REJECTED', rejectionComment: 'Add ticket numbers', periodStart: '2026-11-20', periodDate: '2026-11-20' })]),
    weekly: list('weekly', []),
  };
  summaryAnswer = summaryOf();
  missingAnswer = missingOf();
  get.mockReset(); post.mockReset(); download.mockReset();
  get.mockImplementation((url: string, config?: unknown) => {
    if (url === '/admin/status-reports/summary') return respond(summaryAnswer);
    if (url === '/admin/status-reports/missing-today') return respond(missingAnswer);
    if (url !== '/admin/status-reports') return respond(httpError(500));
    const type = (config as { params: { type: 'daily' | 'weekly' } }).params.type;
    return respond(answers[type]);
  });
});
afterEach(cleanup);

/** The params of the last LIST request (the summary and missing-today calls are separate URLs). */
const lastParams = () => (get.mock.calls.filter(c => c[0] === '/admin/status-reports').at(-1)?.[1] as { params: Record<string, unknown> }).params;

describe('the Daily tab', () => {
  it('asks the server for daily reports and shows the rows and the state counts, including the three pending sub-states', async () => {
    renderPage();
    expect(await screen.findByText('Add ticket numbers')).toBeTruthy();
    expect(lastParams()).toEqual({ type: 'daily' });
    expect(screen.getByRole('tab', { name: /Daily/, selected: true })).toBeTruthy();
    const states = within(screen.getByRole('group', { name: 'State' }));
    expect(states.getByRole('button', { name: /^All\s*3$/ })).toBeTruthy();
    expect(states.getByRole('button', { name: /^Pending\s*1$/ })).toBeTruthy();
    expect(states.getByRole('button', { name: /^Rejected\s*1$/ })).toBeTruthy();
    expect(states.getByRole('button', { name: /^Pending with TL\s*1$/ })).toBeTruthy();
    expect(states.getByRole('button', { name: /^Pending with PM\s*0$/ })).toBeTruthy();
    expect(states.getByRole('button', { name: /^Escalated to PM\s*0$/ })).toBeTruthy();
    expect(screen.getByText('24-11-2026')).toBeTruthy();
    expect(screen.getByText('25-11-2026 10:00 AM IST')).toBeTruthy();
  });

  it('shows a report waiting for the Team Lead as "Pending with TL" and sends a sub-state chip to the server', async () => {
    answers.daily = list('daily', [row(1), row(2, { state: 'ESCALATED' })]);
    renderPage();
    const chips = within(await screen.findByRole('group', { name: 'State' }));
    await waitFor(() => expect(chips.getByRole('button', { name: /^Pending\s*2$/ })).toBeTruthy());       // the three sub-states together
    fireEvent.click(chips.getByRole('button', { name: /^Escalated to PM/ }));
    await waitFor(() => expect(lastParams()).toMatchObject({ type: 'daily', state: 'ESCALATED' }));
  });

  it('sends the chosen state and project to the server', async () => {
    renderPage();
    await screen.findByText('Add ticket numbers');
    fireEvent.click(within(screen.getByRole('group', { name: 'State' })).getByRole('button', { name: /^Approved/ }));
    await waitFor(() => expect(lastParams()).toMatchObject({ type: 'daily', state: 'APPROVED' }));
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    await waitFor(() => expect(lastParams()).toMatchObject({ type: 'daily', state: 'APPROVED', project: 91 }));
  });
});

describe('when there is nothing to show', () => {
  beforeEach(() => { answers.daily = list('daily', []); });

  it('the Daily tab with no filter says there are no daily reports yet, not "no match"', async () => {
    renderPage();
    expect(await screen.findByText('No daily reports yet')).toBeTruthy();
    expect(screen.getByText('Daily reports will appear here once they are submitted.')).toBeTruthy();
    expect(screen.queryByText('No reports match')).toBeNull();
    expect(screen.queryByText('Try clearing a filter.')).toBeNull();
  });

  it('with a filter or a state chosen it says no match and to clear a filter', async () => {
    renderPage();
    await screen.findByText('No daily reports yet');
    fireEvent.click(within(screen.getByRole('group', { name: 'State' })).getByRole('button', { name: /^Approved/ }));
    expect(await screen.findByText('No reports match')).toBeTruthy();
    expect(screen.getByText('Try clearing a filter.')).toBeTruthy();
    expect(screen.queryByText('No daily reports yet')).toBeNull();
    fireEvent.click(within(screen.getByRole('group', { name: 'State' })).getByRole('button', { name: /^All/ }));
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    expect(await screen.findByText('No reports match')).toBeTruthy();                    // a project filter counts too
  });

  it('the "all shown" downloads are disabled while there are 0 rows (the selected ones too), on both tabs', async () => {
    renderPage();
    await screen.findByText('No daily reports yet');
    for (const name of [/^Excel: all 0 shown$/, /^PDF: all 0 shown$/, /^Excel: selected \(0\)$/, /^PDF: selected \(0\)$/]) {
      expect((screen.getByRole('button', { name }) as HTMLButtonElement).disabled).toBe(true);
    }
    fireEvent.click(screen.getByRole('tab', { name: /Weekly/ }));
    await screen.findByText('No weekly reports yet');
    for (const name of [/^Excel: all 0 shown$/, /^PDF: all 0 shown$/]) {
      expect((screen.getByRole('button', { name }) as HTMLButtonElement).disabled).toBe(true);
    }
    expect(post).not.toHaveBeenCalled();
  });

  it('they become enabled as soon as there are rows', async () => {
    answers.daily = list('daily', [row(1)]);
    renderPage();
    await screen.findByText('24-11-2026');
    expect((screen.getByRole('button', { name: /^Excel: all 1 shown$/ }) as HTMLButtonElement).disabled).toBe(false);
    expect((screen.getByRole('button', { name: /^PDF: all 1 shown$/ }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('the search box has a short placeholder that fits', async () => {
    renderPage();
    expect(await screen.findByPlaceholderText('Search reports')).toBeTruthy();
    expect((screen.getByPlaceholderText('Search reports') as HTMLInputElement).placeholder.length).toBeLessThanOrEqual(20);
  });

  it('the four download buttons are all still there', async () => {
    renderPage();
    await screen.findByText('No daily reports yet');
    expect(screen.getAllByRole('button', { name: /^(Excel|PDF): (selected|all)/ }).map(b => b.textContent))
      .toEqual(['Excel: selected (0)', 'PDF: selected (0)', 'Excel: all 0 shown', 'PDF: all 0 shown']);
  });
});

describe('the Weekly tab', () => {
  it('is its own request with its own empty state, and starts from clean filters', async () => {
    renderPage();
    await screen.findByText('Add ticket numbers');
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    fireEvent.click(screen.getByRole('tab', { name: /Weekly/ }));
    expect(await screen.findByText('No weekly reports yet')).toBeTruthy();
    expect(lastParams()).toEqual({ type: 'weekly' });
    expect(screen.getByRole('tab', { name: /Weekly/, selected: true })).toBeTruthy();
  });

  it('shows the week as Monday to Friday', async () => {
    answers.weekly = list('weekly', [row(9, { periodStart: '2026-11-23', periodDate: '2026-11-27' })]);
    renderPage();
    fireEvent.click(await screen.findByRole('tab', { name: /Weekly/ }));
    expect(await screen.findByText('23-11-2026 to 27-11-2026')).toBeTruthy();
    expect(screen.getByLabelText('Week ending from')).toBeTruthy();
  });
});

describe('read-only access (Admin and Super Admin cannot change a report)', () => {
  it('has no Approve, Reject, Edit, Delete or Send back control anywhere, on either tab', async () => {
    answers.weekly = list('weekly', [row(9, { periodStart: '2026-11-23', periodDate: '2026-11-27' })]);
    renderPage();
    await screen.findByText('Add ticket numbers');
    // an ACTION word on its own ("Approve", not the "Approved" filter chip)
    const action = /^(approve|reject|send back|edit|delete|remove|submit)\b/i;
    expect(screen.queryAllByRole('button', { name: action })).toHaveLength(0);
    expect(screen.queryAllByRole('link', { name: action })).toHaveLength(0);
    fireEvent.click(screen.getByRole('tab', { name: /Weekly/ }));
    await screen.findByText('23-11-2026 to 27-11-2026');
    expect(screen.queryAllByRole('button', { name: action })).toHaveLength(0);
    expect(screen.queryAllByRole('link', { name: action })).toHaveLength(0);
  });

  it('"View" opens the report in the read-only Report Review page (daily, and weekly with its type), and the downloads are still there', async () => {
    answers.weekly = list('weekly', [row(9, { periodStart: '2026-11-23', periodDate: '2026-11-27' })]);
    renderPage();
    const view = await screen.findByRole('link', { name: 'View Alpha Platform 24-11-2026' });
    expect(view.getAttribute('href')).toBe('/report-review?report=1');
    expect(screen.getByRole('button', { name: 'Download Alpha Platform 24-11-2026 as PDF' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Download Alpha Platform 24-11-2026 as Excel' })).toBeTruthy();
    fireEvent.click(screen.getByRole('tab', { name: /Weekly/ }));
    const weeklyView = await screen.findByRole('link', { name: /^View Alpha Platform / });
    expect(weeklyView.getAttribute('href')).toBe('/report-review?report=9&type=weekly');
  });
});

describe('downloads', () => {
  it('one report: posts type, format and scope, then saves the file under the server\'s name', async () => {
    post.mockImplementation(() => Promise.resolve({ data: new Blob(['x']), headers: {} }) as never);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Download Alpha Platform 24-11-2026 as PDF' }));
    await waitFor(() => expect(download).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).toBe('/admin/status-reports/export');
    expect(post.mock.calls[0][1]).toEqual({ type: 'daily', format: 'pdf', scope: 'report', reportIds: [1], filters: undefined });
    expect(await screen.findByRole('status')).toBeTruthy();
  });

  it('the ticked reports: sends their ids only; the buttons wait for a tick', async () => {
    post.mockImplementation(() => Promise.resolve({ data: new Blob(['x']), headers: {} }) as never);
    renderPage();
    await screen.findByText('Add ticket numbers');
    expect((screen.getByRole('button', { name: /^Excel: selected/ }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByLabelText('Select Alpha Platform 24-11-2026'));
    fireEvent.click(screen.getByLabelText('Select Alpha Platform 20-11-2026'));
    fireEvent.click(screen.getByRole('button', { name: 'Excel: selected (2)' }));
    await waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0][1]).toMatchObject({ type: 'daily', format: 'xlsx', scope: 'selection', reportIds: [1, 3] });
  });

  it('everything the filters match: sends the filters, not ids', async () => {
    post.mockImplementation(() => Promise.resolve({ data: new Blob(['x']), headers: {} }) as never);
    renderPage();
    await screen.findByText('Add ticket numbers');
    fireEvent.change(screen.getByLabelText('PM'), { target: { value: '3' } });
    await waitFor(() => expect(lastParams()).toMatchObject({ pm: 3 }));
    fireEvent.click(screen.getByRole('button', { name: /^PDF: all/ }));
    await waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0][1]).toMatchObject({ type: 'daily', format: 'pdf', scope: 'filter', filters: { pm: 3 } });
  });

  it('a refused download (too many reports) shows the server\'s own words', async () => {
    post.mockImplementation(() => Promise.reject(httpError(413, { error: 'This download holds 900 reports and the limit is 500.' })) as never);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Download Alpha Platform 24-11-2026 as Excel' }));
    expect(await screen.findByRole('alert')).toBeTruthy();
    expect(download).not.toHaveBeenCalled();
  });
});

describe('who may see it', () => {
  it('a 403 from the server is the ordinary not-authorized page', async () => {
    answers.daily = httpError(403) as unknown as Error;
    renderPage();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });

  it('a failed load offers a retry', async () => {
    answers.daily = httpError(500, { error: 'boom' }) as unknown as Error;
    renderPage();
    expect(await screen.findByText("Couldn't load the reports")).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
  });
});
