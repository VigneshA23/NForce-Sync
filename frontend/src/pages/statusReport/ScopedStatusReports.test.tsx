// @vitest-environment jsdom
/**
 * The Team Lead and PM "Status Reports" pages. The HTTP client is mocked so the real react-query hook runs; what is asserted is the request
 * made and what the person sees. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { api } from '../../api/client';
import type { ScopedReportList, ScopedReportRow } from '../../api/scopedStatusReports';
import { PmStatusReports, TeamLeadStatusReports } from './ScopedStatusReports';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
vi.mock('../../components/DatePicker', () => ({
  DatePicker: ({ id, value, onChange }: { id?: string; value: string; onChange: (v: string) => void }) => (
    <input id={id} value={value} onChange={e => onChange(e.target.value)} />
  ),
}));
const download = vi.fn();
vi.mock('../../api/reports', () => ({ downloadBlob: (...a: unknown[]) => download(...a), filenameFromResponse: (_h: unknown, f: string) => f }));

const get = vi.mocked(api.get);
const httpError = (status: number) => Object.assign(new Error('Request failed'), { response: { status, data: {} } });

const row = (id: number, over: Partial<ScopedReportRow> = {}): ScopedReportRow => ({
  id, projectId: 91, projectName: 'Alpha Platform', pocId: 7, pocName: 'Olu Poc', reportDate: '2026-12-01', state: 'PENDING_TL',
  submittedAt: '2026-12-01T12:00:00Z', decidedByName: null, decidedByRole: null, decidedAt: null, rejectionComment: null, canDecide: false, ...over,
});

const list = (role: 'tl' | 'pm', rows: ScopedReportRow[]): ScopedReportList => ({
  role, rows, counts: {}, options: { projects: [{ id: 91, name: 'Alpha Platform' }], pocs: [{ id: 7, name: 'Olu Poc' }] }, truncated: false,
});

function renderPage(ui: React.ReactElement) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<MemoryRouter><QueryClientProvider client={client}>{ui}</QueryClientProvider></MemoryRouter>);
}

beforeEach(() => { get.mockReset(); download.mockReset(); });
afterEach(cleanup);

describe('Team Lead page', () => {
  it('asks for the tl scope, shows the columns, the rejection comment, and Review only where the server allows it', async () => {
    get.mockResolvedValue({ data: list('tl', [
      row(1, { canDecide: true }),
      row(2, { state: 'REJECTED', decidedByName: 'Pat Manager', decidedByRole: 'PM', decidedAt: '2026-12-07T14:35:00Z', rejectionComment: 'Add ticket numbers', reportDate: '2026-11-30' }),
    ]), headers: {} } as never);
    renderPage(<TeamLeadStatusReports />);

    await screen.findByText('Olu Poc', { selector: 'td' }).catch(() => screen.findAllByText('Olu Poc'));
    expect(get).toHaveBeenCalledWith('/status-reports/scoped', { params: expect.objectContaining({ role: 'tl' }) });
    expect(screen.getByText('Add ticket numbers')).toBeTruthy();
    expect(screen.getByText('Pat Manager (PM)')).toBeTruthy();
    expect(screen.getByText('07-12-2026 08:05 PM IST')).toBeTruthy();
    // View on both rows (the read-only preview), Review only on the row the server says this person may decide
    expect(screen.getAllByRole('link', { name: /^View / })).toHaveLength(2);
    const review = screen.getAllByRole('link', { name: /^Review / });
    expect(review).toHaveLength(1);
    expect(review[0].getAttribute('href')).toBe('/team/status-report-approvals?report=1');   // SYNC-885: not /report-review, which a lead-only Team Lead cannot open
    expect(screen.getAllByRole('link', { name: /^View / })[0].getAttribute('href')).toBe('/team/status-reports/1');
  });

  it('a 403 shows not-authorized', async () => {
    get.mockRejectedValue(httpError(403));
    renderPage(<TeamLeadStatusReports />);
    await screen.findByTestId('not-authorized');
  });

  it('says so when there is nothing in the range', async () => {
    get.mockResolvedValue({ data: list('tl', []), headers: {} } as never);
    renderPage(<TeamLeadStatusReports />);
    await screen.findByText('No reports');
  });
});

describe('PM page', () => {
  it('groups by project and month, collapses and expands, and downloads one report as Excel', async () => {
    get.mockImplementation((url: string) => (url === '/status-reports/scoped'
      ? Promise.resolve({ data: list('pm', [row(1, { reportDate: '2026-12-02' }), row(2, { reportDate: '2026-11-20', state: 'APPROVED', decidedByName: 'Tara Lead', decidedByRole: 'TL', decidedAt: '2026-11-21T05:00:00Z' })]), headers: {} })
      : Promise.resolve({ data: new Blob(['x']), headers: {} })) as never);
    renderPage(<PmStatusReports />);

    await screen.findByText('December 2026');
    expect(get).toHaveBeenCalledWith('/status-reports/scoped', { params: expect.objectContaining({ role: 'pm' }) });
    expect(screen.getByText('November 2026')).toBeTruthy();
    expect(screen.getByText('Tara Lead (TL)')).toBeTruthy();

    // PM rows offer View and Excel; Review only where the server says the PM may decide (none of these rows)
    expect(screen.queryByRole('link', { name: /^Review / })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Download Alpha Platform 02-12-2026 as Excel' }));
    await waitFor(() => expect(get).toHaveBeenCalledWith('/status-reports/1/excel', { responseType: 'blob' }));

    // collapsing the project hides its months
    fireEvent.click(screen.getByRole('button', { name: /^Alpha Platform\s*2 reports/ }));
    expect(screen.queryByText('December 2026')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Expand all' }));
    within(screen.getByRole('region', { name: 'Alpha Platform reports' })).getByText('December 2026');
  });
});

describe('PM page: Review (SYNC-935)', () => {
  it('offers Review, linking to the decision screen, only on a row the PM can decide', async () => {
    get.mockResolvedValue({ data: list('pm', [row(7, { reportDate: '2026-12-02', canDecide: true }), row(8, { reportDate: '2026-12-01', canDecide: false })]), headers: {} } as never);
    renderPage(<PmStatusReports />);
    await screen.findByText('December 2026');
    const review = screen.getAllByRole('link', { name: /^Review / });
    expect(review).toHaveLength(1);
    expect(review[0].getAttribute('href')).toMatch(/\?report=7$/);
    expect(screen.getAllByRole('link', { name: /^View / })).toHaveLength(2);
  });
});
