// @vitest-environment jsdom
/** Daily Project Status History (POC). The HTTP client is mocked so the real hook runs. @example.test / fictional names only. */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { api } from '../../api/client';
import type { HistoryList, HistoryRow } from '../../api/myStatusHistory';
import StatusHistoryPage from './StatusHistoryPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
vi.mock('../../components/DatePicker', () => ({
  DatePicker: ({ id, value, onChange }: { id?: string; value: string; onChange: (v: string) => void }) => <input id={id} value={value} onChange={e => onChange(e.target.value)} />,
}));
const get = vi.mocked(api.get);
const httpError = (status: number) => Object.assign(new Error('Request failed'), { response: { status, data: {} } });

const row = (id: number, over: Partial<HistoryRow> = {}): HistoryRow => ({
  id, projectId: 1, projectName: 'Alpha Platform', reportDate: '2026-12-01', state: 'APPROVED', reviewer: 'Tara Lead',
  decidedAt: '2026-12-07T14:35:00Z', rejectionComment: null, ...over,
});
const list = (rows: HistoryRow[]): HistoryList => ({ rows, counts: { DRAFT: 1, APPROVED: 1, REJECTED: 1 }, projects: [{ id: 1, name: 'Alpha Platform' }], truncated: false });

let answer: HistoryList | Error;
const calls = () => get.mock.calls.filter(c => c[0] === '/status-reports/mine').map(c => (c[1] as { params: Record<string, unknown> }).params);

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<MemoryRouter><QueryClientProvider client={client}><StatusHistoryPage /></QueryClientProvider></MemoryRouter>);
}

beforeEach(() => {
  answer = list([
    row(1, { state: 'DRAFT', reviewer: null, decidedAt: null, reportDate: '2026-12-04' }),
    row(2),
    row(3, { state: 'REJECTED', reviewer: 'Tara Lead', rejectionComment: 'Add ticket numbers', reportDate: '2026-11-30' }),
    row(4, { state: 'PENDING', reviewer: 'Tara Lead', decidedAt: null, reportDate: '2026-11-27' }),
  ]);
  get.mockReset();
  get.mockImplementation(((url: string) => (url === '/status-reports/mine' ? (answer instanceof Error ? Promise.reject(answer) : Promise.resolve({ data: answer })) : Promise.reject(httpError(500)))) as never);
});
afterEach(cleanup);

describe('Daily Project Status History', () => {
  it('lists the columns, with the month range by default', async () => {
    renderPage();
    await screen.findByText('Add ticket numbers');
    expect(calls()[0]).toEqual(expect.objectContaining({ from: expect.stringMatching(/^\d{4}-\d{2}-01$/), to: expect.any(String) }));
    expect(screen.getAllByText('07-12-2026 08:05 PM IST')).toHaveLength(2);
    expect(screen.getAllByText('Tara Lead').length).toBe(3);
    expect(screen.getByText('Draft', { selector: 'span' })).toBeTruthy();
  });

  it('Draft opens for editing, Rejected offers Edit and resubmit, the rest are view-only', async () => {
    renderPage();
    await screen.findByText('Add ticket numbers');
    expect(screen.getByRole('link', { name: 'Edit Alpha Platform 04-12-2026' }).getAttribute('href')).toBe('/status-report/1');
    expect(screen.getByRole('link', { name: 'Edit and resubmit Alpha Platform 30-11-2026' }).getAttribute('href')).toBe('/status-report/3');
    expect(screen.getByRole('link', { name: 'View Alpha Platform 01-12-2026' }).getAttribute('href')).toBe('/status-report/2');
    expect(screen.getByRole('link', { name: 'View Alpha Platform 27-11-2026' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Edit and resubmit Alpha Platform 01-12-2026' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Edit Alpha Platform 01-12-2026' })).toBeNull();
  });

  it('the project and state filters ask the server', async () => {
    renderPage();
    await screen.findByText('Add ticket numbers');
    fireEvent.change(screen.getByLabelText('State'), { target: { value: 'REJECTED' } });
    await waitFor(() => expect(calls().some(p => p.state === 'REJECTED')).toBe(true));
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '1' } });
    await waitFor(() => expect(calls().some(p => p.project === 1 && p.state === 'REJECTED')).toBe(true));
  });

  it('says so when empty, and a 403 shows not-authorized', async () => {
    answer = list([]);
    renderPage();
    await screen.findByText('No reports');
    cleanup();
    answer = httpError(403);
    renderPage();
    await screen.findByTestId('not-authorized');
  });
});
