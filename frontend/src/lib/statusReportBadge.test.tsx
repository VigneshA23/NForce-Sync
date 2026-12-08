// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { api } from '../api/client';
import { useStatusReportPendingCount, type ReviewRowDto } from '../api/statusReportReview';
import { REPORT_REVIEW_PATH, STATUS_REPORT_APPROVALS_PATH } from './nav';
import { statusReportBadgeFor } from './statusReportBadge';

vi.mock('../api/client', () => ({ api: { get: vi.fn() } }));
const get = vi.mocked(api.get);

const ROW = (over: Partial<ReviewRowDto>): ReviewRowDto => ({
  id: 1, projectId: 91, projectName: 'Alpha', ownerId: 5, ownerName: 'Asha Example', state: 'SUBMITTED', periodDate: '2026-11-26',
  title: 't', updatedAt: '2026-11-26T10:00:00Z', canDecide: true, ...over,
});

describe('statusReportBadgeFor: which count a sidebar item shows', () => {
  const counts = { lead: 19, pm: 4 };
  it('Status Report Approvals shows the Team Lead count and Report Review the Project Manager count', () => {
    expect(statusReportBadgeFor({ path: STATUS_REPORT_APPROVALS_PATH }, counts)).toBe(19);
    expect(statusReportBadgeFor({ path: REPORT_REVIEW_PATH }, counts)).toBe(4);
  });
  it('is keyed by path, so a Team Lead who is also a PM keeps two different numbers, and other items are untouched', () => {
    expect(statusReportBadgeFor({ path: '/team/approvals' }, counts)).toBeUndefined();
    expect(statusReportBadgeFor({ path: '/projects/approvals' }, counts)).toBeUndefined();
    expect(statusReportBadgeFor({}, counts)).toBeUndefined();
  });
});

describe('useStatusReportPendingCount', () => {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{children}</QueryClientProvider>
  );
  beforeEach(() => { get.mockReset(); });
  afterEach(cleanup);

  it('counts the pending reports this person can decide, and no approved, rejected or not-theirs ones', async () => {
    get.mockResolvedValue({
      data: [
        ROW({ id: 1 }), ROW({ id: 2 }), ROW({ id: 3 }),
        ROW({ id: 4, canDecide: false }),                 // pending, but held by someone else (a PM before the report escalates)
        ROW({ id: 5, state: 'APPROVED' }), ROW({ id: 6, state: 'SENT_BACK' }),
      ],
    });
    const { result } = renderHook(() => useStatusReportPendingCount(true, 'daily'), { wrapper });
    await waitFor(() => expect(result.current).toBe(3));
    expect(get).toHaveBeenCalledWith('/status-reports/review', { params: {} });     // the same unfiltered daily request the page makes
  });

  it('asks for the weekly queue with ?type=weekly', async () => {
    get.mockResolvedValue({ data: [ROW({ id: 9 })] });
    const { result } = renderHook(() => useStatusReportPendingCount(true, 'weekly'), { wrapper });
    await waitFor(() => expect(result.current).toBe(1));
    expect(get).toHaveBeenCalledWith('/status-reports/review', { params: { type: 'weekly' } });
  });

  it('is 0 and asks nothing when it is off (a person who leads no project)', () => {
    const { result } = renderHook(() => useStatusReportPendingCount(false), { wrapper });
    expect(result.current).toBe(0);
    expect(get).not.toHaveBeenCalled();
  });

  it('is 0 when the server refuses (403: nothing in scope), not an error in the sidebar', async () => {
    get.mockRejectedValue(Object.assign(new Error('Forbidden'), { response: { status: 403, data: {} } }));
    const { result } = renderHook(() => useStatusReportPendingCount(true), { wrapper });
    await waitFor(() => expect(get).toHaveBeenCalled());
    expect(result.current).toBe(0);
  });
});
