// @vitest-environment jsdom
/**
 * The PM's project settings page (Status Report POC). The API client is mocked at the HTTP layer so the real react-query hooks
 * run; what is asserted is what the person sees and what is sent: the field only for the project's PM (403 = not authorized),
 * the saved POC preselected, a debounced server-side search, the empty / loading / error states, the save and its toast, and
 * the 409 / 422 messages.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { StatusReportPocDto } from '../../api/statusReportPoc';
import ProjectSettings from './ProjectSettings';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), put: vi.fn() } }));
const showToast = vi.fn();
vi.mock('../../lib/toast', () => ({ useToast: () => ({ showToast, show: vi.fn() }) }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);
const put = vi.mocked(api.put);

const STATE: StatusReportPocDto = {
  pocUserId: 3, pocName: 'Asha Rao', version: 4, projectStatus: 'ACTIVE', projectCode: 'ARENA', projectName: 'Nforce Arena',
};
const CANDIDATES = [{ id: 2, fullName: 'Ravi Kumar' }, { id: 3, fullName: 'Asha Rao' }];
const SPRINT_PLAN = {
  projectId: 91, projectCode: 'ARENA', projectName: 'Nforce Arena', projectStatus: 'ACTIVE', closed: false, projectStartDate: '2026-11-02',
  sprints: [{ number: 3, startDate: '2026-11-02', endDate: '2026-11-27' }],
};

function httpError(status: number, data: unknown = {}) {
  return Object.assign(new Error('Request failed'), { response: { status, data } });
}

/** Routes the mocked client: the POC state, and the candidate search (answered per `q`). */
function serve(state: StatusReportPocDto | Error = STATE, candidates: (q: string | undefined) => unknown = () => CANDIDATES) {
  get.mockImplementation(async (url: string, config?: { params?: { q?: string } }) => {
    if (url.endsWith('/candidates')) return { data: candidates(config?.params?.q) };
    if (url.endsWith('/sprint-plan')) return { data: SPRINT_PLAN };   // the sprint plan card has its own request
    if (state instanceof Error) throw state;
    return { data: state };
  });
}

const candidateQueries = () => get.mock.calls
  .filter(([url]) => String(url).endsWith('/candidates'))
  .map(([, config]) => (config as { params?: { q?: string } } | undefined)?.params?.q ?? '');

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 }, mutations: { retry: false } } });
  const utils = render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/projects/91/settings']}>
        <Routes>
          <Route path="/projects/:id/settings" element={<ProjectSettings />} />
          <Route path="/projects/dashboard" element={<div>dashboard</div>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { ...utils, client };
}

const field = () => screen.getByRole('combobox', { name: 'Status report POC' }) as HTMLInputElement;
const saveButton = () => screen.getByRole('button', { name: /^(Save|Saving…)$/ }) as HTMLButtonElement;

beforeEach(() => { get.mockReset(); put.mockReset(); showToast.mockReset(); });
afterEach(cleanup);

