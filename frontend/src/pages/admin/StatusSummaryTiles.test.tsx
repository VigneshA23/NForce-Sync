// @vitest-environment jsdom
/**
 * The Daily "Status summary" tiles on the Admin / Super Admin Status Reports page: read-only counts above the filters. The API client is
 * mocked at the HTTP layer so the real react-query hooks and the real page run; what is asserted is which requests are made, what each
 * tile opens, and that a tile's count equals the rows of the list it opens. @example.test / fictional names only.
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
vi.mock('../../api/reports', () => ({ downloadBlob: vi.fn(), filenameFromResponse: (_h: unknown, f: string) => f }));
// The real DatePicker is a read-only DD-MM-YYYY box with a calendar popup (not typeable). These tests are about filters and tiles, not the
// picker, so it is stood in for by a plain date input that speaks the same yyyy-MM-dd value / onChange.
vi.mock('../../components/DatePicker', () => ({
  DatePicker: ({ id, value, onChange }: { id?: string; value: string; onChange: (iso: string) => void }) =>
    <input id={id} type="date" value={value} onChange={e => onChange(e.target.value)} />,
}));

const get = vi.mocked(api.get);

const httpError = (status: number) => Object.assign(new Error('Request failed'), { response: { status, data: {} } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v, headers: {} })) as never;

const row = (id: number, over: Partial<AdminReportRow> = {}): AdminReportRow => ({
  id, projectId: 91, projectName: 'Alpha Platform', tlName: 'Tara Lead', pmName: 'Pat Manager', pocId: 7, pocName: 'Olu Poc',
  periodStart: '2026-11-24', periodDate: '2026-11-24', state: 'PENDING_TL', decidedByName: null, decidedByRole: null, decidedAt: null, rejectionComment: null, ...over,
});

const list = (rows: AdminReportRow[], over: Partial<AdminReportList> = {}): AdminReportList => ({
  type: 'daily', rows,
  counts: {
    PENDING: rows.filter(r => ['PENDING_TL', 'PENDING_PM', 'ESCALATED'].includes(r.state)).length,
    PENDING_TL: rows.filter(r => r.state === 'PENDING_TL').length, PENDING_PM: rows.filter(r => r.state === 'PENDING_PM').length,
    ESCALATED: rows.filter(r => r.state === 'ESCALATED').length, APPROVED: rows.filter(r => r.state === 'APPROVED').length,
    REJECTED: rows.filter(r => r.state === 'REJECTED').length, ALL: rows.length },
  options: { projects: [{ id: 91, name: 'Alpha Platform' }], pocs: [{ id: 7, name: 'Olu Poc' }], tls: [{ id: 5, name: 'Tara Lead' }], pms: [{ id: 3, name: 'Pat Manager' }] },
  truncated: false, exportLimit: 500, ...over,
});

const summaryOf = (over: Partial<AdminSummary> = {}): AdminSummary => ({
  asOf: '2026-11-26T05:00:00Z', zone: 'Asia/Kolkata', workingDay: true,
  submittedToday: 2, pending: 2, pendingWithTl: 1, pendingWithPm: 1, escalated: 0, approved: 1, rejected: 1, missingToday: 2, ...over,
});

const missingOf = (over: Partial<AdminMissingToday> = {}): AdminMissingToday => ({
  asOf: '2026-11-26T05:00:00Z', zone: 'Asia/Kolkata', workingDay: true,
  projects: [
    { projectId: 91, projectName: 'Alpha Platform', pocId: 7, pocName: 'Olu Poc', tlName: 'Tara Lead', pmName: 'Pat Manager' },
    { projectId: 92, projectName: 'Beta Portal', pocId: 8, pocName: 'Bea Poc', tlName: null, pmName: 'Pat Manager' },
  ], ...over,
});

// Four reports; the list and the summary are served from the SAME data, so "tile = list" is checked for every tile.
const DATA = [
  { r: row(1), submittedToday: true },
  { r: row(2, { state: 'APPROVED' }), submittedToday: true },
  { r: row(3, { state: 'REJECTED' }), submittedToday: false },
  { r: row(4, { state: 'PENDING_PM' }), submittedToday: false },
];

let summaryAnswer: AdminSummary | Error;
let missingAnswer: AdminMissingToday | Error;
let listOver: Partial<AdminReportList>;

function serve() {
  get.mockImplementation((url: string, config?: unknown) => {
    const params = ((config as { params?: Record<string, unknown> })?.params) ?? {};
    if (url === '/admin/status-reports/summary') return respond(summaryAnswer);
    if (url === '/admin/status-reports/missing-today') return respond(missingAnswer);
    if (url !== '/admin/status-reports') return respond(httpError(500));
    if (params.type === 'weekly') return respond({ ...list([]), type: 'weekly' });
    let rows = DATA;
    if (params.submittedToday === true) rows = rows.filter(d => d.submittedToday);
    if (params.state === 'PENDING') rows = rows.filter(d => ['PENDING_TL', 'PENDING_PM', 'ESCALATED'].includes(d.r.state));
    else if (params.state) rows = rows.filter(d => d.r.state === params.state);
    return respond(list(rows.map(d => d.r), listOver));
  });
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<MemoryRouter><QueryClientProvider client={client}><AdminStatusReports /></QueryClientProvider></MemoryRouter>);
}

beforeEach(() => {
  summaryAnswer = summaryOf();
  missingAnswer = missingOf();
  listOver = {};
  get.mockReset();
  serve();
});
afterEach(cleanup);

const callsTo = (url: string) => get.mock.calls.filter(c => c[0] === url).map(c => (c[1] as { params: Record<string, unknown> }).params);
const lastListParams = () => callsTo('/admin/status-reports').at(-1)!;
const summaryCalls = () => callsTo('/admin/status-reports/summary');

const group = () => screen.getByRole('group', { name: 'Status summary' });
const tile = (name: RegExp) => within(group()).getByRole('button', { name });
const bodyRows = () => within(screen.getByRole('table')).getAllByRole('row').length - 1;
const ready = () => screen.findByRole('group', { name: 'Status summary' });

describe('the tiles', () => {
  it('show the seven counts and the "as of" time in IST', async () => {
    renderPage();
    await ready();
    expect(tile(/^Submitted today\s*2/)).toBeTruthy();
    expect(tile(/^Pending with TL\s*1/)).toBeTruthy();
    expect(tile(/^Pending with PM\s*1/)).toBeTruthy();
    expect(tile(/^Escalated to PM\s*0/)).toBeTruthy();
    expect(tile(/^Approved\s*1/)).toBeTruthy();
    expect(tile(/^Rejected\s*1/)).toBeTruthy();
    expect(tile(/^Missing today\s*2/).textContent).toContain('as of 10:30 IST');            // 05:00 UTC is 10:30 in India, whatever the browser's zone
    expect(summaryCalls().at(-1)).toEqual({ type: 'daily' });
  });

  it('sit ABOVE the filters and the existing state chips are still there', async () => {
    renderPage();
    await ready();
    expect(group().compareDocumentPosition(screen.getByRole('group', { name: 'State' })) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(group().compareDocumentPosition(screen.getByLabelText('Project')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('are toggle buttons (aria-pressed) and nothing in the summary is an action', async () => {
    renderPage();
    await ready();
    const buttons = within(group()).getAllByRole('button');
    expect(buttons).toHaveLength(7);
    for (const b of buttons) expect(b.getAttribute('aria-pressed')).toBe('false');
    expect(within(group()).queryAllByRole('link')).toHaveLength(0);
  });

  it('are not on the Weekly tab, which asks for no summary', async () => {
    renderPage();
    await ready();
    const before = summaryCalls().length;
    fireEvent.click(screen.getByRole('tab', { name: /Weekly/ }));
    await waitFor(() => expect(screen.queryByRole('group', { name: 'Status summary' })).toBeNull());
    expect(screen.getByRole('tab', { name: /Weekly/, selected: true })).toBeTruthy();
    expect(summaryCalls().length).toBe(before);
  });

  it('are counted with the SAME filters as the list (never the state), so a tile equals the list it opens', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-01' } });
    fireEvent.click(within(screen.getByRole('group', { name: 'State' })).getByRole('button', { name: /^Approved/ }));
    await waitFor(() => expect(lastListParams()).toMatchObject({ project: 91, from: '2026-11-01', state: 'APPROVED' }));
    await waitFor(() => expect(summaryCalls().at(-1)).toEqual({ type: 'daily', project: 91, from: '2026-11-01' }));
  });
});

describe('opening a tile', () => {
  it.each([
    ['Submitted today', 2, { submittedToday: true }],
    ['Pending with TL', 1, { state: 'PENDING_TL' }],
    ['Pending with PM', 1, { state: 'PENDING_PM' }],
    ['Approved', 1, { state: 'APPROVED' }],
    ['Rejected', 1, { state: 'REJECTED' }],
  ])('"%s" opens the list filtered to exactly its set and its count equals the rows shown (%i)', async (label, expected, expectedParams) => {
    renderPage();
    await ready();
    const name = new RegExp(`^${label}\\s*\\d+`);
    expect(tile(name).textContent).toContain(String(expected));
    fireEvent.click(tile(name));
    await waitFor(() => expect(lastListParams()).toMatchObject(expectedParams));
    await waitFor(() => expect(tile(name).getAttribute('aria-pressed')).toBe('true'));
    await waitFor(() => expect(bodyRows()).toBe(expected));
    // clicking the active tile again takes the filter off
    fireEvent.click(tile(name));
    await waitFor(() => expect(tile(name).getAttribute('aria-pressed')).toBe('false'));
  });

  it('"Submitted today" replaces the date range: the dates are cleared and the request carries no from / to', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-01' } });
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-11-25' } });
    await waitFor(() => expect(lastListParams()).toMatchObject({ from: '2026-11-01', to: '2026-11-25' }));
    fireEvent.click(tile(/^Submitted today/));
    await waitFor(() => expect(lastListParams()).toEqual({ type: 'daily', submittedToday: true }));
    expect((screen.getByLabelText('From') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText('To') as HTMLInputElement).value).toBe('');
  });

  it('changing a date afterwards deselects "Submitted today" and the list goes back to the date range', async () => {
    renderPage();
    await ready();
    fireEvent.click(tile(/^Submitted today/));
    await waitFor(() => expect(tile(/^Submitted today/).getAttribute('aria-pressed')).toBe('true'));
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-10' } });
    await waitFor(() => expect(tile(/^Submitted today/).getAttribute('aria-pressed')).toBe('false'));
    await waitFor(() => expect(lastListParams()).toEqual({ type: 'daily', from: '2026-11-10' }));
  });

  it('a state tile keeps the other filters (project) and lights the matching state chip too', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    fireEvent.click(tile(/^Pending with TL/));
    await waitFor(() => expect(lastListParams()).toEqual({ type: 'daily', project: 91, state: 'PENDING_TL' }));
    const chips = within(screen.getByRole('group', { name: 'State' }));
    expect(chips.getByRole('button', { name: /^Pending with TL/ }).getAttribute('aria-pressed')).toBe('true');
  });

  it('Clear filters turns the tile selection off', async () => {
    renderPage();
    await ready();
    fireEvent.click(tile(/^Submitted today/));
    await waitFor(() => expect(tile(/^Submitted today/).getAttribute('aria-pressed')).toBe('true'));
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    await waitFor(() => expect(tile(/^Submitted today/).getAttribute('aria-pressed')).toBe('false'));
    await waitFor(() => expect(lastListParams()).toEqual({ type: 'daily' }));
  });

  it('the downloads of an opened tile use its filters: "submitted today" is part of the export request', async () => {
    const post = vi.mocked(api.post);
    post.mockReset();
    post.mockImplementation(() => Promise.resolve({ data: new Blob(['x']), headers: {} }) as never);
    renderPage();
    await ready();
    fireEvent.click(tile(/^Submitted today/));
    await waitFor(() => expect(bodyRows()).toBe(2));
    fireEvent.click(screen.getByRole('button', { name: /^PDF: all/ }));
    await waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0][1]).toMatchObject({ type: 'daily', scope: 'filter', filters: { submittedToday: true } });
  });
});

describe('Missing today', () => {
  it('opens a small table of the projects that owe a report instead of the list, using only the project / POC / TL / PM filters', async () => {
    renderPage();
    await ready();
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-01' } });
    fireEvent.click(tile(/^Missing today/));
    const table = await screen.findByRole('table', { name: /missing today/i });
    expect(within(table).getAllByRole('columnheader').map(h => h.textContent)).toEqual(['Project', 'POC', 'Team Lead', 'PM']);
    expect(within(table).getByText('Alpha Platform')).toBeTruthy();
    expect(within(table).getByText('Olu Poc')).toBeTruthy();
    expect(within(table).getByText('Tara Lead')).toBeTruthy();
    expect(within(table).getAllByText('Pat Manager')).toHaveLength(2);
    expect(within(table).getAllByRole('row').length - 1).toBe(2);                                    // the tile says 2: two projects are listed
    expect(callsTo('/admin/status-reports/missing-today').at(-1)).toEqual({ type: 'daily', project: 91 });   // no date range, no search, no state
    expect(tile(/^Missing today/).getAttribute('aria-pressed')).toBe('true');
    expect(screen.queryByRole('group', { name: 'State' })).toBeNull();                               // the list's chips and downloads are not shown
    expect(screen.queryByRole('button', { name: /^PDF: all/ })).toBeNull();
    expect(screen.getByText(/The date range, status and search do not apply/)).toBeTruthy();
    expect(within(table).queryAllByRole('button')).toHaveLength(0);                                  // read-only: no action on any line
    expect(within(table).queryAllByRole('link')).toHaveLength(0);
    // choosing another tile brings the list back
    fireEvent.click(tile(/^Pending with TL/));
    expect(await screen.findByRole('group', { name: 'State' })).toBeTruthy();
    expect(tile(/^Missing today/).getAttribute('aria-pressed')).toBe('false');
  });

  it('says so when nothing is missing', async () => {
    summaryAnswer = summaryOf({ missingToday: 0 });
    missingAnswer = missingOf({ projects: [] });
    renderPage();
    await ready();
    fireEvent.click(tile(/^Missing today/));
    expect(await screen.findByText('Nothing is missing today')).toBeTruthy();
  });

  it('says it is not a working day, in the tile and in the table, with the as-of time', async () => {
    summaryAnswer = summaryOf({ missingToday: 0, workingDay: false });
    missingAnswer = missingOf({ projects: [], workingDay: false });
    renderPage();
    await ready();
    expect(tile(/^Missing today/).textContent).toContain('Not a working day');
    expect(tile(/^Missing today/).textContent).toContain('as of 10:30 IST');
    fireEvent.click(tile(/^Missing today/));
    expect(await screen.findByText(/Nothing is owed today \(a weekend or a company holiday\), as of 10:30 IST/)).toBeTruthy();
  });

  it('a failed load of the missing projects offers its own Retry', async () => {
    missingAnswer = httpError(500);
    renderPage();
    await ready();
    fireEvent.click(tile(/^Missing today/));
    expect(await screen.findByText("Couldn't load the missing reports")).toBeTruthy();
    missingAnswer = missingOf();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('table', { name: /missing today/i })).toBeTruthy();
  });
});

describe('the pending split', () => {
  it('shows who must decide each submitted report: the Team Lead, the PM directly, or the PM after an escalation', async () => {
    summaryAnswer = summaryOf({ pending: 9, pendingWithTl: 4, pendingWithPm: 3, escalated: 2 });
    renderPage();
    await ready();
    expect(tile(/^Pending with TL\s*4/)).toBeTruthy();
    expect(tile(/^Pending with PM\s*3/)).toBeTruthy();
    expect(tile(/^Escalated to PM\s*2/)).toBeTruthy();
  });

  it('"Escalated to PM" opens the escalated list (here none of the sample reports is escalated)', async () => {
    renderPage();
    await ready();
    fireEvent.click(tile(/^Escalated to PM\s*0/));
    await waitFor(() => expect(lastListParams()).toMatchObject({ state: 'ESCALATED' }));
    expect(await screen.findByText('No reports match')).toBeTruthy();
  });
});

describe('the tile look (the Audit Log\'s KpiCard)', () => {
  it('uses the same coloured left edge, icon tile and bold figure as the Audit Log tiles', async () => {
    renderPage();
    await ready();
    const card = tile(/^Approved/).querySelector('.nf-kpi-tile') as HTMLElement;
    expect(card).toBeTruthy();
    expect(card.style.borderLeft).toContain('6px solid');
    expect(card.style.borderLeft).toContain('rgb(47, 182, 124)');   // #2FB67C
    expect(card.querySelector('.nf-kpi-ico')).toBeTruthy();                              // the accent icon tile, top right
    expect((tile(/^Rejected/).querySelector('.nf-kpi-tile') as HTMLElement).style.borderLeft).toContain('rgb(228, 55, 61)');   // #E4373D
  });

  it('rings the active tile', async () => {
    renderPage();
    await ready();
    fireEvent.click(tile(/^Approved/));
    await waitFor(() => expect((tile(/^Approved/).querySelector('.nf-kpi-tile') as HTMLElement).style.boxShadow).toContain('0 0 0 2px'));
  });
});

describe('loading, errors and layout', () => {
  it('shows a skeleton of the same tile height while loading', async () => {
    get.mockImplementation((url: string, config?: unknown) => {
      if (url === '/admin/status-reports/summary') return new Promise(() => undefined) as never;            // never answers
      return respond(list(DATA.map(d => d.r), (config as { params: { type: string } }).params.type === 'daily' ? {} : {}));
    });
    renderPage();
    const loading = await screen.findByRole('status', { name: 'Loading status summary' });
    expect(loading.children).toHaveLength(7);
    expect((loading.children[0] as HTMLElement).style.height).toBe('92px');
  });

  it('shows an error with Retry in place of the tiles and the list below keeps working', async () => {
    summaryAnswer = httpError(500);
    renderPage();
    const alert = await screen.findByRole('alert', { name: 'Status summary' });
    expect(within(alert).getByText(/Couldn't load the status summary/)).toBeTruthy();
    expect(await screen.findByRole('table')).toBeTruthy();                                                  // the list is independent
    summaryAnswer = summaryOf();
    fireEvent.click(within(alert).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('group', { name: 'Status summary' })).toBeTruthy();
  });

  it('keeps the previous numbers on screen while a changed filter is being counted (no jump)', async () => {
    renderPage();
    await ready();
    let release: (v: unknown) => void = () => undefined;
    get.mockImplementation((url: string, config?: unknown) => {
      if (url === '/admin/status-reports/summary') return new Promise(res => { release = res; }) as never;
      const params = (config as { params: Record<string, unknown> }).params;
      return respond(list(DATA.filter(d => !params.state || d.r.state === params.state).map(d => d.r)));
    });
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
    await waitFor(() => expect(summaryCalls().at(-1)).toEqual({ type: 'daily', project: 91 }));
    expect(tile(/^Pending with TL\s*1/)).toBeTruthy();                                                      // still the old, real numbers
    expect(screen.queryByRole('status', { name: 'Loading status summary' })).toBeNull();
    release({ data: summaryOf({ pendingWithTl: 9 }), headers: {} });
    await waitFor(() => expect(tile(/^Pending with TL\s*9/)).toBeTruthy());
  });
});
