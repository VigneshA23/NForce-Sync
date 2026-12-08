// @vitest-environment jsdom
/**
 * The native Report Review page (P5). The API client is mocked at the HTTP layer (real react-query hooks and the real preview run), so
 * what is asserted is which requests are made and what the reviewer sees and can do. No real names or addresses: @example.test only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { ReportDto } from '../../api/statusReport';
import type { ReviewRowDto } from '../../api/statusReportReview';
import ReportReviewPage from './ReportReviewPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;

const BODY = {
  projectId: 91, sprint: '3', sprintStart: '2026-11-02', sprintEnd: '2026-11-27', date: '2026-11-26',
  preparedBy: 'Asha Example', reviewedBy: 'Lead Example', status: 'Green',
  summary: '<b>Summary</b> text & <script>x</script>', scope: 'Scope text', devSummary: 'Dev text', qaSummary: 'QA text',
  tests: [{ module: 'Login', planned: '10', executed: '8', passed: '6', failed: '1', blocked: '1', remarks: 'ok' }],
  defects: { raised: '2', closed: '1', open: '3', critHigh: '1', comments: 'c' },
  blockers: [], plan: ['Continue'],
};

const ROW = (over: Partial<ReviewRowDto> = {}): ReviewRowDto => ({
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED',
  periodDate: '2026-11-26', title: 'Alpha Platform — 26 Nov', updatedAt: '2026-11-26T10:00:00Z', canDecide: true, ...over,
});

const REPORT = (over: Partial<ReportDto> = {}): ReportDto => ({
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', ownedByMe: false, state: 'SUBMITTED',
  title: 'Alpha Platform — 26 Nov', version: 3, superseded: false, editable: false, readOnlyReason: 'LOCKED', body: BODY,
  reviewComment: null, submittedAt: '2026-11-26T12:00:00Z', decidedAt: null, decidedByName: null, updatedAt: '2026-11-26T12:00:00Z', ...over,
});

const ROWS: ReviewRowDto[] = [
  ROW(),
  ROW({ id: 8, projectId: 92, projectName: 'Beta Rollout', ownerName: 'Ravi Example', title: 'Beta Rollout — 26 Nov' }),
  ROW({ id: 9, state: 'APPROVED', title: 'Alpha Platform — 25 Nov', periodDate: '2026-11-25' }),
  ROW({ id: 10, state: 'SENT_BACK', projectId: 92, projectName: 'Beta Rollout', title: 'Beta Rollout — 25 Nov', periodDate: '2026-11-25' }),
];

type Params = { state?: string; projectId?: number; q?: string };
let rows: ReviewRowDto[];
let queueError: Error | null;
let reports: Record<number, unknown>;
let posts: Record<string, () => unknown>;

/** A tiny stand-in for the server's filtering, so the page's filters are tested by what it asks for AND what it then shows. */
function queue(params: Params | undefined): ReviewRowDto[] {
  const p = params ?? {};
  return rows.filter(r => (!p.state || r.state === p.state) && (p.projectId === undefined || r.projectId === p.projectId)
    && (!p.q || r.title.toLowerCase().includes(p.q.toLowerCase()) || r.ownerName.toLowerCase().includes(p.q.toLowerCase())));
}

const queueCalls = () => get.mock.calls.filter(c => c[0] === '/status-reports/review').map(c => (c[1] as { params: Params }).params);

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname + l.search}</div>; }

