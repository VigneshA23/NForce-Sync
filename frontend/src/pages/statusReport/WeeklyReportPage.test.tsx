// @vitest-environment jsdom
/**
 * The Weekly Report form. The API client is mocked at the HTTP layer (real react-query hooks and the real validator run), so what is
 * asserted is which requests are made and what the person sees and can do. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { WeeklyBoardDto, WeeklyReportDto } from '../../api/statusReportWeekly';
import WeeklyReportPage from './WeeklyReportPage';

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

const BOARD: WeeklyBoardDto = {
  today: '2026-11-27', thisWeekStart: '2026-11-23', counts: {},
  projects: [{ projectId: 91, projectName: 'Alpha Platform', canFile: true, firstOwedWeek: '2026-11-23', weeks: [], missing: [], nextRequired: null }],
};

const REPORT = (over: Partial<WeeklyReportDto> = {}): WeeklyReportDto => ({
  id: 7, projectId: 91, projectName: 'Alpha Platform', ownerId: 5, ownerName: 'Asha Example', ownedByMe: true, state: 'DRAFT',
  title: 'Weekly - Alpha Platform - 2026-11-23 to 2026-11-27', version: 3, superseded: false, editable: true, readOnlyReason: null,
  body: { projectId: 91, date: '2026-11-23', summary: 'Saved summary' }, weekStart: '2026-11-23', weekEnd: '2026-11-27', late: false,
  reviewComment: null, submittedAt: null, decidedAt: null, decidedByName: null, updatedAt: '2026-11-26T10:00:00Z', ...over,
});

let boardAnswer: unknown;
// what the server fills in for the project: both names and the PM's sprint plan (sprint 8 ends the Thursday of the week of 23-11, sprint 9 starts after it)
let contextAnswer: unknown;
let reports: Record<number, unknown>;
let rulesAnswer: () => unknown;
let createAnswer: () => unknown;
let submitAnswer: () => unknown;
let generateAnswer: () => unknown;

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname + l.search}</div>; }

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/status-report" element={<Where />} />
          <Route path="/status-report/weekly/new" element={<WeeklyReportPage />} />
          <Route path="/status-report/weekly/:id" element={<WeeklyReportPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  boardAnswer = BOARD;
  contextAnswer = { projectId: 91, projectName: 'Alpha Platform', preparedBy: 'Asha Example', reviewedBy: 'Lead One',
    sprints: [{ number: 8, startDate: '2026-11-09', endDate: '2026-11-26' }, { number: 9, startDate: '2026-11-27', endDate: '2026-12-10' }] };
  reports = { 7: REPORT() };
  rulesAnswer = () => ({ ok: true, issues: [], today: '2026-11-27' });
  createAnswer = () => ({ id: 7, version: 0, issues: [] });
  submitAnswer = () => ({ ok: true });
  generateAnswer = () => ({
    body: { projectId: 91, date: '2026-11-23', summary: '• 23-11-2026: Monday work\n• 24-11-2026: Tuesday work', defects: { raised: '3', closed: '1', open: '5', critHigh: '2', comments: '' }, plan: ['Plan Tue'] },
    days: ['2026-11-23', '2026-11-24'],
  });
  get.mockReset(); post.mockReset(); put.mockReset();
  get.mockImplementation((url: string) => {
    if (url === '/status-reports/weekly/board') return respond(boardAnswer);
    if (url === '/status-reports/context') return respond(contextAnswer);
    const m = /^\/status-reports\/weekly\/(\d+)$/.exec(url);
    if (m) return respond(reports[Number(m[1])] ?? httpError(404));
    return respond(httpError(500));
  });
  post.mockImplementation((url: string) => {
    if (url.endsWith('/rules-check')) return respond(rulesAnswer());
    if (url.endsWith('/submit')) return respond(submitAnswer());
    if (url.endsWith('/generate')) return respond(generateAnswer());
    if (url.endsWith('/copy')) return respond({ id: 8, version: 0, issues: [] });
    if (url === '/status-reports/weekly') return respond(createAnswer());
    return respond(httpError(500));
  });
  put.mockImplementation(() => respond({ id: 7, version: 4, issues: [] }));
});
afterEach(cleanup);

const label = (re: RegExp | string) => screen.getByLabelText(re) as HTMLInputElement;
/** The Summary FIELD (the section of the same name is a landmark with the same label). */
const summary = () => screen.getByLabelText(/^Summary/, { selector: 'textarea' }) as HTMLTextAreaElement;
const type = (el: HTMLElement, value: string) => fireEvent.change(el, { target: { value } });
const button = (name: RegExp | string) => screen.getByRole('button', { name });
const lastPost = (part: string) => [...post.mock.calls].reverse().find(c => String(c[0]).includes(part));

