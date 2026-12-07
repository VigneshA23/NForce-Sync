// @vitest-environment jsdom
/**
 * The Admin "Status Report POC coverage" page: read-only list of Active and On Hold projects with no usable POC. The API client is
 * mocked at the HTTP layer so the real react-query hook runs; what is asserted is what the Admin sees and which request is made.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { MissingPocProjectDto } from '../../api/statusReportPoc';
import StatusReportPocCoverage, { REASON_LABEL, remindMessage } from './StatusReportPocCoverage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));
const showToast = vi.fn();
vi.mock('../../lib/toast', () => ({ useToast: () => ({ showToast, show: vi.fn() }) }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const ROWS: MissingPocProjectDto[] = [
  { projectId: 1, code: 'ALPHA', name: 'Alpha Platform', status: 'ACTIVE', pmId: 20, pmName: 'Priya Nair', reason: 'NO_POC', pocName: null },
  { projectId: 2, code: 'BETA', name: 'Beta Rollout', status: 'ON_HOLD', pmId: 21, pmName: 'Nora New', reason: 'POC_NO_LONGER_VALID', pocName: 'Asha Rao' },
  { projectId: 3, code: 'GAMMA', name: 'Gamma Orphan', status: 'ACTIVE', pmId: null, pmName: null, reason: 'NO_POC', pocName: null },
];

function httpError(status: number, data: unknown = {}) {
  return Object.assign(new Error('Request failed'), { response: { status, data } });
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(<QueryClientProvider client={client}><StatusReportPocCoverage /></QueryClientProvider>);
}

beforeEach(() => { get.mockReset(); post.mockReset(); showToast.mockReset(); });
afterEach(cleanup);

describe('StatusReportPocCoverage', () => {
  it('asks the server for the coverage list', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    expect(get).toHaveBeenCalledWith('/admin/status-report-poc/missing');
  });

  it('shows a row per project with code, name, status, Project Manager and the reason, in the order the server sent', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    const rows = screen.getAllByRole('row').slice(1);                       // skip the header row
    expect(rows).toHaveLength(3);
    expect(within(rows[0]).getByText('ALPHA')).toBeTruthy();
    expect(within(rows[0]).getByText('Active')).toBeTruthy();
    expect(within(rows[0]).getByText('Priya Nair')).toBeTruthy();
    expect(within(rows[0]).getByText('No POC set')).toBeTruthy();
    expect(within(rows[1]).getByText('On Hold')).toBeTruthy();
    expect(within(rows[1]).getByText('POC no longer valid')).toBeTruthy();
    expect(within(rows[1]).getByText('Asha Rao')).toBeTruthy();            // who is stored but no longer qualifies
    expect(within(rows[2]).getByText('—')).toBeTruthy();                   // no Project Manager on record
  });

  it('uses exactly the two agreed reason texts', () => {
    expect(REASON_LABEL).toEqual({ NO_POC: 'No POC set', POC_NO_LONGER_VALID: 'POC no longer valid' });
  });

  it('has the column headings and no editing controls: no inputs, no links (the only button is Remind PMs)', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    for (const heading of ['Code', 'Project', 'Status', 'Project Manager', 'Reason']) {
      expect(screen.getByRole('columnheader', { name: heading })).toBeTruthy();
    }
    expect(screen.queryAllByRole('textbox')).toHaveLength(0);
    expect(screen.queryAllByRole('link')).toHaveLength(0);
  });

  it('says so when every project has a POC', async () => {
    get.mockResolvedValue({ data: [] });
    renderPage();
    expect(await screen.findByText('Every Active and On Hold project has a Status Report POC')).toBeTruthy();
    expect(screen.queryByRole('table')).toBeNull();
  });

  it('is the ordinary "not authorized" page for anyone the server refuses', async () => {
    get.mockRejectedValue(httpError(403, { error: 'Forbidden' }));
    renderPage();
    await screen.findByTestId('not-authorized');
    expect(screen.queryByRole('table')).toBeNull();
  });

  it('shows an error card with Retry when the server fails, and Retry asks again', async () => {
    // the hook retries a non-403 failure once by itself, so the first two calls fail before the error card shows
    get.mockRejectedValueOnce(httpError(500, { error: 'Something went wrong. Please try again or contact support.' }));
    get.mockRejectedValueOnce(httpError(500, { error: 'Something went wrong. Please try again or contact support.' }));
    get.mockResolvedValueOnce({ data: ROWS });
    renderPage();
    await screen.findByText("Couldn't load the list");
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByText('Alpha Platform');
    expect(get).toHaveBeenCalledTimes(3);
  });

  it('shows a loading state first', async () => {
    get.mockReturnValue(new Promise(() => {}));
    renderPage();
    await waitFor(() => expect(screen.getByRole('status', { name: 'Loading projects without a POC' })).toBeTruthy());
  });
});

describe('StatusReportPocCoverage — Remind PMs', () => {
  const remindButton = () => screen.getByRole('button', { name: /^(Remind PMs|Reminding…)$/ }) as HTMLButtonElement;

  it('is a button that is only enabled when something is listed', async () => {
    get.mockResolvedValue({ data: [] });
    renderPage();
    await screen.findByText('Every Active and On Hold project has a Status Report POC');
    expect(remindButton().disabled).toBe(true);
  });

  it('posts once to the remind endpoint and reports how many were sent and how many skipped, and why', async () => {
    get.mockResolvedValue({ data: ROWS });
    post.mockResolvedValue({ data: { sent: 2, skippedAlreadyNudged: 1, skippedPmInactive: 1 } });
    renderPage();
    await screen.findByText('Alpha Platform');
    expect(remindButton().disabled).toBe(false);

    fireEvent.click(remindButton());

    await waitFor(() => expect(showToast).toHaveBeenCalledWith('success', 'Reminders sent: 2. Skipped: 2 (1 already reminded, 1 PM inactive).'));
    expect(post).toHaveBeenCalledTimes(1);
    expect(post).toHaveBeenCalledWith('/admin/status-report-poc/remind-pms');
  });

  it('is disabled while a request is in flight, so a double click sends one request', async () => {
    get.mockResolvedValue({ data: ROWS });
    let finish: (v: unknown) => void = () => {};
    post.mockReturnValue(new Promise(resolve => { finish = resolve; }));
    renderPage();
    await screen.findByText('Alpha Platform');

    fireEvent.click(remindButton());
    await waitFor(() => expect(remindButton().disabled).toBe(true));
    expect(remindButton().textContent).toBe('Reminding…');
    fireEvent.click(remindButton());
    expect(post).toHaveBeenCalledTimes(1);

    finish({ data: { sent: 0, skippedAlreadyNudged: 3, skippedPmInactive: 0 } });
    await waitFor(() => expect(remindButton().disabled).toBe(false));
  });

  it("shows the server's message as an error toast when the reminder table is not there (503) and changes nothing on the page", async () => {
    get.mockResolvedValue({ data: ROWS });
    const message = 'Reminders are not available yet: this database does not have the reminder table (V120). Nothing was sent.';
    post.mockRejectedValue(httpError(503, { error: message }));
    renderPage();
    await screen.findByText('Alpha Platform');

    fireEvent.click(remindButton());

    await waitFor(() => expect(showToast).toHaveBeenCalledWith('error', message));
    expect(showToast).not.toHaveBeenCalledWith('success', expect.anything());
    expect(screen.getByText('Alpha Platform')).toBeTruthy();
    expect(get).toHaveBeenCalledTimes(1);                         // the list is not reloaded or altered
  });

  it('the message format is exactly: sent, then skipped with its two reasons', () => {
    expect(remindMessage({ sent: 0, skippedAlreadyNudged: 0, skippedPmInactive: 0 })).toBe('Reminders sent: 0. Skipped: 0 (0 already reminded, 0 PM inactive).');
    expect(remindMessage({ sent: 5, skippedAlreadyNudged: 2, skippedPmInactive: 3 })).toBe('Reminders sent: 5. Skipped: 5 (2 already reminded, 3 PM inactive).');
  });
});
