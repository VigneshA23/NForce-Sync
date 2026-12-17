// @vitest-environment jsdom
/**
 * The "Missing status reports" tab (SYNC-752) inside the Team Lead and PM pages. The HTTP client is mocked so the real react-query hooks run;
 * what is asserted is the requests made and what the person sees. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { api } from '../../api/client';
import { ToastProvider } from '../../lib/toast';
import type { MissingResponse, MissingRow } from '../../api/missingStatusReports';
import { PmStatusReports, TeamLeadStatusReports } from './ScopedStatusReports';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
vi.mock('../../components/DatePicker', () => ({
  DatePicker: ({ id, value, onChange }: { id?: string; value: string; onChange: (v: string) => void }) => (
    <input id={id} value={value} onChange={e => onChange(e.target.value)} />
  ),
}));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);
const httpError = (status: number, message = 'x') => Object.assign(new Error('Request failed'), { response: { status, data: { error: message } } });

const row = (id: number, over: Partial<MissingRow> = {}): MissingRow => ({
  projectId: id, projectName: id === 1 ? 'Alpha Platform' : 'Beta Portal', pocId: 10 + id, pocName: id === 1 ? 'Olu Poc' : 'Bea Poc', designation: 'QA Engineer',
  employeeCode: `NF-2026000${id}`, missedDays: 5, workingDays: 6, missedPct: 83, status: 'AT_RISK',
  dates: ['2026-11-30', '2026-12-01', '2026-12-02', '2026-12-03', '2026-12-04'], remindedAt: null, ...over,
});

const response = (rows: MissingRow[]): MissingResponse => ({
  role: 'tl', from: '2026-12-01', to: '2026-12-08', pocs: rows.length, missingDays: rows.reduce((n, r) => n + r.missedDays, 0),
  tiles: { projectsWithGaps: rows.length, missingDays: rows.reduce((n, r) => n + r.missedDays, 0), atRisk: rows.filter(r => r.status === 'AT_RISK').length, missing: rows.filter(r => r.status === 'MISSING').length },
  rows, projects: [{ id: 1, name: 'Alpha Platform' }, { id: 2, name: 'Beta Portal' }],
});

let answer: MissingResponse | Error;

function renderTab(ui: React.ReactElement = <TeamLeadStatusReports />) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <ToastProvider><MemoryRouter initialEntries={['/team/status-reports?tab=missing']}><QueryClientProvider client={client}>{ui}</QueryClientProvider></MemoryRouter></ToastProvider>,
  );
}

const missingCalls = () => get.mock.calls.filter(c => c[0] === '/status-reports/missing').map(c => (c[1] as { params: Record<string, unknown> }).params);

beforeEach(() => {
  answer = response([row(1), row(2, { status: 'MISSING', missedDays: 6, missedPct: 100 })]);
  get.mockReset(); post.mockReset();
  get.mockImplementation(((url: string) => (url === '/status-reports/missing' ? (answer instanceof Error ? Promise.reject(answer) : Promise.resolve({ data: answer })) : Promise.reject(httpError(500)))) as never);
  post.mockResolvedValue({ data: { sent: 1, alreadyReminded: 0 } } as never);
});
afterEach(cleanup);

describe('Missing status reports tab', () => {
  it('asks for the tl scope with both dates, and shows the line, the tiles and each project with its figure and status', async () => {
    renderTab();
    await screen.findByText('Alpha Platform', { selector: 'div[role="cell"]' });
    expect(missingCalls()[0]).toEqual(expect.objectContaining({ role: 'tl', from: expect.stringMatching(/^\d{4}-\d{2}-01$/), to: expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/) }));
    expect(screen.getByText(/missing report days in range/)).toBeTruthy();
    for (const label of ['Projects with gaps', 'Missing report days', 'At risk', 'Missing']) expect(screen.getAllByText(label).length).toBeGreaterThan(0);
    expect(screen.getByText('5/6 (83%)')).toBeTruthy();
    expect(screen.getByText('6/6 (100%)')).toBeTruthy();
    expect(screen.getByText('QA Engineer · NF-20260001')).toBeTruthy();
    expect(screen.getByText('At risk', { selector: 'span' })).toBeTruthy();
    expect(screen.getByText('Missing', { selector: 'span' })).toBeTruthy();
  });

  it('Gaps (SYNC-874, like Missing EOD) shows a calendar of the missing days; nothing is sent until days are picked and confirmed', async () => {
    renderTab();
    fireEvent.click(await screen.findByRole('button', { name: 'Gaps for Alpha Platform' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('November 2026')).toBeTruthy();
    expect(within(dialog).getByText('December 2026')).toBeTruthy();
    expect((within(dialog).getByRole('button', { name: 'Send reminder' }) as HTMLButtonElement).disabled).toBe(true);
    expect((within(dialog).getByRole('button', { name: '05-12-2026' }) as HTMLButtonElement).disabled).toBe(true);   // a Saturday: not missing
    fireEvent.click(within(dialog).getByRole('button', { name: /01-12-2026.*missing/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: /03-12-2026.*missing/ }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Send reminder (2)' }));
    expect(post).not.toHaveBeenCalled();                                                  // the confirmation comes first
    const confirm = (await screen.findAllByRole('dialog')).find(d => within(d).queryByText('Send reminder?'))!;
    fireEvent.click(within(confirm).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/missing/1/remind', null,
      { params: expect.objectContaining({ role: 'tl', dates: '2026-12-01,2026-12-03' }) }));
  });

  it('Gaps: Select all missing picks every missing day', async () => {
    renderTab();
    fireEvent.click(await screen.findByRole('button', { name: 'Gaps for Alpha Platform' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Select all missing' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Send reminder (5)' }));
    const confirm = (await screen.findAllByRole('dialog')).find(d => within(d).queryByText('Send reminder?'))!;
    fireEvent.click(within(confirm).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/missing/1/remind', null,
      { params: expect.objectContaining({ dates: '2026-11-30,2026-12-01,2026-12-02,2026-12-03,2026-12-04' }) }));
  });

  it('Remind (SYNC-874, like Missing EOD) asks once, then reminds about every missing day; the button stays, so it can be sent again (SYNC-911)', async () => {
    renderTab();
    const remind = await screen.findByRole('button', { name: 'Remind Olu Poc about Alpha Platform' });
    fireEvent.click(remind);
    const dialog = await screen.findByRole('dialog');
    expect(post).not.toHaveBeenCalled();
    expect(within(dialog).queryByText('November 2026')).toBeNull();                    // no calendar here
    fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/missing/1/remind', null,
      { params: expect.not.objectContaining({ dates: expect.anything() }) }));
    await waitFor(() => expect(post).toHaveBeenCalledTimes(1));
    // still there, enabled: a second Remind for the same POC sends again
    const again = await screen.findByRole('button', { name: 'Remind Olu Poc about Alpha Platform' }) as HTMLButtonElement;
    expect(again.disabled).toBe(false);
    fireEvent.click(again);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(post).toHaveBeenCalledTimes(2));
  });

  it('"Send reminder to everyone" asks first, then posts the current filters; Cancel sends nothing', async () => {
    renderTab();
    await screen.findByRole('button', { name: 'Gaps for Alpha Platform' });   // rows loaded: the bulk button is enabled
    fireEvent.click(screen.getByRole('button', { name: /Send reminder to everyone/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/2 POCs/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(post).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: /Send reminder to everyone/ }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remind 2' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/missing/remind-all', null, { params: expect.objectContaining({ role: 'tl', from: expect.any(String), to: expect.any(String) }) }));
  });

  it('a POC reminded earlier today still has an enabled Remind, and the bulk button stays enabled (SYNC-911)', async () => {
    answer = response([row(1, { remindedAt: '2026-12-08T05:05:00Z' })]);
    renderTab();
    expect((await screen.findByRole('button', { name: 'Remind Olu Poc about Alpha Platform' }) as HTMLButtonElement).disabled).toBe(false);
    expect((screen.getByRole('button', { name: /Send reminder to everyone/ }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('typing in the POC search asks the server with that text, the project filter with that project', async () => {
    renderTab();
    await screen.findByRole('button', { name: 'Gaps for Alpha Platform' });
    fireEvent.change(screen.getByLabelText('POC'), { target: { value: 'olu' } });
    await waitFor(() => expect(missingCalls().some(p => p.q === 'olu')).toBe(true));
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '2' } });
    await waitFor(() => expect(missingCalls().some(p => p.project === 2)).toBe(true));
  });

  it('says so when nobody has gaps, and a 403 shows not-authorized', async () => {
    answer = response([]);
    renderTab();
    await screen.findByText('No missing reports');
    cleanup();
    answer = httpError(403);
    renderTab();
    await screen.findByTestId('not-authorized');
  });

  it('the PM page has the same tab, asking for the pm scope', async () => {
    renderTab(<PmStatusReports />);
    await screen.findByRole('button', { name: 'Gaps for Alpha Platform' });
    expect(missingCalls()[0]).toEqual(expect.objectContaining({ role: 'pm' }));
    expect(screen.getByRole('tab', { name: 'Daily status reports' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Missing status reports' }).getAttribute('aria-selected')).toBe('true');
  });
});