function renderAt(path = '/report-review') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/report-review" element={<><ReportReviewPage /><Where /></>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  rows = ROWS;
  queueError = null;
  reports = {
    7: REPORT(), 8: REPORT({ id: 8, projectId: 92, projectName: 'Beta Rollout', title: 'Beta Rollout — 26 Nov' }),
    9: REPORT({ id: 9, state: 'APPROVED', decidedByName: 'Pat Example', decidedAt: '2026-11-27T09:00:00Z', title: 'Alpha Platform — 25 Nov' }),
    10: REPORT({ id: 10, state: 'SENT_BACK', decidedByName: 'Pat Example', decidedAt: '2026-11-27T09:30:00Z', reviewComment: 'Add the QA numbers.', title: 'Beta Rollout — 25 Nov' }),
  };
  posts = { approve: () => undefined, 'send-back': () => undefined };
  get.mockReset(); post.mockReset();
  get.mockImplementation((url: string, config?: unknown) => {
    if (url === '/status-reports/review') return respond(queueError ?? queue((config as { params?: Params })?.params));
    const m = /^\/status-reports\/(\d+)$/.exec(url);
    if (m) return respond(reports[Number(m[1])] ?? httpError(404));
    return respond(httpError(500));
  });
  post.mockImplementation((url: string) => {
    const key = Object.keys(posts).find(k => url.endsWith(`/${k}`));
    return respond(key ? posts[key]() : httpError(500));
  });
});
afterEach(cleanup);

const queueList = () => screen.getByRole('list', { name: 'Reports' });
const rowTitles = () => within(queueList()).getAllByRole('listitem').map(li => li.querySelector('span')?.textContent);
const chip = (re: RegExp) => within(screen.getByRole('group', { name: 'Show reports' })).getByRole('button', { name: re });

describe('the queue', () => {
  it('starts on "Waiting for approval", asks the server for that, and shows the counts of everything the person may see', async () => {
    renderAt();
    await waitFor(() => expect(rowTitles()).toEqual(['Alpha Platform — 26 Nov', 'Beta Rollout — 26 Nov']));
    expect(queueCalls()).toContainEqual({ state: 'SUBMITTED' });
    expect(queueCalls()).toContainEqual({});                       // the unfiltered call that feeds the counts and the project choices
    expect(chip(/Waiting for approval/).getAttribute('aria-pressed')).toBe('true');
    expect(chip(/Waiting for approval/).textContent).toContain('2');
    expect(chip(/^Approved/).textContent).toContain('1');
    expect(chip(/^Sent back/).textContent).toContain('1');
    expect(chip(/^All/).textContent).toContain('4');
    expect(screen.getByText('Select a report')).toBeTruthy();
  });

  it('the state filter asks the server again and shows the other states', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.click(chip(/^Approved/));
    await waitFor(() => expect(rowTitles()).toEqual(['Alpha Platform — 25 Nov']));
    expect(queueCalls()).toContainEqual({ state: 'APPROVED' });
    fireEvent.click(chip(/^Sent back/));
    await waitFor(() => expect(rowTitles()).toEqual(['Beta Rollout — 25 Nov']));
    fireEvent.click(chip(/^All/));
    await waitFor(() => expect(rowTitles()).toHaveLength(4));
  });

  it('the project filter appears when there is more than one project and narrows the list', async () => {
    renderAt();
    const select = (await screen.findByLabelText('Project')) as HTMLSelectElement;
    expect(Array.from(select.options).map(o => o.textContent)).toEqual(['All projects', 'Alpha Platform', 'Beta Rollout']);
    fireEvent.change(select, { target: { value: '92' } });
    await waitFor(() => expect(rowTitles()).toEqual(['Beta Rollout — 26 Nov']));
    expect(queueCalls()).toContainEqual({ state: 'SUBMITTED', projectId: 92 });
    fireEvent.change(select, { target: { value: '' } });
    await waitFor(() => expect(rowTitles()).toHaveLength(2));
  });

  it('there is no project filter for a reviewer with one project', async () => {
    rows = ROWS.filter(r => r.projectId === 91);
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(screen.queryByLabelText('Project')).toBeNull();
  });

  it('search waits for a pause in typing, then asks the server, and says so when nothing matches', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    const box = screen.getByLabelText('Search reports');
    fireEvent.change(box, { target: { value: 'ravi' } });
    expect(queueCalls().some(p => p.q === 'ravi')).toBe(false);                    // not yet: the pause has not passed
    await waitFor(() => expect(queueCalls()).toContainEqual({ state: 'SUBMITTED', q: 'ravi' }));
    await waitFor(() => expect(rowTitles()).toEqual(['Beta Rollout — 26 Nov']));
    fireEvent.change(box, { target: { value: 'zzzz' } });
    expect(await screen.findByText('No reports match')).toBeTruthy();
  });

  it('an empty view says so, and a failed load offers Retry', async () => {
    rows = [];
    renderAt();
    expect(await screen.findByText('Nothing here')).toBeTruthy();
    cleanup();
    queueError = httpError(500, { error: 'Boom' });
    renderAt();
    expect(await screen.findByText("Couldn't load the reports")).toBeTruthy();
    queueError = null; rows = ROWS;
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByRole('list', { name: 'Reports' });
  });

  it('403 on the queue shows the ordinary not-authorized page', async () => {
    queueError = httpError(403, { error: 'Forbidden' });
    renderAt();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });
});