describe('ProjectSettings', () => {
  it('also shows the project\'s sprint plan under the POC, for the same PM', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    expect(await screen.findByText('Sprint 3')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Sprint plan' })).toBeTruthy();
    expect(get).toHaveBeenCalledWith('/projects/91/sprint-plan');
  });

  it('shows the project and the saved POC preselected', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    expect(screen.getByText('Project settings · ARENA')).toBeTruthy();
    expect(field().value).toBe('Asha Rao');
    expect(saveButton().disabled).toBe(true); // nothing changed yet
  });

  it('is the ordinary "not authorized" page for anyone who is not this project\'s PM, and never renders the field', async () => {
    serve(httpError(403, { error: 'Only the Project Manager of this project can manage its Status Report POC' }));
    renderPage();
    await screen.findByTestId('not-authorized');
    expect(screen.queryByRole('combobox')).toBeNull();
  });

  it('shows an error card with Retry when the service fails, and Retry asks again', async () => {
    serve(httpError(500, { error: 'Something went wrong' }));
    renderPage();
    await screen.findByText("Couldn't load the project settings");
    const before = get.mock.calls.length;
    serve(STATE);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByText('Nforce Arena');
    expect(get.mock.calls.length).toBeGreaterThan(before);
  });

  it('says reporting is paused for an On Hold project but still lets the PM change the POC', async () => {
    serve({ ...STATE, projectStatus: 'ON_HOLD' });
    renderPage();
    await screen.findByText('Reporting is paused while this project is On Hold.');
    expect(field().disabled).toBe(false);
  });

  it('locks the field for a closed project and says why', async () => {
    serve({ ...STATE, projectStatus: 'COMPLETED' });
    renderPage();
    await screen.findByText(/This project is closed/);
    expect(field().disabled).toBe(true);
    expect(saveButton().disabled).toBe(true);
  });

  it('asks the server for the unfiltered list when opened, then searches once typing pauses (debounced)', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    await waitFor(() => expect(candidateQueries()).toContain(''));

    fireEvent.change(field(), { target: { value: 'R' } });
    fireEvent.change(field(), { target: { value: 'Ra' } });
    fireEvent.change(field(), { target: { value: 'Rav' } });
    await waitFor(() => expect(candidateQueries()).toContain('Rav'));
    // the intermediate keystrokes never reached the server
    expect(candidateQueries()).not.toContain('R');
    expect(candidateQueries()).not.toContain('Ra');
  });

  it('says "No active allocated users match" when the search finds nobody', async () => {
    serve(STATE, q => (q === 'zzz' ? [] : CANDIDATES));
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.change(field(), { target: { value: 'zzz' } });
    await screen.findByText('No active allocated users match');
  });

  it('saves the picked person with the version that was read, then confirms with a toast', async () => {
    serve();
    put.mockResolvedValue({ data: { ...STATE, pocUserId: 2, pocName: 'Ravi Kumar', version: 5 } });
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.click(await screen.findByRole('option', { name: 'Ravi Kumar' }));
    expect(field().value).toBe('Ravi Kumar');
    expect(saveButton().disabled).toBe(false);

    fireEvent.click(saveButton());
    await waitFor(() => expect(put).toHaveBeenCalledWith('/projects/91/status-report-poc', { userId: 2, expectedVersion: 4 }));
    await waitFor(() => expect(showToast).toHaveBeenCalledWith('success', 'Status report POC updated'));
    expect(field().value).toBe('Ravi Kumar');
    expect(saveButton().disabled).toBe(true); // saved: nothing left to save
  });

  it('picking the person who is already the POC leaves nothing to save', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.click(await screen.findByRole('option', { name: 'Asha Rao' }));
    expect(saveButton().disabled).toBe(true);
  });

  it('on a 409 it shows the current POC and an inline message, and does not toast success', async () => {
    serve();
    put.mockRejectedValue(httpError(409, {
      error: 'The Status Report POC was changed by someone else. Reload to see the current one.',
      reason: 'VERSION_CONFLICT',
      current: { ...STATE, pocUserId: 9, pocName: 'Meena Iyer', version: 7 },
    }));
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.click(await screen.findByRole('option', { name: 'Ravi Kumar' }));
    fireEvent.click(saveButton());

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('Someone else changed the POC');
    await waitFor(() => expect(field().value).toBe('Meena Iyer'));
    expect(showToast).not.toHaveBeenCalled();
  });

  it('on a 422 it shows the server\'s reason inline', async () => {
    serve();
    put.mockRejectedValue(httpError(422, { error: 'That user is not allocated to this project today', reason: 'NOT_ALLOCATED' }));
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.click(await screen.findByRole('option', { name: 'Ravi Kumar' }));
    fireEvent.click(saveButton());
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toBe('That user is not allocated to this project today');
    expect(showToast).not.toHaveBeenCalled();
  });

  it('Cancel drops an unsaved pick and shows the saved POC again', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.focus(field());
    fireEvent.click(await screen.findByRole('option', { name: 'Ravi Kumar' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(field().value).toBe('Asha Rao');
    expect(put).not.toHaveBeenCalled();
  });
});

// ================================================================================ Story 2: Clear POC

const SENTENCE = 'No daily reports will be filed until a new POC is set.';
const clearButton = () => screen.getByRole('button', { name: 'Clear POC' }) as HTMLButtonElement;
const dialog = () => screen.getByRole('dialog', { name: 'Clear the Status Report POC?' });