/**
 * A NEW report starts on "Choose the week" (project and any day of the week), and the form opens after "Build the report from the
 * approved daily reports". This picks the project and a day, builds, and lands on the form. By default the build brings an empty
 * report (nothing typed), so a test can then type what it needs.
 */
async function openNewForm(day = '2026-11-25') {
  generateAnswer = () => ({ body: { projectId: 91, date: '2026-11-23' }, days: ['2026-11-23'] });
  renderAt('/status-report/weekly/new');
  await pickAndBuild(day);
  await screen.findByRole('heading', { name: 'Details' });
}
async function pickAndBuild(day: string) {
  await screen.findByRole('region', { name: 'Choose the week' });
  fireEvent.change(screen.getByLabelText('Project'), { target: { value: '91' } });
  fireEvent.change(screen.getByLabelText('Week (Monday to Friday)'), { target: { value: day } });
  fireEvent.click(button('Build the report from the approved daily reports'));
}

describe('a new weekly report', () => {
  it('opens on "Choose the week", not on the form: only the project and the week are asked for', async () => {
    renderAt('/status-report/weekly/new');
    await screen.findByRole('region', { name: 'Choose the week' });
    expect(screen.getByText(/You do not type this report from scratch/)).toBeTruthy();
    expect((screen.getByLabelText('Project') as HTMLSelectElement).value).toBe('91');            // the only project is chosen for them
    expect((screen.getByLabelText('Week (Monday to Friday)') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText('Week range') as HTMLInputElement).placeholder).toBe('Pick any day of the week');
    expect((button('Build the report from the approved daily reports') as HTMLButtonElement).disabled).toBe(true);   // no week yet
    expect(screen.queryByRole('heading', { name: 'Details' })).toBeNull();                        // none of the form's fields yet
    expect(screen.queryByLabelText(/^Summary/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Save draft' })).toBeNull();
  });

  it('any day of the week shows its Monday to Friday, and the Monday is what is built', async () => {
    generateAnswer = () => ({ body: { projectId: 91, date: '2026-11-23' }, days: ['2026-11-23'] });
    renderAt('/status-report/weekly/new');
    await screen.findByRole('region', { name: 'Choose the week' });
    fireEvent.change(screen.getByLabelText('Week (Monday to Friday)'), { target: { value: '2026-11-25' } });   // a Wednesday
    expect((screen.getByLabelText('Week range') as HTMLInputElement).value).toBe('23-11-2026 to 27-11-2026');
    fireEvent.click(button('Build the report from the approved daily reports'));
    await screen.findByRole('heading', { name: 'Details' });
    expect(lastPost('/weekly/generate')![1]).toMatchObject({ projectId: 91, date: '2026-11-23' });
    expect(label(/^Week starting/).value).toBe('2026-11-23');
    expect((screen.getByLabelText('Project') as HTMLSelectElement).value).toBe('91');
  });

  it('the form that opens after Build is worded for a week and is filled in as built', async () => {
    await openNewForm();
    expect(label(/^Prepared by/).value).toBe('Asha Example');
    expect(screen.getByText('Weekly status report · Week of 23-11-2026 to 27-11-2026')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Plan for next week' })).toBeTruthy();       // the weekly words: no "today", "tomorrow" or "Date"
    expect(screen.getByRole('heading', { name: 'Defects raised this week' })).toBeTruthy();
    expect(label(/^Raised this week/)).toBeTruthy();
    expect(screen.queryByText(/tomorrow/i)).toBeNull();
    expect(screen.queryByLabelText('Date')).toBeNull();
    expect(screen.getByText(/Filled in from 1 approved daily report \(23-11-2026\)\. Check every value and edit what you need\./)).toBeTruthy();
  });

  it('Prepared by is the person and Reviewed by the Team Lead, filled in and not editable; the sprint fields are locked too', async () => {
    await openNewForm();
    expect(label(/^Prepared by/).value).toBe('Asha Example');
    expect(label(/^Reviewed by/).value).toBe('Lead One');
    for (const f of [/^Prepared by/, /^Reviewed by/]) expect(label(f).readOnly).toBe(true);
    for (const f of [/^Sprint number/, /^Sprint start/, /^Sprint end/]) expect(label(f).disabled).toBe(true);
  });

  it('a week across two sprints shows both, read from the plan', async () => {
    await openNewForm('2026-11-25');
    expect(label(/^Sprint number/).value).toBe('8, 9');
    expect(label(/^Sprint start/).value).toBe('2026-11-09');
    expect(label(/^Sprint end/).value).toBe('2026-12-10');
    expect(screen.getByTestId('week-sprint-note').textContent).toContain('Sprint 8: 09-11-2026 to 26-11-2026 · Sprint 9: 27-11-2026 to 10-12-2026');
  });

  it('when the next sprint is not planned yet it says to ask the Project Manager for it', async () => {
    contextAnswer = { ...(contextAnswer as object), sprints: [{ number: 8, startDate: '2026-11-09', endDate: '2026-11-26' }] };
    await openNewForm('2026-11-25');
    expect(label(/^Sprint number/).value).toBe('8');
    expect(screen.getByTestId('week-sprint-note').textContent).toContain('Sprint 9 has not been configured from 27-11-2026. Please request your Project Manager to add Sprint 9.');
  });

  it('takes the project and week from the address when given, still on "Choose the week"', async () => {
    renderAt('/status-report/weekly/new?projectId=91&week=2026-11-16');
    await screen.findByRole('region', { name: 'Choose the week' });
    expect((screen.getByLabelText('Project') as HTMLSelectElement).value).toBe('91');
    expect((screen.getByLabelText('Week range') as HTMLInputElement).value).toBe('16-11-2026 to 20-11-2026');
    expect((button('Build the report from the approved daily reports') as HTMLButtonElement).disabled).toBe(false);
  });

  it('Back from "Choose the week" leaves without asking, even after picking a week', async () => {
    renderAt('/status-report/weekly/new');
    await screen.findByRole('region', { name: 'Choose the week' });
    fireEvent.change(screen.getByLabelText('Week (Monday to Friday)'), { target: { value: '2026-11-25' } });
    expect(screen.getByRole('link', { name: 'Back' }).getAttribute('href')).toBe('/status-report?tab=weekly');
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('only the summary is missing: Submit says so under the Summary field, and it is ready as soon as the summary is typed', async () => {
    await openNewForm();
    expect(screen.queryByRole('region', { name: 'To fix before submitting' })).toBeNull();
    expect(screen.queryByText('Summary is required')).toBeNull();
    fireEvent.click(button('Submit for approval'));
    expect(await screen.findByText('Summary is required', { selector: 'div' })).toBeTruthy();
    type(summary(), 'We finished the checkout flow.');
    await waitFor(() => expect(screen.queryByText('Summary is required')).toBeNull());
    fireEvent.click(button('Submit for approval'));
    expect(await screen.findByRole('dialog')).toBeTruthy();                 // nothing left: it asks to confirm
  });

  it('only the project, the week and the summary are marked as mandatory, and the legend says the rest is optional', async () => {
    await openNewForm();
    const star = (name: RegExp | string, sel?: string) => ((screen.getByLabelText(name, sel ? { selector: sel } : undefined) as HTMLInputElement).labels?.[0] as HTMLElement).classList.contains('nf-required');
    expect(star('Project')).toBe(true);
    expect(star(/^Week starting/)).toBe(true);
    expect(star(/^Summary/, 'textarea')).toBe(true);
    expect(star(/^Sprint number/)).toBe(false);
    expect(star(/^Raised this week/)).toBe(false);
    expect(screen.getByTestId('required-legend').textContent).toContain('Everything else is optional');
    expect(screen.getByText(/A week can be submitted from its last working day/)).toBeTruthy();
  });
  it('a week that does not start on a Monday is refused before anything is sent', async () => {
    await openNewForm();
    type(label(/^Week starting/), '2026-11-24');
    fireEvent.blur(label(/^Week starting/));
    expect(screen.getByText('The week must start on a Monday (Tuesday 24-11-2026 is not one).')).toBeTruthy();   // under the field
    expect(post.mock.calls.filter(c => String(c[0]).endsWith('/rules-check'))).toHaveLength(0);   // the server is not asked about a non-Monday
  });
  it('Save draft creates it through the weekly endpoint and opens it', async () => {
    await openNewForm();
    type(summary(), 'Draft summary');
    fireEvent.click(button('Save draft'));
    await screen.findByText('Draft saved.');
    // EXACTLY the create URL: a substring match also finds the advisory /weekly/rules-check, whose 400 ms debounce can fire after the
    // save when the machine is slow (that was the one failure seen in a loaded full run; the page itself never waits for that check)
    const call = [...post.mock.calls].reverse().find(c => c[0] === '/status-reports/weekly')!;
    expect(call[0]).toBe('/status-reports/weekly');
    expect(call[1]).toMatchObject({ projectId: 91, date: '2026-11-23', summary: 'Draft summary' });
    expect(post.mock.calls.some(c => c[0] === '/status-reports')).toBe(false);                     // never the daily endpoint
  });

  it('Submit with only a summary saves, submits and opens the report with a notice', async () => {
    await openNewForm();
    type(summary(), 'Ready to go');
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(await screen.findByRole('button', { name: 'Submit' }));
    await waitFor(() => expect(post.mock.calls.some(c => String(c[0]).endsWith('/weekly/7/submit'))).toBe(true));
    await screen.findByText('Submitted for approval.');
  });

  it('submitting with the summary missing is stopped here and says what to fix', async () => {
    await openNewForm();
    fireEvent.click(button('Submit for approval'));
    expect((await screen.findByRole('alert')).textContent).toContain('1 field needs your attention before this report can be submitted.');
    expect(post.mock.calls.some(c => String(c[0]).endsWith('/submit'))).toBe(false);
  });

  it('a project the person cannot file for, or a missing board, is explained', async () => {
    boardAnswer = httpError(403);
    renderAt('/status-report/weekly/new');
    expect(await screen.findByText('You cannot file a weekly report')).toBeTruthy();
  });
});

describe('the week rules', () => {
  it('are asked of the server for the project and the week\'s Monday, shown with a link to the report that already holds the week, and Build waits', async () => {
    rulesAnswer = () => ({ ok: false, today: '2026-11-27', issues: [{ code: 'duplicate', message: 'A weekly report for the week of Monday 23-11-2026 already exists. Open that report instead of creating another.', missing: null, existingReportId: 42 }] });
    renderAt('/status-report/weekly/new');
    await screen.findByRole('region', { name: 'Choose the week' });
    fireEvent.change(screen.getByLabelText('Week (Monday to Friday)'), { target: { value: '2026-11-25' } });
    const panel = await screen.findByRole('region', { name: 'Week rules' });
    expect(within(panel).getByText(/already exists/)).toBeTruthy();
    expect(within(panel).getByRole('link', { name: 'Open that report' }).getAttribute('href')).toBe('/status-report/weekly/42');
    expect(lastPost('/rules-check')![1]).toEqual({ projectId: 91, date: '2026-11-23' });
    expect((button('Build the report from the approved daily reports') as HTMLButtonElement).disabled).toBe(true);
    expect(lastPost('/weekly/generate')).toBeUndefined();
  });

  it('a refused submit (the week is not open yet) shows the server\'s rule', async () => {
    submitAnswer = () => httpError(409, { error: 'This week can be submitted from Friday 27-11-2026.', reason: 'RULES', rules: [{ code: 'not_open', message: 'This week can be submitted from Friday 27-11-2026. You can keep it as a draft until then.', missing: null, existingReportId: null }] });
    await openNewForm();
    type(summary(), 'Early');
    fireEvent.click(button('Submit for approval'));
    fireEvent.click(await screen.findByRole('button', { name: 'Submit' }));
    expect(await screen.findByText('This report breaks a week rule. See "Week rules" below.')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'Week rules' })).getByText(/can be submitted from Friday/)).toBeTruthy();
  });
});

describe('Withdraw', () => {
  const submitted = (over: Partial<WeeklyReportDto> = {}) => REPORT({ state: 'SUBMITTED', editable: false, submittedAt: '2026-11-27T11:00:00Z', ...over });

  it('is offered only when the server says the report can be withdrawn', async () => {
    reports[7] = submitted({ canWithdraw: true });
    const first = renderAt('/status-report/weekly/7');
    expect(await screen.findByRole('button', { name: 'Withdraw report' })).toBeTruthy();
    first.unmount();
    reports[7] = submitted({ canWithdraw: false });
    renderAt('/status-report/weekly/7');
    await screen.findByText('Saved summary');
    expect(screen.queryByRole('button', { name: 'Withdraw report' })).toBeNull();
  });
  it('Cancel on the confirmation sends nothing', async () => {
    reports[7] = submitted({ canWithdraw: true });
    renderAt('/status-report/weekly/7');
    fireEvent.click(await screen.findByRole('button', { name: 'Withdraw report' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(lastPost('/withdraw')).toBeUndefined();
  });
  it('confirming withdraws it, reloads the draft and says so', async () => {
    reports[7] = submitted({ canWithdraw: true });
    post.mockImplementation((url: string) => {
      if (url === '/status-reports/weekly/7/withdraw') { reports[7] = REPORT({ version: 4 }); return respond({ ok: true }); }
      return respond({ ok: true, issues: [], today: '2026-11-27' });
    });
    renderAt('/status-report/weekly/7');
    fireEvent.click(await screen.findByRole('button', { name: 'Withdraw report' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Withdraw' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/weekly/7/withdraw'));
    expect(await screen.findByText(/Report withdrawn. It is a draft again/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Withdraw report' })).toBeNull();
  });
});

describe('Build the report from the approved daily reports', () => {
  it('fills the report from the approved dailies and says which days it used; nothing is saved yet', async () => {
    renderAt('/status-report/weekly/new');
    generateAnswer = () => ({
      body: { projectId: 91, date: '2026-11-23', summary: '• 23-11-2026: Monday work\n• 24-11-2026: Tuesday work', defects: { raised: '3', closed: '1', open: '5', critHigh: '2', comments: '' }, plan: ['Plan Tue'] },
      days: ['2026-11-23', '2026-11-24'],
    });
    await pickAndBuild('2026-11-23');
    await screen.findByRole('heading', { name: 'Details' });
    expect(summary().value).toBe('• 23-11-2026: Monday work\n• 24-11-2026: Tuesday work');
    expect(label(/^Raised this week/).value).toBe('3');
    expect(screen.getByText(/Filled in from 2 approved daily reports \(23-11-2026, 24-11-2026\)/)).toBeTruthy();
    expect(label(/^Prepared by/).value).toBe('Asha Example');                                         // the person's own name is kept
    expect(post.mock.calls.some(c => String(c[0]) === '/status-reports/weekly')).toBe(false);          // building saves nothing
  });

  it('a week that is not ready stays on "Choose the week" and lists each day that blocks it', async () => {
    generateAnswer = () => httpError(409, {
      error: 'x', reason: 'RULES',
      rules: [
        { code: 'week_not_ready', message: 'Tuesday 24-11-2026: the daily report is waiting for approval.' },
        { code: 'week_not_ready', message: 'Wednesday 25-11-2026: no daily report was filed for this day.' },
      ],
    });
    renderAt('/status-report/weekly/new');
    await pickAndBuild('2026-11-25');
    const panel = await screen.findByRole('region', { name: 'Week rules' });
    expect(within(panel).getByText(/Tuesday 24-11-2026: the daily report is waiting for approval/)).toBeTruthy();
    expect(within(panel).getByText(/Wednesday 25-11-2026: no daily report was filed/)).toBeTruthy();
    expect(screen.getByText('This week cannot be generated yet. See "Week rules" below.')).toBeTruthy();
    expect(screen.getByRole('region', { name: 'Choose the week' })).toBeTruthy();                      // still on the first step
    expect(screen.queryByRole('heading', { name: 'Details' })).toBeNull();
    expect((button('Build the report from the approved daily reports') as HTMLButtonElement).disabled).toBe(false);   // fix the dailies, then try again
  });

  it('Build is disabled until a project and a week are chosen', async () => {
    boardAnswer = { ...BOARD, projects: [...BOARD.projects, { ...BOARD.projects[0], projectId: 92, projectName: 'Beta' }] };
    renderAt('/status-report/weekly/new');
    await screen.findByRole('region', { name: 'Choose the week' });
    const build = () => button('Build the report from the approved daily reports') as HTMLButtonElement;
    expect((screen.getByLabelText('Project') as HTMLSelectElement).value).toBe('');                    // two projects: none is chosen for them
    expect(build().disabled).toBe(true);
    fireEvent.change(screen.getByLabelText('Week (Monday to Friday)'), { target: { value: '2026-11-25' } });
    expect(build().disabled).toBe(true);                                                               // still no project
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '92' } });
    expect(build().disabled).toBe(false);
  });

  it('"Rebuild" on the form asks before replacing what was typed, and does nothing on cancel', async () => {
    await openNewForm();
    type(summary(), 'My own text');
    post.mockClear();
    fireEvent.click(button('Rebuild from the approved daily reports'));
    expect(await screen.findByText('Replace what you have typed?')).toBeTruthy();
    expect(lastPost('/weekly/generate')).toBeUndefined();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(summary().value).toBe('My own text');
    expect(lastPost('/weekly/generate')).toBeUndefined();
  });

  it('"Rebuild" replaces the typed text once confirmed', async () => {
    await openNewForm();
    type(summary(), 'My own text');
    generateAnswer = () => ({ body: { projectId: 91, date: '2026-11-23', summary: '• 23-11-2026: Rebuilt' }, days: ['2026-11-23'] });
    fireEvent.click(button('Rebuild from the approved daily reports'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Rebuild' }));
    await waitFor(() => expect(summary().value).toBe('• 23-11-2026: Rebuilt'));
  });

  it('a saved report opens straight on the form (no "Choose the week"), with Rebuild while it is editable', async () => {
    renderAt('/status-report/weekly/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByRole('region', { name: 'Choose the week' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Rebuild from the approved daily reports' })).toBeTruthy();
  });

  it('is not offered on a report that cannot be edited', async () => {
    reports = { 7: REPORT({ state: 'SUBMITTED', editable: false, readOnlyReason: 'LOCKED' }) };
    renderAt('/status-report/weekly/7');
    await screen.findByRole('note');
    expect(screen.queryByRole('button', { name: /Rebuild from/ })).toBeNull();
  });
});

describe('a saved weekly report', () => {
  it('opens for edit, saves with its version, and a stale version keeps the typed text', async () => {
    renderAt('/status-report/weekly/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(summary().value).toBe('Saved summary');
    type(summary(), 'Edited summary');
    fireEvent.click(button('Save draft'));
    await screen.findByText('Draft saved.');
    expect(put.mock.calls[0][0]).toBe('/status-reports/weekly/7');
    expect(put.mock.calls[0][1]).toMatchObject({ summary: 'Edited summary', expectedVersion: 3 });

    put.mockImplementationOnce(() => respond(httpError(409, { error: 'This report was changed or locked since you opened it. Reload it.', reason: 'STALE_VERSION' })));
    type(summary(), 'Edited again');
    fireEvent.click(button('Save draft'));
    expect((await screen.findByRole('alert')).textContent).toContain('Your changes are still here and have not been saved.');
    expect(summary().value).toBe('Edited again');
  });

  it('a locked report is read-only, plainly worded, and shows its state', async () => {
    reports = { 7: REPORT({ state: 'SUBMITTED', editable: false, readOnlyReason: 'LOCKED' }) };
    renderAt('/status-report/weekly/7');
    expect(await screen.findByText('This report is waiting for approval and cannot be changed.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Save draft' })).toBeNull();
    expect(screen.queryByLabelText(/^Summary/, { selector: 'textarea' })).toBeNull();                                     // the read-only preview, not the form
  });

  it('LATE is labelled on the submission side: a pill and a note', async () => {
    reports = { 7: REPORT({ late: true }) };
    renderAt('/status-report/weekly/7');
    expect(await screen.findByText(/This report is late: a week's report is due by the end of the following Monday/)).toBeTruthy();
    expect(screen.getAllByText('Late').length).toBeGreaterThan(0);
  });

  it('an on-time report carries no late label', async () => {
    renderAt('/status-report/weekly/7');
    await screen.findByRole('heading', { name: 'Details' });
    expect(screen.queryByText(/This report is late/)).toBeNull();
    expect(screen.queryByText('Late')).toBeNull();
  });

  it('a sent-back report shows the reviewer\'s comment as plain text', async () => {
    reports = { 7: REPORT({ state: 'SENT_BACK', reviewComment: 'Add the <b>risks</b>' }) };
    renderAt('/status-report/weekly/7');
    expect(await screen.findByText('Add the <b>risks</b>')).toBeTruthy();
    expect(document.querySelector('b')).toBeNull();
  });

  it('a 403, a 404 and a bad address are each explained', async () => {
    reports = { 7: httpError(403), 8: httpError(404) };
    renderAt('/status-report/weekly/7');
    expect(await screen.findByText('You cannot see this report')).toBeTruthy();
    cleanup();
    renderAt('/status-report/weekly/8');
    expect(await screen.findByText('Report not found')).toBeTruthy();
    cleanup();
    renderAt('/status-report/weekly/abc');
    expect(await screen.findByText('That address is not a report.')).toBeTruthy();
  });
});