describe('opening a report', () => {
  it('a click opens it (?report=ID) and shows it as plain text with the same read-only preview as the filer\'s', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    fireEvent.click(within(queueList()).getByText('Beta Rollout — 26 Nov'));
    await waitFor(() => expect(screen.getByTestId('where').textContent).toBe('/report-review?report=8'));
    expect(await screen.findByRole('heading', { name: 'Details' })).toBeTruthy();
    expect(get.mock.calls.some(c => c[0] === '/status-reports/8')).toBe(true);
  });

  it('?report=ID opens that report at once, starts the list on All, and marks the open row', async () => {
    renderAt('/report-review?report=9');
    expect(await screen.findByText('Approved by Pat Example', { exact: false })).toBeTruthy();
    await waitFor(() => expect(rowTitles()).toHaveLength(4));
    expect(queueCalls()).toContainEqual({});
    expect(chip(/^All/).getAttribute('aria-pressed')).toBe('true');
    const open = within(queueList()).getAllByRole('button').find(b => b.getAttribute('aria-current') === 'true');
    expect(open?.textContent).toContain('Alpha Platform — 25 Nov');
  });

  it('report text is never read as markup', async () => {
    renderAt('/report-review?report=7');
    expect(await screen.findByText('<b>Summary</b> text & <script>x</script>')).toBeTruthy();
    expect(document.querySelector('script')).toBeNull();
    expect(document.querySelector('b')).toBeNull();
  });

  it('a bad ?report value (not a positive whole number) opens nothing', async () => {
    for (const bad of ['abc', '0', '-3', '1.5', '']) {
      renderAt(`/report-review?report=${bad}`);
      expect(await screen.findByText('Select a report')).toBeTruthy();
      cleanup();
    }
    expect(get.mock.calls.some(c => /^\/status-reports\/\d+$/.test(String(c[0])))).toBe(false);
  });

  it('a report that is gone (404) or not allowed (403) is said in words', async () => {
    renderAt('/report-review?report=404');
    expect(await screen.findByText('Report not found')).toBeTruthy();
    cleanup();
    reports[403] = httpError(403);
    renderAt('/report-review?report=403');
    expect(await screen.findByText('You cannot see this report')).toBeTruthy();
  });

  it('shows who decided and the comment: approved', async () => {
    renderAt('/report-review?report=9');
    expect(await screen.findByText(/Approved by Pat Example on/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();     // decided: nothing left to do
  });

  it('shows who decided and the comment: sent back', async () => {
    renderAt('/report-review?report=10');
    expect(await screen.findByText(/Sent back by Pat Example on/)).toBeTruthy();
    expect(screen.getByText('Sent back with this comment')).toBeTruthy();
    expect(screen.getByText('Add the QA numbers.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Send back' })).toBeNull();
  });

  it('a replaced report cannot be decided', async () => {
    reports[7] = REPORT({ superseded: true });
    renderAt('/report-review?report=7');
    expect(await screen.findByText(/replaced by a newer report/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });
});

describe('a person who cannot decide reads only (Admin, Super Admin and Team Lead unless they are that project\'s PM)', () => {
  it('sees the report and the explanation but no Approve or Send back', async () => {
    rows = ROWS.map(r => ({ ...r, canDecide: false }));
    renderAt('/report-review?report=7');
    expect(await screen.findByRole('heading', { name: 'Details' })).toBeTruthy();
    expect(screen.getByText(/Read-only: you can read this report, but only the project's Project Manager can approve it or send it back/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Send back' })).toBeNull();
    // and nothing here edits or deletes a report either
    expect(screen.queryAllByRole('button', { name: /^(edit|delete|reject|submit)\b/i })).toHaveLength(0);
  });

  it('says once, at the top of the page, that the queue is read-only when none of its reports can be decided', async () => {
    rows = ROWS.map(r => ({ ...r, canDecide: false }));
    renderAt('/report-review');
    expect(await screen.findByText(/Read-only access: you can view these reports, but only each project's Project Manager can approve them or send them back/)).toBeTruthy();
  });

  it('shows no such banner to the project\'s PM, who can decide', async () => {
    renderAt('/report-review');
    await screen.findByRole('heading', { name: 'Report Review' });
    await screen.findAllByRole('button', { name: /Waiting for approval/ });
    expect(screen.queryByText(/Read-only access/)).toBeNull();
  });

  it('an Admin who is the PM of only some projects still sees Approve and Send back on those rows only', async () => {
    rows = ROWS.map((r, i) => ({ ...r, canDecide: i === 0 }));
    renderAt('/report-review?report=' + ROWS[0].id);
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeTruthy();
    expect(screen.queryByText(/Read-only access/)).toBeNull();                     // some rows are decidable: no page-wide banner
  });
});

describe('Approve', () => {
  async function openWaiting() {
    renderAt('/report-review?report=7');
    return screen.findByRole('button', { name: 'Approve' });
  }

  it('asks first, with focus on Cancel, and sends nothing until confirmed', async () => {
    fireEvent.click(await openWaiting());
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Approve this report?')).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    expect(post).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(post).not.toHaveBeenCalled();
  });

  it('confirming approves with the version that was read, says so, and loads the report again', async () => {
    fireEvent.click(await openWaiting());
    const dialog = await screen.findByRole('dialog');
    reports[7] = REPORT({ state: 'APPROVED', version: 4, decidedByName: 'Pat Example', decidedAt: '2026-11-27T09:00:00Z' });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/approve', { expectedVersion: 3 }));
    expect((await screen.findByText('Report approved.'))).toBeTruthy();
    expect(await screen.findByText(/Approved by Pat Example on/)).toBeTruthy();
  });

  it('403: says the person cannot decide it and removes the buttons', async () => {
    posts.approve = () => httpError(403, { error: 'Only the project manager can decide this.' });
    fireEvent.click(await openWaiting());
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Approve' }));
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('You cannot decide this report.');
    expect(alert.textContent).toContain('Only the project manager can decide this.');
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('409 (changed meanwhile): shows the server\'s message, closes the dialog and loads the latest version', async () => {
    posts.approve = () => httpError(409, { error: 'This report was changed since you opened it.', reason: 'STALE_VERSION' });
    fireEvent.click(await openWaiting());
    const before = get.mock.calls.filter(c => c[0] === '/status-reports/7').length;
    reports[7] = REPORT({ state: 'SENT_BACK', version: 5, decidedByName: 'Pat Example', decidedAt: '2026-11-27T09:30:00Z', reviewComment: 'Fix it.' });
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Approve' }));
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('This report was changed since you opened it.');
    expect(alert.textContent).toContain('The latest version is shown below.');
    await waitFor(() => expect(get.mock.calls.filter(c => c[0] === '/status-reports/7').length).toBeGreaterThan(before));
    expect(await screen.findByText(/Sent back by Pat Example on/)).toBeTruthy();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('409 with a state mismatch (already decided by someone else) reads the same way', async () => {
    posts.approve = () => httpError(409, { error: 'This report is not waiting for approval.', reason: 'BAD_STATE' });
    fireEvent.click(await openWaiting());
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Approve' }));
    expect((await screen.findByRole('alert')).textContent).toContain('This report is not waiting for approval.');
  });
});

describe('Send back', () => {
  async function openDialog() {
    renderAt('/report-review?report=7');
    fireEvent.click(await screen.findByRole('button', { name: 'Send back' }));
    return screen.findByRole('dialog');
  }
  const confirm = (dialog: HTMLElement) => fireEvent.click(within(dialog).getByRole('button', { name: 'Send back' }));

  it('asks first, with focus on Cancel and a comment box that is marked required', async () => {
    const dialog = await openDialog();
    expect(within(dialog).getByText('Send this report back?')).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    expect(within(dialog).getByLabelText(/Comment for the filer \(required\)/)).toBeTruthy();
    expect(within(dialog).getByText('0 / 1000')).toBeTruthy();
  });

  it('a comment is required: an empty or blank one is refused here and nothing is sent', async () => {
    const dialog = await openDialog();
    confirm(dialog);
    expect((await within(dialog).findByRole('alert')).textContent).toContain('a comment is required');
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: '   \n  ' } });
    confirm(dialog);
    expect(within(dialog).getByRole('alert').textContent).toContain('a comment is required');
    expect(post).not.toHaveBeenCalled();
  });

  it('more than 1000 characters is refused here (the count turns to the warning) and nothing is sent', async () => {
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'x'.repeat(1001) } });
    expect(within(dialog).getByText('1001 / 1000')).toBeTruthy();
    confirm(dialog);
    expect(within(dialog).getByRole('alert').textContent).toContain('too long (max 1000 characters)');
    expect(post).not.toHaveBeenCalled();
  });

  it('exactly 1000 characters is accepted; the comment is sent trimmed with the version that was read', async () => {
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: `  ${'y'.repeat(1000)}  ` } });
    confirm(dialog);
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/send-back', { expectedVersion: 3, comment: 'y'.repeat(1000) }));
    expect(await screen.findByText('Report sent back.')).toBeTruthy();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('typing again clears the message', async () => {
    const dialog = await openDialog();
    confirm(dialog);
    await within(dialog).findByRole('alert');
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'Add the QA numbers.' } });
    expect(within(dialog).queryByRole('alert')).toBeNull();
  });

  it('422 from the server: its message appears in the dialog, which stays open with the typed comment', async () => {
    posts['send-back'] = () => httpError(422, { error: 'The comment must be at most 1000 characters.', reason: 'VALIDATION' });
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'Add the QA numbers.' } });
    confirm(dialog);
    expect((await within(dialog).findByRole('alert')).textContent).toContain('The comment must be at most 1000 characters.');
    expect((within(dialog).getByLabelText(/Comment for the filer/) as HTMLTextAreaElement).value).toBe('Add the QA numbers.');
  });

  it('403: a clear message and the buttons are gone', async () => {
    posts['send-back'] = () => httpError(403, { error: 'Not your project.' });
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'Add the QA numbers.' } });
    confirm(dialog);
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('You cannot decide this report.');
    expect(alert.textContent).toContain('Not your project.');
    expect(screen.queryByRole('button', { name: 'Send back' })).toBeNull();
  });

  it('409: refreshes with the server\'s message', async () => {
    posts['send-back'] = () => httpError(409, { error: 'This report was changed since you opened it.', reason: 'STALE_VERSION' });
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'Add the QA numbers.' } });
    const before = get.mock.calls.filter(c => c[0] === '/status-reports/7').length;
    confirm(dialog);
    expect((await screen.findByRole('alert')).textContent).toContain('The latest version is shown below.');
    await waitFor(() => expect(get.mock.calls.filter(c => c[0] === '/status-reports/7').length).toBeGreaterThan(before));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('Cancel closes and forgets the comment', async () => {
    const dialog = await openDialog();
    fireEvent.change(within(dialog).getByLabelText(/Comment for the filer/), { target: { value: 'half typed' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    fireEvent.click(screen.getByRole('button', { name: 'Send back' }));
    expect((within(await screen.findByRole('dialog')).getByLabelText(/Comment for the filer/) as HTMLTextAreaElement).value).toBe('');
    expect(post).not.toHaveBeenCalled();
  });
});

describe('the 500-row cap of the queue', () => {
  const many = (n: number): ReviewRowDto[] => Array.from({ length: n }, (_v, i) => ROW({ id: 1000 + i, title: `Report ${i}` }));

  it('a queue that is exactly as long as the server\'s limit shows the note (the only sign the list may be cut off)', async () => {
    rows = many(500);
    renderAt();
    expect(await screen.findByText('Showing the first 500 reports; counts and the project list may be incomplete.')).toBeTruthy();
    expect(screen.getByRole('note').textContent).toContain('500');
  });

  it('a shorter queue shows no note', async () => {
    rows = many(499);
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(screen.queryByText(/Showing the first 500 reports/)).toBeNull();
  });

  it('the usual small queue shows no note either', async () => {
    renderAt();
    await screen.findByRole('list', { name: 'Reports' });
    expect(screen.queryByText(/Showing the first/)).toBeNull();
  });
});

describe('times are days in the business zone, not the browser\'s or UTC', () => {
  it('submitted 20:00 UTC on 26 Nov is 27 Nov in India: the page says 27-11-2026', async () => {
    reports[7] = REPORT({ submittedAt: '2026-11-26T20:00:00Z', businessZone: 'Asia/Kolkata' });
    renderAt('/report-review?report=7');
    expect(await screen.findByText(/submitted 27-11-2026/)).toBeTruthy();
    expect(screen.queryByText(/submitted 26-11-2026/)).toBeNull();
  });

  it('decided 19:00 UTC on 26 Nov (00:30 on the 27th in India): approved on 27-11-2026, sent back likewise', async () => {
    reports[9] = REPORT({ id: 9, state: 'APPROVED', decidedByName: 'Pat Example', decidedAt: '2026-11-26T19:00:00Z', businessZone: 'Asia/Kolkata' });
    renderAt('/report-review?report=9');
    expect(await screen.findByText('Approved by Pat Example on 27-11-2026.')).toBeTruthy();
    cleanup();
    reports[10] = REPORT({ id: 10, state: 'SENT_BACK', decidedByName: 'Pat Example', decidedAt: '2026-11-26T19:00:00Z', reviewComment: 'Fix it.', businessZone: 'Asia/Kolkata' });
    renderAt('/report-review?report=10');
    expect(await screen.findByText('Sent back by Pat Example on 27-11-2026.')).toBeTruthy();
  });

  it('the zone the server names wins over the browser: 03:00 UTC on 27 Nov in Los Angeles is still 26 Nov', async () => {
    reports[9] = REPORT({ id: 9, state: 'APPROVED', decidedByName: 'Pat Example', decidedAt: '2026-11-27T03:00:00Z', businessZone: 'America/Los_Angeles' });
    renderAt('/report-review?report=9');
    expect(await screen.findByText('Approved by Pat Example on 26-11-2026.')).toBeTruthy();
  });
});

describe('the read-only view (view=1, from the Team Lead and PM Status Reports pages)', () => {
  it('shows the report with its Excel download but no queue, no Approve and no Send back, even to someone who could decide', async () => {
    renderAt('/report-review?report=7&view=1');
    expect(await screen.findByText('Alpha Platform — 26 Nov')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Download Excel' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Send back' })).toBeNull();
    expect(screen.queryByRole('list', { name: 'Reports' })).toBeNull();
    expect(queueCalls()).toEqual([]);                               // the queue is not even requested
  });

  it('the Excel button asks for that report as a file', async () => {
    get.mockImplementation((url: string) => {
      if (url === '/status-reports/7') return respond(reports[7]);
      if (url === '/status-reports/7/excel') return Promise.resolve({ data: new Blob(['x']), headers: {} }) as never;
      return respond(httpError(500));
    });
    renderAt('/report-review?report=7&view=1');
    fireEvent.click(await screen.findByRole('button', { name: 'Download Excel' }));
    await waitFor(() => expect(get).toHaveBeenCalledWith('/status-reports/7/excel', { responseType: 'blob' }));
  });

  it('another project\'s report (403) is a clear message, not the report', async () => {
    reports[7] = httpError(403);
    renderAt('/report-review?report=7&view=1');
    expect(await screen.findByText('You cannot see this report')).toBeTruthy();
  });

  it('without view=1 the same report still shows Approve and Send back to the person who may decide', async () => {
    renderAt('/report-review?report=7');
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeTruthy();
  });
});
