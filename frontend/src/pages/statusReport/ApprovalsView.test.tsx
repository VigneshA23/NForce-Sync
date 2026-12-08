// @vitest-environment jsdom
/**
 * The Team Lead's "Status Report Approvals" page (SYNC-705, 709; the detail pane is shared with Report Review, SYNC-706..708).
 * The API client is mocked at the HTTP layer, so what is asserted is which requests are made and what the Team Lead sees.
 * No real names or addresses: @example.test only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { ReviewRowDto } from '../../api/statusReportReview';
import StatusReportApprovalsPage from './StatusReportApprovalsPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
vi.mock('./ReportDetail', async importOriginal => ({
  ...(await importOriginal<typeof import('./ReportDetail')>()),
  // the real detail (preview, decide, Excel, History) has its own tests in ReportReviewPage.test.tsx
  ReportDetail: ({ id, canDecide, escalated }: { id: number; canDecide: boolean; escalated?: boolean }) => (
    <div data-testid="detail">report {id} · canDecide {String(canDecide)} · escalated {String(!!escalated)}</div>
  ),
}));
let leads = true;
vi.mock('../../lib/auth', () => ({
  useAuth: () => ({
    user: {
      id: 1, role: 'employee',
      capabilities: {
        leadsProjectIds: leads ? [91] : [], leadsProjectNames: leads ? ['Alpha Platform'] : [], managesProjectIds: [], managesProjectNames: [],
        hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true,
      },
    },
  }),
}));

const get = vi.mocked(api.get);
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;
const httpError = (status: number) => Object.assign(new Error('Request failed'), { response: { status, data: {} } });

const ROW = (over: Partial<ReviewRowDto> = {}): ReviewRowDto => ({
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED',
  periodDate: '2026-11-26', title: 'Daily - Alpha Platform - 26-11-2026', updatedAt: '2026-11-26T10:00:00Z', canDecide: true,
  submittedAt: '2026-11-26T10:30:00Z', escalated: false, decidedByName: null, decidedAt: null, ...over,
});

const ROWS: ReviewRowDto[] = [
  ROW(),
  ROW({ id: 8, projectId: 92, projectName: 'Beta Rollout', ownerName: 'Ravi Example', periodDate: '2026-11-25', escalated: true, submittedAt: '2026-11-23T04:30:00Z' }),
  ROW({ id: 9, state: 'APPROVED', periodDate: '2026-11-25', decidedByName: 'Lead Example', decidedAt: '2026-11-26T05:00:00Z', canDecide: false }),
  ROW({ id: 10, state: 'SENT_BACK', periodDate: '2026-10-30', decidedByName: 'Lead Example', decidedAt: '2026-10-31T05:00:00Z', canDecide: false }),
];

let rows: ReviewRowDto[];
let queueError: Error | null;
const queueCalls = () => get.mock.calls.filter(c => c[0] === '/status-reports/review').map(c => (c[1] as { params: Record<string, unknown> }).params);

function renderAt(path = '/team/status-report-approvals') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes><Route path="/team/status-report-approvals" element={<StatusReportApprovalsPage />} /></Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  leads = true;
  rows = ROWS;
  queueError = null;
  get.mockReset();
  get.mockImplementation((url: string) => (url === '/status-reports/review' ? respond(queueError ?? rows) : respond(httpError(500))));
});
afterEach(cleanup);

const tab = (re: RegExp) => screen.getByRole('tab', { name: re });

describe('who sees it', () => {
  it('a person who leads no project gets the not-authorized page', async () => {
    leads = false;
    renderAt();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });

  it('a 403 from the server shows the not-authorized page too', async () => {
    queueError = httpError(403);
    renderAt();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });
});

describe('the tabs and the cards (SYNC-705)', () => {
  it('has Pending, Approved, Rejected and All reports with counts, and starts on Pending', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(tab(/^Pending/).getAttribute('aria-selected')).toBe('true');
    expect(tab(/^Pending/).textContent).toContain('2');
    expect(tab(/^Approved/).textContent).toContain('1');
    expect(tab(/^Rejected/).textContent).toContain('1');
    expect(tab(/^All reports/).textContent).toContain('4');
    expect(within(screen.getByRole('list', { name: 'Reports' })).getAllByRole('listitem')).toHaveLength(2);
  });

  it('a card shows project, report date, POC, submitted time in IST and the hours waiting', async () => {
    renderAt();
    const card = (await screen.findByRole('list', { name: 'Reports' })).querySelectorAll('li')[0];
    expect(card.textContent).toContain('Alpha Platform');
    expect(card.textContent).toContain('Report date 26-11-2026');
    expect(card.textContent).toContain('POC Asha Example');
    expect(card.textContent).toContain('Submitted 26-11-2026, 4:00 PM IST');
    expect(card.textContent).toMatch(/Waiting (\d+h|\d+d)/);
  });

  it('an escalated report carries the "Escalated to PM" label and a plain one does not', async () => {
    renderAt();
    const items = (await screen.findByRole('list', { name: 'Reports' })).querySelectorAll('li');
    const escalated = Array.from(items).find(li => li.textContent?.includes('Beta Rollout'))!;
    const plain = Array.from(items).find(li => li.textContent?.includes('Alpha Platform'))!;
    expect(escalated.textContent).toContain('Escalated to PM');
    expect(plain.textContent).not.toContain('Escalated to PM');
  });

  it('an Escalated tab lists only the pending escalated reports, with the Team Lead name and the hours waiting; they stay in Pending too', async () => {
    rows = [...ROWS.slice(0, 1), ROW({ id: 8, projectName: 'Beta Rollout', escalated: true, approverName: 'Tara Lead', submittedAt: '2026-11-23T04:30:00Z' }), ...ROWS.slice(2)];
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(tab(/^Pending/).textContent).toContain('2');                  // unchanged: the escalated report is still pending
    expect(tab(/^Escalated/).textContent).toContain('1');
    fireEvent.click(tab(/^Escalated/));
    const items = within(screen.getByRole('list', { name: 'Reports' })).getAllByRole('listitem');
    expect(items).toHaveLength(1);
    expect(items[0].textContent).toContain('Beta Rollout');
    expect(items[0].textContent).toContain('Team Lead Tara Lead');
    expect(items[0].textContent).toMatch(/Waiting (\d+h|\d+d)/);
  });

  it('the Escalated tab says so when nothing has escalated', async () => {
    rows = [ROW()];
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.click(tab(/^Escalated/));
    expect(screen.getByText('No escalated reports')).toBeTruthy();
  });

  it('a report rejected and sent again shows its version on the card; a report never rejected shows none (SYNC-715)', async () => {
    rows = [ROW({ id: 7, versionCount: 3 }), ROW({ id: 8, projectName: 'Beta Rollout', versionCount: 1 }), ROW({ id: 9, projectName: 'Gamma Launch' })];
    renderAt();
    const items = (await screen.findByRole('list', { name: 'Reports' })).querySelectorAll('li');
    const text = (name: string) => Array.from(items).find(li => li.textContent?.includes(name))!.textContent ?? '';
    expect(text('Alpha Platform')).toContain('Version 3');
    expect(text('Beta Rollout')).not.toContain('Version');
    expect(text('Gamma Launch')).not.toContain('Version');      // an older server sends no count: treated as one
  });

  it('Approved and Rejected cards say who decided and when', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.click(tab(/^Approved/));
    expect(screen.getByRole('list', { name: 'Reports' }).textContent).toContain('Approved by Lead Example · 26-11-2026, 10:30 AM IST');
    fireEvent.click(tab(/^Rejected/));
    expect(screen.getByRole('list', { name: 'Reports' }).textContent).toContain('Rejected by Lead Example');
  });

  it('opening a card shows that report, and says whether the Team Lead may decide it and whether it escalated', async () => {
    renderAt();
    const items = (await screen.findByRole('list', { name: 'Reports' })).querySelectorAll('li');
    fireEvent.click(within(Array.from(items).find(li => li.textContent?.includes('Beta Rollout'))!).getByRole('button'));
    expect((await screen.findByTestId('detail')).textContent).toBe('report 8 · canDecide true · escalated true');
  });

  it('a link with ?report=ID opens that report directly', async () => {
    renderAt('/team/status-report-approvals?report=9');
    expect((await screen.findByTestId('detail')).textContent).toContain('report 9 · canDecide false');
  });

  it('empty views say so in the EOD wording', async () => {
    rows = [];
    renderAt();
    expect(await screen.findByText("You're all caught up")).toBeTruthy();
    fireEvent.click(tab(/^Approved/));
    expect(screen.getByText('Reports you approve will appear here.')).toBeTruthy();
    fireEvent.click(tab(/^Rejected/));
    expect(screen.getByText('Reports you reject will appear here with the reason given.')).toBeTruthy();
  });
});

describe('the filters (SYNC-705)', () => {
  it('a project filter narrows every tab and its counts, without another request', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    const before = queueCalls().length;
    fireEvent.click(screen.getByTitle('Project'));
    fireEvent.click(await screen.findByLabelText('Beta Rollout'));
    await waitFor(() => expect(within(screen.getByRole('list', { name: 'Reports' })).getAllByRole('listitem')).toHaveLength(1));
    expect(tab(/^Pending/).textContent).toContain('1');
    expect(tab(/^Approved/).textContent).toContain('0');
    expect(queueCalls().length).toBe(before);
  });

  it('search waits for a pause in typing, then asks the server', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.change(screen.getByLabelText('Search reports'), { target: { value: 'beta' } });
    await waitFor(() => expect(queueCalls().some(p => p.q === 'beta')).toBe(true));
  });

  it('a date range is sent as from / to (yyyy-MM-dd) and can be cleared', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(queueCalls().every(p => p.from === undefined && p.to === undefined)).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: /All dates/ }));
    fireEvent.click(await screen.findByText('Today'));
    await waitFor(() => expect(queueCalls().some(p => typeof p.from === 'string' && p.from === p.to)).toBe(true));
    fireEvent.click(screen.getByRole('button', { name: 'Clear date filter' }));
    await waitFor(() => expect(screen.getByRole('button', { name: /All dates/ })).toBeTruthy());
  });

  it('the State filter appears on All reports only, and narrows it', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(screen.queryByTitle('State')).toBeNull();
    fireEvent.click(tab(/^All reports/));
    fireEvent.click(screen.getByTitle('State'));
    fireEvent.click(await screen.findByLabelText('Rejected'));
    const all = await screen.findByLabelText('All reports');
    expect(all.textContent).toContain('30-10-2026');
    expect(all.textContent).not.toContain('26-11-2026');
  });
});

describe('All reports (SYNC-709)', () => {
  it('lists every submitted report by project, then month, then date, newest first, with state and decider', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.click(tab(/^All reports/));
    const all = await screen.findByLabelText('All reports');
    const sections = within(all).getAllByRole('region');
    expect(sections.map(s => s.getAttribute('aria-label'))).toEqual(['Alpha Platform', 'Beta Rollout']);
    const alpha = within(sections[0]);
    expect(alpha.getByRole('list', { name: 'Alpha Platform November 2026' })).toBeTruthy();
    expect(alpha.getByRole('list', { name: 'Alpha Platform October 2026' })).toBeTruthy();
    const november = alpha.getByRole('list', { name: 'Alpha Platform November 2026' });
    const days = within(november).getAllByRole('listitem').map(li => li.querySelector('span')?.textContent);
    expect(days).toEqual(['26-11-2026', '25-11-2026']);
    expect(november.textContent).toContain('Approved by Lead Example');
    expect(alpha.getByRole('list', { name: 'Alpha Platform October 2026' }).textContent).toContain('Rejected by Lead Example');
  });

  it('never asks for drafts and shows none: the queue it reads has no draft state', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(queueCalls().every(p => p.state === undefined)).toBe(true);
    fireEvent.click(tab(/^All reports/));
    expect((await screen.findByLabelText('All reports')).textContent).not.toMatch(/Draft/);
  });
});
