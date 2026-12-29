// @vitest-environment jsdom
/**
 * The Admin / Super Admin "Status Report Audit" page: read-only. The API client is mocked at the HTTP layer so the real react-query
 * hooks and the real page run. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { api } from '../../api/client';
import type { StatusAuditEntry, StatusAuditPage, StatusAuditSummary } from '../../api/adminStatusReportAudit';
import StatusReportAudit from './StatusReportAudit';
import { reportDateOf } from '../../lib/statusReportAudit';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../../components/DatePicker', () => ({
  DatePicker: ({ value, onChange }: { value: string; onChange: (iso: string) => void }) =>
    <input type="date" aria-label="date" value={value} onChange={e => onChange(e.target.value)} />,
}));

const get = vi.mocked(api.get);
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v, headers: {} })) as never;

const entry = (id: string, over: Partial<StatusAuditEntry> = {}): StatusAuditEntry => ({
  id, at: '2026-12-07T14:13:00Z', action: 'SUBMIT', rawAction: 'SUBMIT', projectId: 4, projectName: 'Alpha Platform', reportId: 21,
  reportType: 'DAILY', periodStart: '2026-12-07', periodDate: '2026-12-07', actorId: 9, actorName: 'Olu Poc', actorRole: 'Employee',
  details: 'Daily report 07-12-2026', ...over,
});

const page = (content: StatusAuditEntry[], over: Partial<StatusAuditPage> = {}): StatusAuditPage => ({
  content, totalElements: content.length, totalPages: 1, number: 0, size: 8, projects: [{ id: 4, name: 'Alpha Platform' }, { id: 5, name: 'Beta Portal' }], ...over,
});

const summaryOf = (over: Partial<StatusAuditSummary> = {}): StatusAuditSummary =>
  ({ total: 9, pocAssigned: 1, created: 1, cloned: 1, submitted: 2, withdrawn: 1, approved: 1, rejected: 1, escalated: 1, other: 0, ...over });

let listAnswer: StatusAuditPage | Error;
let summaryAnswer: StatusAuditSummary | Error;

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<MemoryRouter><QueryClientProvider client={client}><StatusReportAudit /></QueryClientProvider></MemoryRouter>);
}

const calls = (url: string) => get.mock.calls.filter(c => c[0] === url).map(c => (c[1] as { params: Record<string, unknown> }).params);
const lastList = () => calls('/admin/status-report-audit').at(-1)!;

beforeEach(() => {
  listAnswer = page([
    entry('E1', { action: 'POC_ASSIGNED', rawAction: 'STATUS_REPORT_POC_CHANGED', reportId: null, reportType: null, periodStart: null, periodDate: null,
      actorName: 'Pat Manager', actorRole: 'PM', details: 'POC changed from Old Poc to New Poc' }),
    entry('E2'),
    entry('E3', { action: 'RESUBMIT', details: 'second' }),
    entry('E4', { action: 'ESCALATE', actorName: 'System', actorRole: null, details: 'no decision after 48h' }),
    entry('E5', { action: 'APPROVE', actorName: 'Pat Manager', actorRole: 'PM' }),
    entry('E6', { action: 'REJECT', actorName: 'Pat Manager', actorRole: 'PM', reportType: 'WEEKLY', periodStart: '2026-11-30', periodDate: '2026-12-04' }),
    entry('E7', { action: 'CREATE', rawAction: 'CREATE', details: '2026-12-07' }),   // SYNC-777: a new report reads "Create report", not "Other"
    entry('E8', { action: 'CLONE', rawAction: 'CLONE', details: 'from report 7' }),   // a copy of another report reads "Clone report", not "Other"
  ]);
  summaryAnswer = summaryOf();
  get.mockReset();
  get.mockImplementation((url: string) => {
    if (url === '/admin/status-report-audit/summary') return respond(summaryAnswer);
    if (url === '/admin/status-report-audit') return respond(listAnswer);
    return respond(new Error('unexpected ' + url));
  });
});
afterEach(cleanup);

describe('the trail', () => {
  it('shows each entry with its time, actor, action, project and report date', async () => {
    renderPage();
    const table = await screen.findByRole('table');
    const rows = within(table).getAllByRole('row');
    expect(rows).toHaveLength(9);   // header + eight
    expect(within(table).getAllByText('Alpha Platform').length).toBe(8);
    expect(within(table).getByText('POC assigned')).toBeTruthy();
    expect(within(table).getByText('Create report')).toBeTruthy();
    expect(within(table).getByText('Clone report')).toBeTruthy();
    expect(within(table).queryByText('Other')).toBeNull();
    expect(within(table).getByText('Resubmit')).toBeTruthy();
    expect(within(table).getByText('Escalate')).toBeTruthy();
    expect(within(table).getByText('Approve')).toBeTruthy();
    expect(within(table).getByText('Reject')).toBeTruthy();
    expect(within(table).getByText('System')).toBeTruthy();                       // the automatic escalation is not blamed on a person
    expect(within(table).getAllByText('07-12-2026').length).toBeGreaterThan(0);
    expect(within(table).getByText('Week 30-11-2026 – 04-12-2026')).toBeTruthy();
    expect(within(table).getByText('POC changed from Old Poc to New Poc')).toBeTruthy();
    expect(within(table).getAllByRole('columnheader').map(h => h.textContent?.trim())).toEqual(
      ['Timestamp', 'Actor', 'Action', 'Project', 'Report Date', 'Details', '']);
  });

  it('shows the ten tiles with the summary counts', async () => {
    renderPage();
    await screen.findByRole('table');
    for (const [label, n] of [['Total Logs', 9], ['POC assigned', 1], ['Created', 1], ['Cloned', 1], ['Submitted', 2], ['Withdrawn', 1], ['Approved', 1], ['Rejected', 1], ['Escalated', 1], ['Other', 0]] as const) {
      const card = (await screen.findAllByText(label)).map(e => e.closest('.nf-kpi-tile')).find(Boolean) as HTMLElement;
      expect(card.textContent).toContain(String(n));
    }
  });

  it('is read-only: no button edits or removes anything, and it only ever GETs', async () => {
    renderPage();
    await screen.findByRole('table');
    expect(screen.queryByRole('button', { name: /edit|delete|remove|save/i })).toBeNull();
    expect(vi.mocked(api.post)).not.toHaveBeenCalled();
  });

  it('asks for the newest first, eight per page', async () => {
    renderPage();
    await screen.findByRole('table');
    expect(lastList()).toMatchObject({ page: 0, size: 8, sort: 'desc' });
  });

  it('opens the detail panel on a row, marked read-only, with the report and who did it', async () => {
    renderPage();
    const table = await screen.findByRole('table');
    fireEvent.click(within(table).getByText('Resubmit').closest('tr')!);
    expect(await screen.findByText('This record is read-only and cannot be edited or deleted.')).toBeTruthy();
    expect(screen.getByText('Report ID')).toBeTruthy();
    expect(screen.getByText('Recorded as')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Close detail' }));
    await waitFor(() => expect(screen.queryByText('This record is read-only and cannot be edited or deleted.')).toBeNull());
  });
});

describe('filters', () => {
  it('sends nothing until Apply Filters, then the chosen project, action, actor and a custom date range', async () => {
    renderPage();
    await screen.findByRole('table');
    const before = calls('/admin/status-report-audit').length;
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '4' } });
    fireEvent.change(screen.getByLabelText('Action'), { target: { value: 'APPROVE' } });
    fireEvent.change(screen.getByLabelText('Actor Name'), { target: { value: ' olu ' } });
    expect(calls('/admin/status-report-audit').length).toBe(before);   // typing alone asks for nothing
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(lastList()).toMatchObject({ project: 4, action: 'APPROVE', actorName: 'olu', page: 0 }));
    await waitFor(() => expect(calls('/admin/status-report-audit/summary').at(-1)).toMatchObject({ project: 4, action: 'APPROVE', actorName: 'olu' }));

    fireEvent.change(screen.getByLabelText('Date Range'), { target: { value: 'custom' } });
    const dates = screen.getAllByLabelText('date');
    fireEvent.change(dates[0], { target: { value: '2026-12-01' } });
    fireEvent.change(dates[1], { target: { value: '2026-12-07' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(lastList()).toMatchObject({ from: '2026-12-01T00:00:00Z', to: '2026-12-07T23:59:59Z' }));
  });

  it('offers every action, Withdraw included, and the projects the server lists', async () => {
    renderPage();
    await screen.findByRole('table');
    const actions = within(screen.getByLabelText('Action')).getAllByRole('option').map(o => o.textContent);
    expect(actions).toEqual(['All Actions', 'POC assigned', 'Create report', 'Clone report', 'Submit', 'Resubmit', 'Approve', 'Reject', 'Escalate', 'Withdraw', 'Clarification', 'Other']);
    expect(within(screen.getByLabelText('Project')).getAllByRole('option').map(o => o.textContent)).toEqual(['All Projects', 'Alpha Platform', 'Beta Portal']);
  });

  it('SYNC-931: EOD lines are listed with a dash for no project, and the Type filter is sent to the server', async () => {
    listAnswer = page([entry('X1', { action: 'APPROVE', rawAction: 'EOD_APPROVED', reportType: 'EOD', reportId: null, projectId: null, projectName: null,
      periodStart: null, periodDate: '2026-12-01', details: "Asha Rao (EOD entry)" })]);
    renderPage();
    const row = (await screen.findByText('Asha Rao (EOD entry)')).closest('tr')!;
    expect(within(row).getByText('—')).toBeTruthy();                // no project on a whole-entry line
    expect(within(row).getByText('01-12-2026')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'EOD' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(lastList()).toMatchObject({ type: 'EOD' }));
    await waitFor(() => expect(calls('/admin/status-report-audit/summary').at(-1)).toMatchObject({ type: 'EOD' }));
  });

  it('Clear Filters goes back to everything', async () => {
    renderPage();
    await screen.findByRole('table');
    fireEvent.change(screen.getByLabelText('Action'), { target: { value: 'REJECT' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(lastList()).toMatchObject({ action: 'REJECT' }));
    fireEvent.click(screen.getByRole('button', { name: 'Clear Filters' }));
    await waitFor(() => expect(lastList().action).toBeUndefined());
    expect((screen.getByLabelText('Action') as HTMLSelectElement).value).toBe('');
  });

  it('the Timestamp header flips the order', async () => {
    renderPage();
    await screen.findByRole('table');
    fireEvent.click(screen.getByRole('button', { name: /Timestamp/ }));
    await waitFor(() => expect(lastList()).toMatchObject({ sort: 'asc', page: 0 }));
  });
});

describe('paging, empty and error states', () => {
  it('pages through the server pages', async () => {
    listAnswer = page([entry('E1')], { totalElements: 19, totalPages: 3 });
    renderPage();
    await screen.findByRole('table');
    expect(screen.getByText(/of 19 logs/)).toBeTruthy();
    fireEvent.click(screen.getAllByRole('button').find(b => b.querySelector('svg.lucide-chevron-right'))!);
    await waitFor(() => expect(lastList()).toMatchObject({ page: 1 }));
  });

  it('says so when nothing matches', async () => {
    listAnswer = page([]);
    renderPage();
    expect(await screen.findByText('No status report activity matches your filters.')).toBeTruthy();
  });

  it('shows a failure with Retry', async () => {
    listAnswer = Object.assign(new Error('boom'), { response: { status: 500, data: {} } });
    renderPage();
    expect(await screen.findByText('Failed to load the status report audit.')).toBeTruthy();
    listAnswer = page([entry('E1')]);
    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    expect(await screen.findByRole('table')).toBeTruthy();
  });
});

describe('reportDateOf', () => {
  it('is the day for a Daily, the week for a Weekly and a dash when it is not about a report', () => {
    expect(reportDateOf({ reportType: 'DAILY', periodStart: '2026-12-07', periodDate: '2026-12-07' })).toBe('07-12-2026');
    expect(reportDateOf({ reportType: 'WEEKLY', periodStart: '2026-11-30', periodDate: '2026-12-04' })).toBe('Week 30-11-2026 – 04-12-2026');
    expect(reportDateOf({ reportType: null, periodStart: null, periodDate: null })).toBe('—');
  });
});
