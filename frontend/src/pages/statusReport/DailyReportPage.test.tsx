// @vitest-environment jsdom
/**
 * The Daily Report form. The API client is mocked at the HTTP layer (real react-query hooks and the real validator run), so what is
 * asserted is which requests are made and what the person sees and can do. No real names or addresses: @example.test only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { BoardDto, ReportContextDto, ReportDto } from '../../api/statusReport';
import DailyReportPage from './DailyReportPage';

vi.mock('../../components/DatePicker', async () => import('../../lib/testStubs/DatePickerStub'));  // the real calendar has its own tests
vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }));
vi.mock('../../lib/auth', () => ({
  useAuth: () => ({
    user: {
      id: 5, name: 'Asha Example', role: 'employee', email: 'asha@example.test',
      capabilities: { leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [], hasDirectReports: false, eodForm: 'PROJECT_GROUPED', submitsEod: true, pocProjectIds: [91] },
    },
  }),
}));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);
const put = vi.mocked(api.put);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;

const BOARD: BoardDto = {
  today: '2026-11-27', workingDay: true, counts: {},
  projects: [{ projectId: 91, projectName: 'Alpha Platform', canFile: true, reportingFrom: '2026-11-01', days: [], missing: [], nextRequired: '2026-11-05' }],
};

const VALID_BODY = {
  projectId: 91, sprint: '3', sprintStart: '2026-11-02', sprintEnd: '2026-11-27', date: '2026-11-26',
  preparedBy: 'Asha Example', reviewedBy: 'Lead Example', status: 'Green',
  summary: 'Summary text', scope: 'Scope text', devSummary: 'Dev text', qaSummary: 'QA text',
  tests: [{ module: 'Login', planned: '10', executed: '8', passed: '6', failed: '1', blocked: '1', remarks: 'ok' }],
  defects: { raised: '2', closed: '1', open: '3', critHigh: '1', comments: 'c' },
  blockers: [], plan: ['Continue'],
};

const REPORT = (over: Partial<ReportDto> = {}): ReportDto => ({
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', ownedByMe: true, state: 'DRAFT',
  title: 'Alpha Platform — 26 Nov', version: 3, superseded: false, editable: true, readOnlyReason: null,
  body: VALID_BODY, reviewComment: null, submittedAt: null, decidedAt: null, decidedByName: null, updatedAt: '2026-11-26T10:00:00Z', ...over,
});

const CONTEXT: ReportContextDto = {
  projectId: 91, projectName: 'Alpha Platform', preparedBy: 'Asha Example', reviewedBy: 'Lead Example',
  sprints: [{ number: 3, startDate: '2026-11-02', endDate: '2026-11-27' }, { number: 4, startDate: '2026-11-30', endDate: '2026-12-11' }],
};

let contextAnswer: unknown;
let boardAnswer: unknown;
let reports: Record<number, unknown>;
let posts: Record<string, () => unknown>;

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname}</div>; }

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/status-report" element={<Where />} />
          <Route path="/status-report/new" element={<DailyReportPage />} />
          <Route path="/status-report/:id" element={<DailyReportPage />} />
          <Route path="/elsewhere" element={<div data-testid="elsewhere">elsewhere</div>} />
        </Routes>
        <Link to="/elsewhere">Go elsewhere</Link>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  boardAnswer = BOARD;
  contextAnswer = CONTEXT;
  reports = { 7: REPORT() };
  posts = { 'rules-check': () => ({ ok: true, issues: [], today: '2026-11-27' }) };
  get.mockReset(); post.mockReset(); put.mockReset();
  get.mockImplementation((url: string) => {
    if (url === '/status-reports/board') return respond(boardAnswer);
    if (url === '/status-reports/context') return respond(contextAnswer);
    const m = /^\/status-reports\/(\d+)$/.exec(url);
    if (m) return respond(reports[Number(m[1])] ?? httpError(404));
    return respond(httpError(500));
  });
  post.mockImplementation((url: string) => {
    const key = Object.keys(posts).find(k => url.includes(k));
    return respond(key ? posts[key]() : httpError(500));
  });
});
afterEach(cleanup);

const label = (re: RegExp | string) => screen.getByLabelText(re) as HTMLInputElement;
const type = (el: HTMLElement, value: string) => fireEvent.change(el, { target: { value } });
const button = (name: RegExp | string) => screen.getByRole('button', { name });
const lastCall = (m: typeof post | typeof put, part: string) => [...m.mock.calls].reverse().find(c => String(c[0]).includes(part));

describe('a new report', () => {
  it('starts with Prepared by and Reviewed by filled in by the server and read-only, the only project and the next day owed', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('Lead Example'));
    expect(label(/^Prepared by/).value).toBe('Asha Example');
    expect(label(/^Prepared by/).readOnly).toBe(true);
    expect(label(/^Reviewed by/).readOnly).toBe(true);
    type(label(/^Prepared by/), 'Someone Else Example');
    type(label(/^Reviewed by/), 'Another Person Example');
    expect(label(/^Prepared by/).value).toBe('Asha Example');
    expect(label(/^Reviewed by/).value).toBe('Lead Example');
    expect((screen.getByLabelText('Project') as HTMLSelectElement).value).toBe('91');
    expect(label('Date').value).toBe('');   // the Date starts empty; the reporter picks the day
    expect(get).toHaveBeenCalledWith('/status-reports/context', { params: { projectId: 91 } });
  });

  it('the auto-filled names are not an unsaved change', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('Lead Example'));
    fireEvent.click(screen.getByText('Go elsewhere'));
    expect(await screen.findByTestId('elsewhere')).toBeTruthy();   // not held back by an "unsaved changes" question
  });

  it('typing a sprint number that is in the sprint plan fills the planned dates; one that is not empties them (they are never typed)', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('Lead Example'));
    type(label(/^Sprint number/), '4');
    expect(label('Sprint start').value).toBe('2026-11-30');
    expect(label('Sprint end').value).toBe('2026-12-11');
    type(label(/^Sprint number/), '9');                      // not planned: no dates
    expect(label('Sprint start').value).toBe('');
    expect(label('Sprint end').value).toBe('');
  });

  it('still works when the context cannot be loaded: the person can keep filling in, and the server sets the names on save', async () => {
    contextAnswer = httpError(500);
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Sprint number/), '4');
    expect(label(/^Sprint number/).value).toBe('4');
    expect(label('Sprint start').value).toBe('');            // no plan to fill from
  });

  it('takes the project and date from the address when given', async () => {
    renderAt('/status-report/new?projectId=91&date=2026-11-12');
    await screen.findByRole('heading', { name: 'Details' });
    expect(label('Date').value).toBe('2026-11-12');
  });

  it('a fresh form shows no red messages and no summary box; after a failed Submit every missing field says so under itself, in plain words', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('Lead Example'));
    expect(screen.queryByText(/is required/)).toBeNull();                              // nothing alarming before the person tries to submit
    expect(screen.queryByRole('region', { name: 'To fix before submitting' })).toBeNull();
    expect(screen.queryByText(/Finish \d+ more section/)).toBeNull();

    fireEvent.click(button('Submit for approval'));
    expect((await screen.findByRole('alert')).textContent)
      .toBe('22 fields need your attention before this report can be submitted. Please complete the fields marked in red below.');
    // under the field itself, without the "(Test execution, Row 1)" tails
    for (const msg of ['Date is required', 'Sprint number is required', 'Sprint start is required', 'Sprint end is required', "Today's status is required",
      'Summary is required', 'Scope is required', 'Dev Summary is required', 'QA Summary is required',
      'Raised today is required', 'Closed today is required', 'Open now is required', 'Critical / High open is required', 'Comments is required',
      'Plan for tomorrow: add at least one item']) {
      expect(screen.getAllByText(msg, { selector: 'div' }).length, msg).toBeGreaterThan(0);
    }
    expect(screen.queryByText(/\(Test execution, Row 1\)/)).toBeNull();
    expect(screen.queryByText(/\(Defects raised today, Count\)/)).toBeNull();
    // a table row gets ONE line, not one per cell
    expect(screen.getByText('Row 1: every column is required.')).toBeTruthy();
    expect(screen.queryByText('Planned is required')).toBeNull();
  });

  it('a field is marked with the error as soon as it is left, and the message goes away when it is filled in', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    const scope = screen.getByLabelText(/^Scope/, { selector: 'textarea' }) as HTMLTextAreaElement;
    expect(screen.queryByText('Scope is required')).toBeNull();
    fireEvent.blur(scope);
    expect(screen.getByText('Scope is required')).toBeTruthy();
    expect(scope.getAttribute('aria-invalid')).toBe('true');
    type(scope, 'The scope of this sprint');
    expect(screen.queryByText('Scope is required')).toBeNull();
  });

  it('mandatory fields carry a red asterisk (drawn by CSS, so the label text is unchanged); automatic and optional ones do not', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    const star = (name: RegExp | string) => ((label(name) as HTMLInputElement).labels?.[0] as HTMLElement).classList.contains('nf-required');
    for (const name of ['Project', /^Sprint number/, 'Sprint start', 'Sprint end', 'Date', /^Today's status/, /^Raised today/, /^Closed today/, /^Open now/, /^Critical \/ High open/, /^Comments/]) {
      expect(star(name), String(name)).toBe(true);
    }
    for (const name of [/^Summary/, /^Scope/, /^Dev Summary/, /^QA Summary/]) {
      expect(((screen.getByLabelText(name, { selector: 'textarea' }) as HTMLTextAreaElement).labels?.[0] as HTMLElement).classList.contains('nf-required')).toBe(true);
    }
    expect(star(/^Prepared by/)).toBe(false);                 // filled in by the server
    expect(star(/^Reviewed by/)).toBe(false);
    expect(screen.getByRole('heading', { name: 'Plan for tomorrow' }).classList.contains('nf-required')).toBe(true);
    expect(screen.getByRole('heading', { name: 'Blockers' }).classList.contains('nf-required')).toBe(false);   // optional
    for (const h of ['Module', 'Planned', 'Executed', 'Passed', 'Failed', 'Blocked', 'Remarks']) {
      expect(screen.getByRole('columnheader', { name: h }).classList.contains('nf-required'), h).toBe(true);
    }
    expect(screen.getByTestId('required-legend').textContent).toContain('Fields marked * are required.');
    expect(label(/^Sprint number/).getAttribute('aria-required')).toBe('true');
    expect(label(/^Prepared by/).getAttribute('aria-required')).toBeNull();
    expect(label(/^Sprint number/).labels?.[0].textContent).toBe('Sprint number (such as 3)');   // the asterisk is not part of the text
  });
  it('shows no field error until a field is left, then shows it', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByText('Sprint number is required', { selector: 'div' })).toBeNull();
    fireEvent.blur(label(/^Sprint number/));
    expect(screen.getByText('Sprint number is required', { selector: 'div' })).toBeTruthy();
    expect(label(/^Sprint number/).getAttribute('aria-invalid')).toBe('true');
  });


  it('test totals and "x% of planned executed" follow the rows', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Test execution' });
    type(screen.getByLabelText('Planned, row 1'), '10');
    type(screen.getByLabelText('Executed, row 1'), '8');
    fireEvent.click(button('Add row'));
    type(screen.getByLabelText('Planned, row 2'), '10');
    type(screen.getByLabelText('Executed, row 2'), '7');
    type(screen.getByLabelText('Passed, row 2'), 'abc');     // an invalid cell adds nothing
    const total = (k: string) => document.querySelector(`[data-total="${k}"]`)!.textContent;
    expect([total('planned'), total('executed'), total('passed')]).toEqual(['20', '15', '0']);
    expect(screen.getByTestId('executed-percent').textContent).toBe('75% of planned executed');
  });

  it('Save draft creates the report with what was typed and opens it', async () => {
    posts.status = () => ({ id: 555, version: 0, issues: [] });
    posts['/status-reports'] = () => ({ id: 555, version: 0, issues: [] });
    reports[555] = REPORT({ id: 555, version: 0 });
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Sprint number/), '3');
    type(label('Date'), '2026-11-05');
    fireEvent.click(button('Save draft'));
    await waitFor(() => expect(lastCall(post, '/status-reports')).toBeTruthy());
    const call = post.mock.calls.find(c => c[0] === '/status-reports')!;
    expect(call[1]).toMatchObject({ projectId: 91, sprint: '3', preparedBy: 'Asha Example', date: '2026-11-05' });
    expect(await screen.findByText('Alpha Platform — 26 Nov')).toBeTruthy();   // the saved report is open now (its title)
    expect(get).toHaveBeenCalledWith('/status-reports/555');
  });

  it('Submit with things left to fix does not ask to confirm: it says how many and focuses the first one', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('Lead Example'));
    fireEvent.click(button('Submit for approval'));
    expect((await screen.findByRole('alert')).textContent)
      .toBe('22 fields need your attention before this report can be submitted. Please complete the fields marked in red below.');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(post.mock.calls.some(c => String(c[0]).endsWith('/submit'))).toBe(false);
    await waitFor(() => expect(document.activeElement).toBe(label(/^Sprint number/)));
  });
  it('a new report whose board answers 403 says you cannot file', async () => {
    boardAnswer = httpError(403);
    renderAt('/status-report/new');
    expect(await screen.findByText('You cannot file a report')).toBeTruthy();
  });
});

describe('Review & preview', () => {
  it('shows the report read-only as plain text, and goes back to editing', async () => {
    reports[7] = REPORT({ body: { ...VALID_BODY, summary: '<b>bold</b> & <script>x</script>' } });
    const { container } = renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    fireEvent.click(button(/Review & preview/));
    expect(await screen.findByText('Review before submitting')).toBeTruthy();
    expect(screen.getByText('<b>bold</b> & <script>x</script>')).toBeTruthy();   // literal text
    expect(container.querySelector('script')).toBeNull();
    expect(container.querySelector('dd b')).toBeNull();
    expect(screen.queryByLabelText(/^Prepared by/)).toBeNull();                   // no inputs in the preview
    expect(screen.getByText('80% of planned executed')).toBeTruthy();
    fireEvent.click(button('Back to edit'));
    expect(label(/^Prepared by/).value).toBe('Asha Example');
  });
});

describe('Submit', () => {
  beforeEach(() => { posts['/submit'] = () => ({ ok: true }); });

  it('ready to submit: no messages, asks to confirm with focus on Cancel; Cancel sends nothing', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByText(/is required/)).toBeNull();
    fireEvent.click(button('Submit for approval'));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(post.mock.calls.some(c => String(c[0]).endsWith('/submit'))).toBe(false);
  });
  it('confirming submits the saved report (nothing changed, so no save first)', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Submit' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/submit'));
    expect(put).not.toHaveBeenCalled();
  });

  it('a sent-back report resubmitted after a Team Lead change shows the Team Lead it was routed to, not the one it was first filed with', async () => {
    // the stored body still names the old Team Lead; the project's Team Lead is now someone else
    reports[7] = REPORT({ state: 'SENT_BACK', body: { ...VALID_BODY, reviewedBy: 'Old Lead' } });
    contextAnswer = { ...CONTEXT, reviewedBy: 'New Lead' };
    posts['/submit'] = () => {
      reports[7] = REPORT({ state: 'SUBMITTED', editable: false, body: { ...VALID_BODY, reviewedBy: 'New Lead' }, submittedAt: '2026-11-26T11:00:00Z' });
      return { ok: true };
    };
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label(/^Reviewed by/).value).toBe('New Lead'));
    fireEvent.click(button('Resubmit for approval'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Submit' }));
    await screen.findByText('Submitted for approval.');
    // locked now: what is shown must be the server's copy, not the body loaded earlier
    expect((await screen.findAllByText('New Lead')).length).toBeGreaterThan(0);
    expect(screen.queryByText('Old Lead')).toBeNull();
  });

  it('with unsaved edits it saves them first (with the version it read) and then submits', async () => {
    put.mockResolvedValue({ data: { id: 7, version: 4, issues: [] } } as never);
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Summary \(max/), 'Updated summary text');
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Submit' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/submit'));
    expect(put).toHaveBeenCalledTimes(1);
    expect(put.mock.calls[0][0]).toBe('/status-reports/7');
    expect(put.mock.calls[0][1]).toMatchObject({ summary: 'Updated summary text', expectedVersion: 3 });
    expect(put.mock.invocationCallOrder[0]).toBeLessThan(post.mock.invocationCallOrder.at(-1)!);
  });

  it('a duplicate-content refusal shows the server\'s message with a link to the other report', async () => {
    posts['/submit'] = () => httpError(409, { error: 'This report has exactly the same content as "Other"', reason: 'DUPLICATE_CONTENT', existingReportId: 42 });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Submit' }));
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('exactly the same content');
    expect(within(alert).getByRole('link', { name: 'Open that report' }).getAttribute('href')).toBe('/status-report/42');
  });
});

describe('Withdraw', () => {
  const submitted = (over: Partial<ReportDto> = {}) => REPORT({ state: 'SUBMITTED', editable: false, submittedAt: '2026-11-26T11:00:00Z', ...over });
  beforeEach(() => { posts['/withdraw'] = () => ({ ok: true }); });

  it('is offered to the POC on a submitted report that can still be withdrawn', async () => {
    reports[7] = submitted({ canWithdraw: true });
    renderAt('/status-report/7');
    expect(await screen.findByRole('button', { name: 'Withdraw report' })).toBeTruthy();
  });
  it('is not offered when the server says it cannot be withdrawn, or on a draft', async () => {
    reports[7] = submitted({ canWithdraw: false });
    const first = renderAt('/status-report/7');
    await screen.findByRole('button', { name: 'Download Excel' });
    expect(screen.queryByRole('button', { name: 'Withdraw report' })).toBeNull();
    first.unmount();
    reports[7] = REPORT();
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByRole('button', { name: 'Withdraw report' })).toBeNull();
  });
  it('asks to confirm with focus on Cancel; Cancel sends nothing', async () => {
    reports[7] = submitted({ canWithdraw: true });
    renderAt('/status-report/7');
    fireEvent.click(await screen.findByRole('button', { name: 'Withdraw report' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(post.mock.calls.some(c => String(c[0]).endsWith('/withdraw'))).toBe(false);
  });
  it('confirming withdraws the report, reloads it as an editable draft and says so', async () => {
    reports[7] = submitted({ canWithdraw: true });
    posts['/withdraw'] = () => { reports[7] = REPORT({ version: 4 }); return { ok: true }; };
    renderAt('/status-report/7');
    fireEvent.click(await screen.findByRole('button', { name: 'Withdraw report' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Withdraw' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/withdraw'));
    expect(await screen.findByText(/Report withdrawn. It is a draft again/)).toBeTruthy();
    await screen.findByRole('button', { name: 'Submit for approval' });
    expect(screen.queryByRole('button', { name: 'Withdraw report' })).toBeNull();
  });
});

describe('the Excel download', () => {
  const xlsx = (name = 'Daily-Report-Alpha-Platform-2026-11-26.xlsx') =>
    ({ data: new Blob(['x']), headers: { 'content-disposition': `attachment; filename="${name}"` } }) as never;

  beforeEach(() => {
    window.URL.createObjectURL = vi.fn(() => 'blob:test');
    window.URL.revokeObjectURL = vi.fn();
  });

  it('is offered for a saved report, asks the server for that report as a blob, and saves it under the server\'s name', async () => {
    const clicked: string[] = [];
    const orig = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function (this: HTMLAnchorElement) { clicked.push(this.download); };
    try {
      get.mockImplementation((url: string) => {
        if (url === '/status-reports/7/excel') return Promise.resolve(xlsx());
        if (url === '/status-reports/context') return respond(contextAnswer);
        const m = /^\/status-reports\/(\d+)$/.exec(url);
        return respond(m ? reports[Number(m[1])] : httpError(404));
      });
      renderAt('/status-report/7');
      await screen.findByRole('heading', { name: 'Details' });
      fireEvent.click(button('Download Excel'));
      await waitFor(() => expect(clicked).toEqual(['Daily-Report-Alpha-Platform-2026-11-26.xlsx']));
      expect(get).toHaveBeenCalledWith('/status-reports/7/excel', { responseType: 'blob' });
    } finally {
      HTMLAnchorElement.prototype.click = orig;
    }
  });

  it('is not offered before the first save', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByRole('button', { name: 'Download Excel' })).toBeNull();
  });

  it('is disabled while the form has unsaved edits (the file is made from the saved report)', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect((button('Download Excel') as HTMLButtonElement).disabled).toBe(false);
    type(label(/^Summary \(max/), 'Changed text');
    expect((button('Download Excel') as HTMLButtonElement).disabled).toBe(true);
  });

  it('is also there when the report is read-only (submitted)', async () => {
    reports[7] = REPORT({ state: 'SUBMITTED', editable: false, readOnlyReason: 'LOCKED' });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect((button('Download Excel') as HTMLButtonElement).disabled).toBe(false);
  });

  it('says why when the server refuses', async () => {
    get.mockImplementation((url: string) => {
      if (url === '/status-reports/7/excel') return Promise.reject(Object.assign(new Error('Request failed'), { response: { status: 404, data: new Blob([JSON.stringify({ error: 'Report not found' })]) } }));
      if (url === '/status-reports/context') return respond(contextAnswer);
      const m = /^\/status-reports\/(\d+)$/.exec(url);
      return respond(m ? reports[Number(m[1])] : httpError(404));
    });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    fireEvent.click(button('Download Excel'));
    expect((await screen.findByRole('alert')).textContent).toMatch(/not found|could not|failed/i);
  });
});

describe('what the server answers to a save', () => {
  const edit = async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Summary \(max/), 'Changed Example');
    fireEvent.click(button('Save draft'));
  };

  it('saves with the version it read and says so', async () => {
    put.mockResolvedValue({ data: { id: 7, version: 4, issues: [] } } as never);
    await edit();
    expect((await screen.findByRole('status')).textContent).toBe('Draft saved.');
    expect(put.mock.calls[0][1]).toMatchObject({ expectedVersion: 3 });
  });

  it('403: the form is disabled with a clear message', async () => {
    put.mockRejectedValue(httpError(403, { error: "Only this project's Status Report POC can do that." }));
    await edit();
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('You cannot change this report.');
    expect(alert.textContent).toContain("Only this project's Status Report POC can do that.");
    await waitFor(() => expect(label(/^Summary \(max/)).toHaveProperty('disabled', true));
    expect(screen.queryByRole('button', { name: 'Save draft' })).toBeNull();
  });

  // CHANGED in P5: a stale version used to reload at once and drop the typed text; now the typed text stays until the person chooses.
  it('409 stale version: keeps what was typed and offers "Reload server version"; only choosing it loads the server\'s', async () => {
    put.mockRejectedValue(httpError(409, { error: 'This report was changed or locked since you opened it. Reload it.', reason: 'STALE_VERSION' }));
    await edit();
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('This report was changed or locked since you opened it. Reload it.');
    expect(alert.textContent).toContain('Your changes are still here and have not been saved');
    expect(label(/^Summary \(max/).value).toBe('Changed Example');                                   // the edit is kept
    expect(get.mock.calls.filter(c => c[0] === '/status-reports/7')).toHaveLength(1);                // and nothing was reloaded behind their back

    reports[7] = REPORT({ version: 4, body: { ...VALID_BODY, summary: 'Server summary text' } });
    fireEvent.click(within(alert).getByRole('button', { name: 'Reload server version' }));
    await waitFor(() => expect(label(/^Summary \(max/).value).toBe('Server summary text'));
    expect((await screen.findByRole('status')).textContent).toBe('The latest version was loaded from the server.');
    expect(get.mock.calls.filter(c => c[0] === '/status-reports/7').length).toBeGreaterThanOrEqual(2);
  });

  it('409 state mismatch (the report was locked meanwhile) also keeps the edit and offers the reload', async () => {
    put.mockRejectedValue(httpError(409, { error: 'This report is waiting for approval and cannot be changed.', reason: 'BAD_STATE' }));
    await edit();
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('This report is waiting for approval and cannot be changed.');
    expect(within(alert).getByRole('button', { name: 'Reload server version' })).toBeTruthy();
    expect(label(/^Summary \(max/).value).toBe('Changed Example');
  });

  it('409 rules: shows every rule the server listed', async () => {
    put.mockRejectedValue(httpError(409, {
      error: 'x', reason: 'RULES',
      rules: [{ code: 'weekend', message: 'Saturday 28-11-2026 is a weekend day. Reports are filed on working days only.', missing: null, existingReportId: null },
        { code: 'duplicate', message: 'A daily report for Thursday 26-11-2026 already exists.', missing: null, existingReportId: 9 }],
    }));
    await edit();
    const panel = await screen.findByRole('region', { name: 'Date rules' });
    expect(within(panel).getByText(/is a weekend day/)).toBeTruthy();
    expect(within(panel).getByText(/already exists/)).toBeTruthy();
    expect(within(panel).getByRole('link', { name: 'Open that report' }).getAttribute('href')).toBe('/status-report/9');
  });

  it('422: each issue is placed on its own field', async () => {
    put.mockRejectedValue(httpError(422, {
      error: 'Reviewed by is too long (max 200 characters)', reason: 'VALIDATION',
      issues: [{ path: 'details.reviewedBy', section: 'Details', label: 'Reviewed by', message: 'Reviewed by is too long (max 200 characters)', format: true },
        { path: 'tests[0].planned', section: 'Test execution', label: 'x', message: 'Planned must be a whole number of 0 or more (Row 1)', format: true }],
    }));
    await edit();
    expect((await screen.findByRole('alert')).textContent).toBe('The server found 2 problems in this report. Fix the marked fields.');
    expect(screen.getByText('Reviewed by is too long (max 200 characters)', { selector: 'div' })).toBeTruthy();
    expect(label(/^Reviewed by/).getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByLabelText('Planned, row 1').getAttribute('aria-invalid')).toBe('true');
  });

  it('any other failure shows the server\'s words', async () => {
    put.mockRejectedValue(httpError(500, { error: 'The server is busy' }));
    await edit();
    expect((await screen.findByRole('alert')).textContent).toBe('The server is busy');
  });
});

describe('the sprint plan on the report form', () => {
  const planned = async () => { renderAt('/status-report/new'); await screen.findByRole('heading', { name: 'Details' }); await waitFor(() => expect(screen.getByTestId('sprint-hint')).toBeTruthy()); };

  it('asks the server for the plan every time the form opens (a PM may just have changed it)', async () => {
    await planned();
    expect(get).toHaveBeenCalledWith('/status-reports/context', { params: { projectId: 91 } });
  });

  it('tells the POC to enter a sprint number, and that the dates fill in from the sprint plan', async () => {
    await planned();
    expect(screen.getByTestId('sprint-hint').textContent).toBe('Enter the sprint number. The start and end dates are filled in from the sprint plan your Project Manager set.');
  });

  it('fills the planned dates for a planned number typed as 4 or as Sprint 4, says so, and the dates cannot be edited', async () => {
    await planned();
    type(label(/^Sprint number/), '4');
    expect(label('Sprint start').value).toBe('2026-11-30');
    expect(label('Sprint end').value).toBe('2026-12-11');
    expect(screen.getByTestId('sprint-hint').textContent).toBe('Planned for sprint 4: 30-11-2026 to 11-12-2026.');
    expect(label('Sprint start').disabled).toBe(true);                       // SYNC-755: only the PM's plan sets sprint dates
    expect(label('Sprint end').disabled).toBe(true);
    type(label(/^Sprint number/), 'Sprint 3');                                // the server accepts this spelling, so the form fills from it too
    expect(label('Sprint start').value).toBe('2026-11-02');
    expect(label('Sprint end').value).toBe('2026-11-27');
  });

  it('warns that a number outside the plan cannot be submitted, and names the planned sprints; the dates stay empty', async () => {
    await planned();
    type(label(/^Sprint number/), '9');
    expect(screen.getByTestId('sprint-hint').textContent).toBe('Planned sprints for Alpha Platform: 3, 4. You can save a draft, but you cannot submit until the sprint is added.');
    expect(label('Sprint start').value).toBe('');
  });

  it('tells the POC at once to ask the Project Manager to add an unplanned sprint, and does not let the report be submitted', async () => {
    await planned();
    type(label(/^Sprint number/), '9');
    const msg = 'Sprint 9 has not been added to the sprint plan for this project. Please request your Project Manager to add it.';
    expect(screen.getByText(msg)).toBeTruthy();                                   // under the field, without leaving it or pressing anything
    expect(label(/^Sprint number/).getAttribute('aria-invalid')).toBe('true');
    fireEvent.click(button('Submit for approval'));
    expect(screen.queryByRole('dialog')).toBeNull();                              // no confirm step: it cannot be submitted
    expect(post.mock.calls.some(c => String(c[0]).includes('/submit'))).toBe(false);
    type(label(/^Sprint number/), '4');                                           // a planned number clears it
    expect(screen.queryByText(msg)).toBeNull();
  });

  it('SYNC-755: with no sprint plan the POC is told to contact the PM, nothing is filled in, and the report cannot be submitted', async () => {
    contextAnswer = { ...CONTEXT, sprints: [] };
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    const msg = 'Sprint details have not been configured for this project. Please contact your Project Manager to configure the sprint details before submitting your daily status report.';
    expect(await screen.findByText(msg)).toBeTruthy();                           // under the Sprint number field, before anything is typed
    type(label(/^Sprint number/), '4');
    expect(label('Sprint start').value).toBe('');
    expect(label('Sprint start').disabled).toBe(true);
    fireEvent.click(button('Submit for approval'));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(post.mock.calls.some(c => String(c[0]).includes('/submit'))).toBe(false);
  });

  it('SYNC-755: a saved draft opens with the dates from the plan, whatever dates it was stored with', async () => {
    reports[7] = REPORT({ body: { ...VALID_BODY, sprint: '4', sprintStart: '', sprintEnd: '' } });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    await waitFor(() => expect(label('Sprint start').value).toBe('2026-11-30'));
    expect(label('Sprint end').value).toBe('2026-12-11');
  });

  it('shows nothing about the plan while it is still loading or when it cannot be loaded', async () => {
    contextAnswer = httpError(500);
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Sprint number/), '4');
    expect(screen.queryByTestId('sprint-hint')).toBeNull();
    expect(label(/^Sprint number/).value).toBe('4');
  });

  it('asks the server about the typed sprint too, and shows the unplanned-sprint rule with the other rules', async () => {
    posts['rules-check'] = () => ({ ok: false, today: '2026-11-27', issues: [{ code: 'sprint_unknown', message: 'Sprint 9 is not planned for Alpha Platform. Planned sprints: 3, 4. Ask the Project Manager to add it.', missing: null, existingReportId: null }] });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Sprint number/), '9');
    const panel = await screen.findByRole('region', { name: 'Date rules' }, { timeout: 2000 });
    expect(within(panel).getByText(/Sprint 9 is not planned for Alpha Platform/)).toBeTruthy();
    const last = [...post.mock.calls].reverse().find(c => String(c[0]).includes('rules-check'))!;
    expect(last[1]).toMatchObject({ projectId: 91, date: '2026-11-26', sprint: '9' });
  });

  it('a submit the server refuses for an unplanned sprint keeps the form and shows why', async () => {
    posts['/submit'] = () => httpError(409, { error: 'Sprint 9 is not planned for Alpha Platform.', reason: 'RULES', rules: [{ code: 'sprint_unknown', message: 'Sprint 9 is not planned for Alpha Platform. Planned sprints: 3, 4. Ask the Project Manager to add it.', missing: null, existingReportId: null }] });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Submit' }));
    const panel = await screen.findByRole('region', { name: 'Date rules' });
    expect(within(panel).getByText(/Planned sprints: 3, 4\. Ask the Project Manager to add it\./)).toBeTruthy();
    expect(label(/^Sprint number/).value).toBe('3');   // nothing typed was lost
  });
});

describe('the server\'s day rules (rules-check)', () => {
  it('asks for the chosen project and date, excluding this report, and shows what comes back', async () => {
    posts['rules-check'] = () => ({ ok: false, today: '2026-11-27', issues: [{ code: 'holiday', message: 'Thursday 26-11-2026 is a company holiday. Reports are filed on working days only.', missing: null, existingReportId: null }] });
    renderAt('/status-report/7');
    const panel = await screen.findByRole('region', { name: 'Date rules' });
    expect(within(panel).getByText(/is a company holiday/)).toBeTruthy();
    const call = post.mock.calls.find(c => String(c[0]).includes('rules-check'))!;
    expect(call[1]).toEqual({ projectId: 91, date: '2026-11-26', sprint: '3' });
    expect(call[2]).toEqual({ params: { excludeId: 7 } });
  });

  it('asks again when the date changes, and drops an old answer', async () => {
    posts['rules-check'] = () => ({ ok: true, today: '2026-11-27', issues: [] });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    posts['rules-check'] = () => ({ ok: false, today: '2026-11-27', issues: [{ code: 'weekend', message: 'Saturday 28-11-2026 is a weekend day.', missing: null, existingReportId: null }] });
    type(label('Date'), '2026-11-28');
    expect(await screen.findByText(/is a weekend day/, undefined, { timeout: 2000 })).toBeTruthy();
    type(label('Date'), '');
    await waitFor(() => expect(screen.queryByText(/is a weekend day/)).toBeNull());
  });
});

describe('who may edit a saved report', () => {
  const NO_BUTTONS = () => {
    expect(screen.queryByRole('button', { name: 'Save draft' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Submit for approval' })).toBeNull();
    expect(screen.queryByLabelText(/^Prepared by/)).toBeNull();
  };

  it.each([
    ['LOCKED', 'SUBMITTED', 'This report is waiting for approval and cannot be changed.'],
    ['LOCKED', 'APPROVED', 'This report is approved and can no longer be changed.'],
    ['NOT_OWNER', 'DRAFT', 'This report was filed by Asha Example. Only they can change it, so it is read-only for you.'],
    ['NOT_POC', 'DRAFT', 'You are no longer the Status Report POC of this project, so this report is read-only.'],
    ['SUPERSEDED', 'DRAFT', "This report was replaced by a newer report for the same day after the project's POC changed. It is kept for reference and is read-only."],
  ] as const)('%s / %s is read-only and says why', async (reason, state, text) => {
    reports[7] = REPORT({ editable: false, readOnlyReason: reason, state, ownedByMe: reason !== 'NOT_OWNER' });
    renderAt('/status-report/7');
    expect((await screen.findByRole('note')).textContent).toBe(text);
    expect(screen.getByText('Summary text')).toBeTruthy();    // shown as text
    NO_BUTTONS();
  });

  it('a rejected report is called Rejected, offers Resubmit, and says nothing of "sent back"', async () => {
    reports[7] = REPORT({ state: 'SENT_BACK', stage: 'REJECTED', reviewComment: 'Please add the plan' });
    renderAt('/status-report/7');
    await screen.findByRole('note');
    expect(screen.getByText('Rejected', { selector: 'span' })).toBeTruthy();
    expect(button('Resubmit for approval')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Submit for approval' })).toBeNull();
  });

  it('a pending report shows who it is waiting for in its stage word, not "waiting for approval"', async () => {
    reports[7] = REPORT({ state: 'SUBMITTED', stage: 'ESCALATED_PM', editable: false, readOnlyReason: 'LOCKED' });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.getByText('Escalated to PM', { selector: 'span' })).toBeTruthy();
  });

  it('a sent-back report shows the reviewer\'s comment (as plain text) and is editable', async () => {
    reports[7] = REPORT({ state: 'SENT_BACK', reviewComment: 'Please add <b>numbers</b>\nand the plan' });
    const { container } = renderAt('/status-report/7');
    const note = await screen.findByRole('note');
    expect(note.textContent).toContain('Rejected with this comment');
    expect(note.textContent).toContain('Please add <b>numbers</b>\nand the plan');
    expect(container.querySelector('[role="note"] b')).toBeNull();
    expect(label(/^Prepared by/).disabled).toBe(false);
  });

  it('a sent-back report names the reviewer and the decision time (IST) at the top, beside the comment', async () => {
    reports[7] = REPORT({ state: 'SENT_BACK', reviewComment: 'Add the numbers', decidedByName: 'Lead Example', decidedAt: '2026-11-26T10:30:00Z' });
    renderAt('/status-report/7');
    const note = await screen.findByRole('note');
    expect(note.textContent).toContain('Rejected by Lead Example on 26-11-2026, 4:00 PM IST');
    expect(note.textContent).toContain('Add the numbers');
  });

  it('a report that cannot be loaded: 404 and 403 each have their own message', async () => {
    reports[8] = httpError(404);
    renderAt('/status-report/8');
    expect(await screen.findByText('Report not found')).toBeTruthy();
    cleanup();
    reports[9] = httpError(403);
    renderAt('/status-report/9');
    expect(await screen.findByText('You cannot see this report')).toBeTruthy();
  });

  it('shows a loading state first', () => {
    get.mockImplementation(() => new Promise(() => {}));
    renderAt('/status-report/7');
    expect(screen.getByRole('status', { name: 'Loading the report' })).toBeTruthy();
  });
});

describe('Clone', () => {
  it('copies the report and opens the copy', async () => {
    reports[7] = REPORT({ editable: false, readOnlyReason: 'LOCKED', state: 'APPROVED' });
    reports[900] = REPORT({ id: 900, title: 'Alpha Platform — copy', version: 0 });
    posts['/copy'] = () => ({ id: 900, version: 0, issues: [] });
    renderAt('/status-report/7');
    fireEvent.click(await screen.findByRole('button', { name: 'Clone' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/7/copy'));
    expect(await screen.findByText('Alpha Platform — copy')).toBeTruthy();
    expect(get).toHaveBeenCalledWith('/status-reports/900');
  });

  it('is not offered for a project the person no longer files for, nor on a report not saved yet', async () => {
    boardAnswer = { ...BOARD, projects: [] };
    reports[7] = REPORT({ editable: false, readOnlyReason: 'NOT_POC' });
    renderAt('/status-report/7');
    await screen.findByRole('note');
    expect(screen.queryByRole('button', { name: 'Clone' })).toBeNull();
  });

  it('is not offered while the report is being written for the first time', async () => {
    renderAt('/status-report/new');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByRole('button', { name: 'Clone' })).toBeNull();
  });

  it('there is no "Use as new" any more', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByRole('button', { name: /Use as new/ })).toBeNull();
  });
});

describe('a report the previous POC started', () => {
  it('is editable by the new POC, who is told whose report it is', async () => {
    reports[7] = REPORT({ ownedByMe: false, ownerName: 'Sai Ganesh', editable: true, readOnlyReason: null });
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.getByText(/Filed by Sai Ganesh/)).toBeTruthy();
    expect((button('Save draft') as HTMLButtonElement).disabled).toBe(false);
    expect((button('Submit for approval') as HTMLButtonElement).disabled).toBe(false);
  });
});

describe('unsaved changes', () => {
  const beforeUnload = () => {
    const e = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(e);
    return e.defaultPrevented;
  };

  it('closing or reloading the tab is warned about only while there are unsaved edits', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(beforeUnload()).toBe(false);
    type(label(/^Summary \(max/), 'Changed Example');
    expect(beforeUnload()).toBe(true);
    type(label(/^Summary \(max/), 'Summary text');       // typed back to what was saved: nothing to lose
    expect(beforeUnload()).toBe(false);
  });

  it('following a link with unsaved edits asks first (focus on Cancel); Cancel stays, Leave goes', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Summary \(max/), 'Changed Example');
    fireEvent.click(screen.getByRole('link', { name: 'Go elsewhere' }));
    const dialog = await screen.findByRole('dialog', { name: 'Leave this page?' });
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.queryByTestId('elsewhere')).toBeNull();
    expect(label(/^Summary \(max/).value).toBe('Changed Example');       // still there, untouched

    fireEvent.click(screen.getByRole('link', { name: 'Go elsewhere' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Leave without saving' }));
    expect(await screen.findByTestId('elsewhere')).toBeTruthy();
  });

  it('with nothing unsaved a link just goes', async () => {
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    await act(async () => { fireEvent.click(screen.getByRole('link', { name: 'Go elsewhere' })); });
    expect(await screen.findByTestId('elsewhere')).toBeTruthy();
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('saving clears the warning', async () => {
    put.mockResolvedValue({ data: { id: 7, version: 4, issues: [] } } as never);
    renderAt('/status-report/7');
    await screen.findByRole('heading', { name: 'Details' });
    type(label(/^Summary \(max/), 'Changed Example');
    expect(beforeUnload()).toBe(true);
    fireEvent.click(button('Save draft'));
    await screen.findByText('Draft saved.');
    await waitFor(() => expect(beforeUnload()).toBe(false));   // the listener is removed in an effect, which can run just after the text appears
  });
});
