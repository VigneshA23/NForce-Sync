// @vitest-environment jsdom
/**
 * The PM's "Status Report POC" list page. The API client is mocked at the HTTP layer so the real react-query hook runs:
 * what is asserted is what the person sees and which request is made.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { MyPocProjectDto } from '../../api/statusReportPoc';
import StatusReportPocProjects from './StatusReportPocProjects';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), put: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);

const ROWS: MyPocProjectDto[] = [
  { projectId: 91, code: 'ALPHA', name: 'Alpha Platform', status: 'ACTIVE', pocUserId: 3, pocName: 'Asha Rao' },
  { projectId: 92, code: 'BETA', name: 'Beta Rollout', status: 'ON_HOLD', pocUserId: null, pocName: null },
  { projectId: 93, code: 'GAMMA', name: 'Gamma Archive', status: 'COMPLETED', pocUserId: null, pocName: null },
  { projectId: 94, code: 'DELTA', name: 'Delta Legacy', status: 'INACTIVE', pocUserId: 5, pocName: 'Ravi Kumar' },
];

function httpError(status: number, data: unknown = {}) {
  return Object.assign(new Error('Request failed'), { response: { status, data } });
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/projects/status-report-poc']}>
        <Routes>
          <Route path="/projects/status-report-poc" element={<StatusReportPocProjects />} />
          <Route path="/projects/:id/settings" element={<div data-testid="settings-page">settings</div>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => { get.mockReset(); });
afterEach(cleanup);

describe('StatusReportPocProjects', () => {
  it('asks the server for the signed-in PM\'s own projects', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    expect(get).toHaveBeenCalledWith('/projects/status-report-poc/mine');
  });

  it('shows a loading state first', async () => {
    get.mockImplementation(() => new Promise(() => {}));   // never answers
    renderPage();
    expect(screen.getByRole('status', { name: 'Loading your projects' })).toBeTruthy();
  });

  it('lists code, name, status and the current POC for every project, ON_HOLD and closed ones included, in the order sent', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    const bodyRows = (screen.getAllByRole('row') as HTMLTableRowElement[]).slice(1);   // drop the header row
    expect(bodyRows).toHaveLength(4);
    expect(bodyRows.map(r => r.cells[0].textContent)).toEqual(['ALPHA', 'BETA', 'GAMMA', 'DELTA']);
    expect(bodyRows.map(r => r.cells[1].textContent)).toEqual(['Alpha Platform', 'Beta Rollout', 'Gamma Archive', 'Delta Legacy']);
    expect(bodyRows.map(r => r.cells[2].textContent)).toEqual(['Active', 'On Hold', 'Completed', 'Inactive']);
    expect(bodyRows.map(r => r.cells[3].textContent)).toEqual(['Asha Rao', 'Not assigned', 'Not assigned', 'Ravi Kumar']);
  });

  it('every row has a Manage link to that project\'s settings page', async () => {
    get.mockResolvedValue({ data: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform');
    const links = screen.getAllByRole('link', { name: /^Manage the Status Report POC of / });
    expect(links.map(l => l.getAttribute('href'))).toEqual([
      '/projects/91/settings', '/projects/92/settings', '/projects/93/settings', '/projects/94/settings',
    ]);
    fireEvent.click(links[1]);
    await screen.findByTestId('settings-page');
  });

  it('says "You don\'t manage any projects yet" when the list is empty', async () => {
    get.mockResolvedValue({ data: [] });
    renderPage();
    await screen.findByText("You don't manage any projects yet");
    expect(screen.queryByRole('table')).toBeNull();
  });

  it('shows an error card with Retry when the service fails, and Retry asks again', async () => {
    get.mockRejectedValue(httpError(500, { error: 'Something went wrong' }));   // every attempt fails (the hook retries once by itself)
    renderPage();
    await screen.findByText("Couldn't load your projects");
    const before = get.mock.calls.length;
    get.mockResolvedValue({ data: ROWS });
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByText('Alpha Platform');
    await waitFor(() => expect(get.mock.calls.length).toBeGreaterThan(before));
  });

  it('is the ordinary "not authorized" page when the server refuses (anyone who is not an active PM), with no list', async () => {
    get.mockRejectedValue(httpError(403, { error: 'Only a Project Manager can manage Status Report POCs' }));
    renderPage();
    await screen.findByTestId('not-authorized');
    expect(screen.queryByRole('table')).toBeNull();
  });
});