describe('ProjectSettings — Clear POC', () => {
  it('shows the Clear POC button only when a POC is set and the project is not closed', async () => {
    serve();
    const first = renderPage();
    await screen.findByText('Nforce Arena');
    expect(screen.getByRole('button', { name: 'Clear POC' })).toBeTruthy();
    first.unmount();

    serve({ ...STATE, pocUserId: null, pocName: null, version: 0 });
    const second = renderPage();
    await screen.findByText('Nforce Arena');
    expect(screen.queryByRole('button', { name: 'Clear POC' })).toBeNull();
    second.unmount();

    serve({ ...STATE, projectStatus: 'COMPLETED' });
    renderPage();
    await screen.findByText('Nforce Arena');
    expect(screen.queryByRole('button', { name: 'Clear POC' })).toBeNull();
  });

  it('is still offered on an On Hold project (it is not closed)', async () => {
    serve({ ...STATE, projectStatus: 'ON_HOLD' });
    renderPage();
    await screen.findByText('Nforce Arena');
    expect(screen.getByRole('button', { name: 'Clear POC' })).toBeTruthy();
  });

  it('opens the confirm dialog with the exact sentence in its own paragraph and focus on Cancel, sending nothing yet', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.click(clearButton());

    const d = dialog();
    const paragraph = within(d).getByText(SENTENCE);
    expect(paragraph.tagName).toBe('P');
    expect(paragraph.textContent).toBe(SENTENCE);
    expect(within(d).getByRole('button', { name: 'Cancel' })).toBe(document.activeElement);
    expect(put).not.toHaveBeenCalled();
  });

  it('Cancel sends nothing, closes the dialog, keeps the POC and puts focus back on the Clear button', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.click(clearButton());
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Cancel' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(put).not.toHaveBeenCalled();
    expect(field().value).toBe('Asha Rao');
    await waitFor(() => expect(document.activeElement).toBe(clearButton()));
  });

  it('Escape also closes it without sending anything', async () => {
    serve();
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.click(clearButton());
    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(put).not.toHaveBeenCalled();
  });

  it('Confirm sends {userId: null, expectedVersion}, toasts, returns the field to "Not set" and refreshes the project list', async () => {
    serve();
    put.mockResolvedValue({ data: { ...STATE, pocUserId: null, pocName: null, version: 5 } });
    const { client } = renderPage();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    await screen.findByText('Nforce Arena');

    fireEvent.click(clearButton());
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Clear POC' }));

    await waitFor(() => expect(put).toHaveBeenCalledTimes(1));
    expect(put).toHaveBeenCalledWith('/projects/91/status-report-poc', { userId: null, expectedVersion: 4 });
    await waitFor(() => expect(showToast).toHaveBeenCalledWith('success', 'Status report POC cleared'));
    await waitFor(() => expect(field().value).toBe(''));
    expect(field().placeholder).toBe('Not set — search by name…');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.queryByRole('button', { name: 'Clear POC' })).toBeNull();   // nothing left to clear
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['status-report-poc', 'mine'] });
    await waitFor(() => expect(document.activeElement).toBe(field()));
  });

  it('on a 409 the dialog closes, the current POC is shown with the inline message, and there is no success toast', async () => {
    serve();
    put.mockRejectedValue(httpError(409, {
      error: 'The Status Report POC was changed by someone else.', reason: 'VERSION_CONFLICT',
      current: { ...STATE, pocUserId: 5, pocName: 'Mina Das', version: 7 },
    }));
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.click(clearButton());
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Clear POC' }));

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toMatch(/Someone else changed the POC/);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(field().value).toBe('Mina Das'));
    expect(showToast).not.toHaveBeenCalled();
    await waitFor(() => expect(document.activeElement).toBe(clearButton()));
  });

  it("on any other error the dialog closes and the server's message shows inline", async () => {
    serve();
    put.mockRejectedValue(httpError(500, { error: 'Something went wrong. Please try again or contact support.' }));
    renderPage();
    await screen.findByText('Nforce Arena');
    fireEvent.click(clearButton());
    fireEvent.click(within(dialog()).getByRole('button', { name: 'Clear POC' }));

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toBe('Something went wrong. Please try again or contact support.');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(field().value).toBe('Asha Rao');
    expect(showToast).not.toHaveBeenCalled();
  });
});
