// @vitest-environment jsdom
/**
 * The Admin / Super Admin "Report Excuses" page (P5), on the P2 endpoints. The API client is mocked at the HTTP layer so the real
 * react-query hooks run; what is asserted is which requests are made and what the person sees. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { ExcuseDto } from '../../api/statusReportReview';
import StatusReportExcuses from './StatusReportExcuses';

vi.mock('../../components/DatePicker', async () => import('../../lib/testStubs/DatePickerStub'));  // the real calendar has its own tests
vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn(), delete: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);
const del = vi.mocked(api.delete);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;

const PROJECTS = [{ id: 91, name: 'Alpha Platform' }, { id: 92, name: 'Beta Rollout' }];
const EXCUSE = (date: string, reason: string): ExcuseDto => ({ date, reason, excusedBy: 3, excusedByName: 'Pat Example', createdAt: '2026-11-27T08:00:00Z' });

let excuses: Record<number, ExcuseDto[] | Error>;
let projectsAnswer: unknown;

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<QueryClientProvider client={client}><StatusReportExcuses /></QueryClientProvider>);
}

beforeEach(() => {
  excuses = { 91: [EXCUSE('2026-11-10', 'Project was On Hold.'), EXCUSE('2026-11-11', 'Client holiday <b>x</b>')], 92: [] };
  projectsAnswer = PROJECTS;
  get.mockReset(); post.mockReset(); del.mockReset();
  get.mockImplementation((url: string, config?: unknown) => {
    if (url === '/projects/all') return respond(projectsAnswer);
    if (url === '/admin/status-report-excuses') return respond(excuses[(config as { params: { projectId: number } }).params.projectId] ?? []);
    return respond(httpError(500));
  });
});
afterEach(cleanup);

const project = () => screen.getByLabelText('Project') as HTMLSelectElement;
async function choose(id: number) {
  await waitFor(() => expect(project().options.length).toBeGreaterThan(1));
  fireEvent.change(project(), { target: { value: String(id) } });
}
const fill = (day: string, reason: string) => {
  fireEvent.change(screen.getByLabelText('Day'), { target: { value: day } });
  fireEvent.change(screen.getByLabelText(/^Reason/), { target: { value: reason } });
};
const submit = () => fireEvent.click(screen.getByRole('button', { name: 'Excuse this day' }));

describe('the list', () => {
  it('asks to choose a project first, and loads that project\'s excuses when one is chosen', async () => {
    renderPage();
    expect(await screen.findByText('Choose a project')).toBeTruthy();
    expect(get.mock.calls.some(c => c[0] === '/admin/status-report-excuses')).toBe(false);
    await choose(91);
    await screen.findByText('Project was On Hold.');
    expect(get).toHaveBeenCalledWith('/admin/status-report-excuses', { params: { projectId: 91 } });
  });

  it('shows day, reason and who excused it; reasons are plain text', async () => {
    renderPage();
    await choose(91);
    const rows = (await screen.findAllByRole('row')).slice(1);
    expect(rows).toHaveLength(2);
    expect(within(rows[0]).getByText('10-11-2026')).toBeTruthy();
    expect(within(rows[0]).getByText('Pat Example')).toBeTruthy();
    expect(within(rows[1]).getByText('Client holiday <b>x</b>')).toBeTruthy();
    expect(document.querySelector('td b')).toBeNull();
  });

  it('says so when nothing is excused', async () => {
    renderPage();
    await choose(92);
    expect(await screen.findByText('No excused days')).toBeTruthy();
  });

  it('403 (not an Admin or Super Admin) shows the ordinary not-authorized page', async () => {
    projectsAnswer = httpError(403, { error: 'Forbidden' });
    renderPage();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });

  it('403 on the excuse list also shows not-authorized', async () => {
    excuses[91] = httpError(403);
    renderPage();
    await choose(91);
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });

  it('a failed list load offers Retry', async () => {
    excuses[91] = httpError(500, { error: 'Boom' });
    renderPage();
    await choose(91);
    expect(await screen.findByText("Couldn't load the excuses")).toBeTruthy();
    excuses[91] = [EXCUSE('2026-11-10', 'Back again.')];
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Back again.')).toBeTruthy();
  });
});

describe('adding an excuse', () => {
  it('needs a project, a day and a reason, and says which is missing; nothing is sent', async () => {
    renderPage();
    await choose(91);
    await screen.findByText('Project was On Hold.');
    submit();
    expect((await screen.findByRole('alert')).textContent).toBe('Choose the day to excuse.');
    fireEvent.change(screen.getByLabelText('Day'), { target: { value: '2026-11-12' } });
    submit();
    expect(screen.getByRole('alert').textContent).toBe('A reason is required to excuse a day.');
    fireEvent.change(screen.getByLabelText(/^Reason/), { target: { value: '   ' } });
    submit();
    expect(screen.getByRole('alert').textContent).toBe('A reason is required to excuse a day.');
    expect(post).not.toHaveBeenCalled();
  });

  it('a reason over 500 characters is refused here', async () => {
    renderPage();
    await choose(91);
    await screen.findByText('Project was On Hold.');
    fill('2026-11-12', 'x'.repeat(501));
    submit();
    expect(screen.getByRole('alert').textContent).toContain('too long (max 500 characters)');
    expect(post).not.toHaveBeenCalled();
  });

  it('sends project, day and the trimmed reason, says so, clears the form and loads the list again', async () => {
    post.mockImplementation(() => respond(EXCUSE('2026-11-12', 'Server outage.')));
    renderPage();
    await choose(91);
    await screen.findByText('Project was On Hold.');
    const loads = get.mock.calls.filter(c => c[0] === '/admin/status-report-excuses').length;
    excuses[91] = [...(excuses[91] as ExcuseDto[]), EXCUSE('2026-11-12', 'Server outage.')];
    fill('2026-11-12', '  Server outage.  ');
    submit();
    await waitFor(() => expect(post).toHaveBeenCalledWith('/admin/status-report-excuses', { projectId: 91, date: '2026-11-12', reason: 'Server outage.' }));
    expect(await screen.findByText('2026-11-12 is excused.')).toBeTruthy();
    expect((screen.getByLabelText('Day') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText(/^Reason/) as HTMLTextAreaElement).value).toBe('');
    await waitFor(() => expect(get.mock.calls.filter(c => c[0] === '/admin/status-report-excuses').length).toBeGreaterThan(loads));
    expect(await screen.findAllByRole('row')).toHaveLength(4);
  });

  it.each([
    [409, 'That day is already excused.'],
    [422, 'You can only excuse a day that has passed.'],
    [403, 'Only an Admin or Super Admin can excuse a day.'],
  ])('shows the server\'s refusal (%i) as it came and keeps what was typed', async (status, message) => {
    post.mockImplementation(() => respond(httpError(status, { error: message })));
    renderPage();
    await choose(91);
    await screen.findByText('Project was On Hold.');
    fill('2026-11-12', 'Server outage.');
    submit();
    expect((await screen.findByRole('alert')).textContent).toBe(message);
    expect((screen.getByLabelText(/^Reason/) as HTMLTextAreaElement).value).toBe('Server outage.');
  });

  it('without a server message it falls back to a plain sentence', async () => {
    post.mockImplementation(() => respond(httpError(500, {})));
    renderPage();
    await choose(91);
    await screen.findByText('Project was On Hold.');
    fill('2026-11-12', 'Server outage.');
    submit();
    expect((await screen.findByRole('alert')).textContent).not.toBe('');
  });
});

describe('removing an excuse', () => {
  const removeButton = (day: string) => screen.findByRole('button', { name: `Remove the excuse for ${day}` });

  it('asks first, with focus on Cancel, and sends nothing until confirmed', async () => {
    renderPage();
    await choose(91);
    fireEvent.click(await removeButton('2026-11-10'));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Remove this excuse?')).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(del).not.toHaveBeenCalled();
  });

  it('confirming removes that day for that project, says so and loads the list again', async () => {
    del.mockImplementation(() => respond({ ok: true }));
    renderPage();
    await choose(91);
    fireEvent.click(await removeButton('2026-11-10'));
    excuses[91] = [EXCUSE('2026-11-11', 'Client holiday <b>x</b>')];
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remove excuse' }));
    await waitFor(() => expect(del).toHaveBeenCalledWith('/admin/status-report-excuses', { params: { projectId: 91, date: '2026-11-10' } }));
    expect(await screen.findByText('The excuse for 2026-11-10 was removed.')).toBeTruthy();
    await waitFor(() => expect(screen.queryByText('Project was On Hold.')).toBeNull());
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('shows the server\'s refusal and closes the dialog', async () => {
    del.mockImplementation(() => respond(httpError(409, { error: 'A report was already filed for the day after, so this excuse cannot be removed.' })));
    renderPage();
    await choose(91);
    fireEvent.click(await removeButton('2026-11-10'));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remove excuse' }));
    expect((await screen.findByRole('alert')).textContent).toBe('A report was already filed for the day after, so this excuse cannot be removed.');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByText('Project was On Hold.')).toBeTruthy();            // still listed: it was not removed
  });
});
