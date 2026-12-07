// @vitest-environment jsdom
/**
 * The Project Status pages: only the launch call and the in-app cards. The API client is mocked at the HTTP layer; what is
 * asserted is which request is made (and with which module), what the person sees, and that Retry fetches a fresh address.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { api } from '../api/client';
// CHANGED IN P3 and P5: "Status Report" (P3) and "Report Review" (P5) are native pages now (their tests are in statusReport/), so the
// StatusReportPage and ReportReviewPage and the "status" / "review" modules are gone from ProjectStatus. Every case that used them now uses ProjectWorkspacePage (same frame / card code), and the first test
// asserts neither a "status" nor a "review" launch is ever made.
import { ProjectWorkspacePage } from './ProjectStatus';

vi.mock('../api/client', () => ({ api: { get: vi.fn() } }));
const get = vi.mocked(api.get);

const LAUNCH = '/integration/status-app/launch';
const httpError = (status: number) => Object.assign(new Error('Request failed'), { response: { status, data: {} } });
const ok = (data: unknown) => Promise.resolve({ data } as never);

beforeEach(() => { get.mockReset(); });
afterEach(cleanup);

describe('the launch call', () => {
  it('only the "workspace" module is ever launched: filing and review are native pages now (no "status" or "review" launch)', async () => {
    get.mockReturnValue(ok({ configured: true, url: 'http://status.example.test/api/sso?token=t', reachable: true }));
    render(<ProjectWorkspacePage />);
    await waitFor(() => expect(get).toHaveBeenCalledWith(LAUNCH, { params: { module: 'workspace' } }));
    expect(get).not.toHaveBeenCalledWith(LAUNCH, { params: { module: 'status' } });
    expect(get).not.toHaveBeenCalledWith(LAUNCH, { params: { module: 'review' } });
  });

  it('"Project Workspace" asks for its own module, and its frame and cards carry its own title', async () => {
    get.mockReturnValue(ok({ configured: true, url: 'http://status.example.test/api/sso?token=w', reachable: true }));
    const { container } = render(<ProjectWorkspacePage />);
    await waitFor(() => expect(get).toHaveBeenCalledWith(LAUNCH, { params: { module: 'workspace' } }));
    await waitFor(() => expect(container.querySelector('iframe')?.getAttribute('title')).toBe('Project Workspace'));
    cleanup();
    get.mockRejectedValueOnce(httpError(403));
    render(<ProjectWorkspacePage />);
    expect(await screen.findByText('Project Workspace is not available to you')).toBeTruthy();
  });

  it('shows "Opening…" while the address is being fetched', () => {
    get.mockReturnValue(new Promise(() => { /* never settles */ }));
    render(<ProjectWorkspacePage />);
    expect(screen.getByText(/Opening Project Workspace/)).toBeTruthy();
  });

  it('puts the sign-in address in a frame titled for the page, and nothing else', async () => {
    get.mockReturnValue(ok({ configured: true, url: 'http://status.example.test/api/sso?token=abc', reachable: true }));
    const { container } = render(<ProjectWorkspacePage />);
    const frame = await waitFor(() => {
      const f = container.querySelector('iframe');
      expect(f).toBeTruthy();
      return f!;
    });
    expect(frame.getAttribute('title')).toBe('Project Workspace');
    expect(frame.getAttribute('src')).toBe('http://status.example.test/api/sso?token=abc');   // exactly as given: no theme/accent query added
  });

  it('does not add an appearance bridge: no message listener work and no extra query on the address', async () => {
    get.mockReturnValue(ok({ configured: true, url: 'http://status.example.test/api/sso?token=abc', reachable: true }));
    const { container } = render(<ProjectWorkspacePage />);
    await waitFor(() => expect(container.querySelector('iframe')).toBeTruthy());
    expect(container.querySelector('iframe')!.getAttribute('src')).not.toMatch(/theme|accent|appearance/i);
  });
});

describe('the unavailable cards', () => {
  it('not connected (the server says configured:false): a card with no Retry', async () => {
    get.mockReturnValue(ok({ configured: false }));
    render(<ProjectWorkspacePage />);
    expect(await screen.findByText('Project Workspace is not connected')).toBeTruthy();
    expect(screen.getByRole('alert').textContent).toContain('STATUS_APP_URL');
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
  });

  it('the service is unreachable: a card with Retry, and Retry fetches a fresh address and then shows the frame', async () => {
    get.mockReturnValueOnce(ok({ configured: true, url: 'http://status.example.test/api/sso?token=one', reachable: false }));
    const { container } = render(<ProjectWorkspacePage />);
    expect(await screen.findByText('Project Workspace service is unavailable')).toBeTruthy();
    expect(container.querySelector('iframe')).toBeNull();

    get.mockReturnValueOnce(ok({ configured: true, url: 'http://status.example.test/api/sso?token=two', reachable: true }));
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(container.querySelector('iframe')?.getAttribute('src')).toBe('http://status.example.test/api/sso?token=two'));
    expect(get).toHaveBeenCalledTimes(2);
  });

  it('a network or server error: a card with Retry', async () => {
    get.mockRejectedValueOnce(httpError(500));
    render(<ProjectWorkspacePage />);
    expect(await screen.findByText('Project Workspace could not be opened')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();

    get.mockReturnValueOnce(ok({ configured: true, url: 'http://status.example.test/api/sso?token=t', reachable: true }));
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByText('Project Workspace could not be opened')).toBeNull());
  });

  it('a 403 from the server (the authority) shows its own card, with no Retry', async () => {
    get.mockRejectedValueOnce(httpError(403));
    render(<ProjectWorkspacePage />);
    expect(await screen.findByText('Project Workspace is not available to you')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(get).toHaveBeenCalledTimes(1);
  });

  it('a late reply after leaving the page is ignored (no state update, no frame)', async () => {
    let resolve!: (v: never) => void;
    get.mockReturnValueOnce(new Promise<never>((r) => { resolve = r; }));
    const { container, unmount } = render(<ProjectWorkspacePage />);
    unmount();
    resolve({ data: { configured: true, url: 'http://status.example.test/x', reachable: true } } as never);
    await Promise.resolve();
    expect(container.querySelector('iframe')).toBeNull();
  });
});
