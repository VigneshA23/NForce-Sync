// @vitest-environment jsdom
/**
 * The Weekly tab of the Status Report page: the week calendar (statuses, links, "still to file"), the counters and the weekly list.
 * The API client is mocked at the HTTP layer so the real react-query hooks run. @example.test / fictional names only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { WeekDto, WeekStatus, WeeklyBoardDto, WeeklyRowDto } from '../../api/statusReportWeekly';
import StatusReportPage from './StatusReportPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const respond = (v: unknown) => (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;

const DAILY_BOARD = { today: '2026-12-08', workingDay: true, counts: {}, projects: [{ projectId: 91, projectName: 'Alpha Platform', canFile: true, reportingFrom: '2026-11-01', days: [], missing: [], nextRequired: null }] };

const week = (start: string, status: WeekStatus, reportId: number | null = null): WeekDto => {
  const d = new Date(`${start}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + 4);
  const end = d.toISOString().slice(0, 10);
  return { weekStart: start, weekEnd: end, status, reportId, orphaned: status === 'previous_poc', note: status === 'previous_poc' ? 'Filed by a previous POC, file again' : null, opensOn: end, dueBy: start };
};

const STATUSES: WeekStatus[] = ['approved', 'submitted', 'draft', 'sent_back', 'previous_poc', 'holiday', 'excused', 'missed', 'late', 'due', 'not_open'];
const STARTS = ['2026-10-05', '2026-10-12', '2026-10-19', '2026-10-26', '2026-11-02', '2026-11-09', '2026-11-16', '2026-11-23', '2026-11-30', '2026-12-07', '2026-12-14'];

const BOARD: WeeklyBoardDto = {
  today: '2026-12-08', thisWeekStart: '2026-12-07', backWeeks: 4,
  counts: { DRAFT: 1, SUBMITTED: 2, APPROVED: 3, SENT_BACK: 0 },
  projects: [{
    projectId: 91, projectName: 'Alpha Platform', canFile: true, adminOverride: false, firstOwedWeek: '2026-10-05',
    weeks: STATUSES.map((s, i) => week(STARTS[i], s, ['approved', 'submitted', 'draft', 'sent_back', 'previous_poc'].includes(s) ? 200 + i : null)),
    missing: [
      { weekStart: '2026-11-30', status: 'late', reportId: null, orphaned: false },
      { weekStart: '2026-11-23', status: 'missed', reportId: null, orphaned: false },
    ],
    nextRequired: '2026-11-23',
  }],
};

const ROWS: WeeklyRowDto[] = [
  { id: 301, projectId: 91, projectName: 'Alpha Platform', ownerId: 1, ownerName: 'Asha Example', ownedByMe: true, state: 'SUBMITTED',
    weekStart: '2026-11-30', weekEnd: '2026-12-04', title: 'Weekly - Alpha Platform - 2026-11-30 to 2026-12-04', updatedAt: '2026-12-04T10:00:00Z', editable: false },
  { id: 302, projectId: 91, projectName: 'Alpha Platform', ownerId: 2, ownerName: 'Ravi Example', ownedByMe: false, state: 'SENT_BACK',
    weekStart: '2026-11-23', weekEnd: '2026-11-27', title: '<b>bold</b> & <script>x</script>', updatedAt: '2026-11-27T10:00:00Z', editable: false },
];

let weeklyBoard: unknown;
let weeklyList: unknown;

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname + l.search}</div>; }

function renderWeekly(path = '/status-report?tab=weekly') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/status-report" element={<StatusReportPage />} />
          <Route path="*" element={<Where />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  weeklyBoard = BOARD;
  weeklyList = ROWS;
  get.mockReset(); post.mockReset();
  get.mockImplementation((url: string) => {
    if (url === '/status-reports/board') return respond(DAILY_BOARD);
    if (url === '/status-reports/weekly/board') return respond(weeklyBoard);
    if (url === '/status-reports/weekly') return respond(weeklyList);
    return respond([]);
  });
});
afterEach(cleanup);

const cell = (start: string) => document.querySelector(`[data-week="${start}"]`) as HTMLElement;

describe('opening the Weekly tab', () => {
  it('?tab=weekly opens it, asks only for the weekly board and list, and shows the counters', async () => {
    renderWeekly();
    const group = await screen.findByRole('group', { name: 'Your weekly reports by state' });
    expect(screen.getByRole('tab', { name: 'Weekly' }).getAttribute('aria-selected')).toBe('true');
    expect(group.querySelector('[data-counter="SUBMITTED"]')!.textContent).toBe('Waiting for approval2');
    expect(group.querySelector('[data-counter="APPROVED"]')!.textContent).toBe('Approved3');
    const urls = get.mock.calls.map(c => c[0]);
    expect(urls).toContain('/status-reports/weekly/board');
    expect(urls).toContain('/status-reports/weekly');
  });

  it('the header button starts a weekly report for the only project', async () => {
    renderWeekly();
    const link = await screen.findByRole('link', { name: /New weekly report/ });
    expect(link.getAttribute('href')).toBe('/status-report/weekly/new?projectId=91');
    expect(screen.queryByRole('link', { name: /New daily report/ })).toBeNull();
  });
});

describe('the week calendar', () => {
  it('shows each week with its status in words, and links only the weeks that can be opened or filed', async () => {
    renderWeekly();
    await screen.findByRole('list', { name: 'Weeks' });
    // a filed week opens its report; a due, late or not-yet-open week starts a report for that Monday
    expect(within(cell('2026-10-05')).getByRole('link').getAttribute('href')).toBe('/status-report/weekly/200');
    expect(within(cell('2026-12-07')).getByRole('link').getAttribute('href')).toBe('/status-report/weekly/new?projectId=91&week=2026-12-07');   // due
    expect(within(cell('2026-11-30')).getByRole('link').getAttribute('href')).toBe('/status-report/weekly/new?projectId=91&week=2026-11-30');   // late: still fileable
    expect(within(cell('2026-12-14')).getByRole('link').getAttribute('href')).toBe('/status-report/weekly/new?projectId=91&week=2026-12-14');   // not open yet: a draft may be started
    // holiday, excused and missed (past the limit) have no link for the POC
    for (const start of ['2026-11-09', '2026-11-16', '2026-11-23']) expect(within(cell(start)).queryByRole('link')).toBeNull();
    // every cell carries its status in words (a colour is never the only signal)
    expect(cell('2026-11-30').textContent).toContain('Late');
    expect(cell('2026-11-23').textContent).toContain('Missed');
    expect(cell('2026-11-09').textContent).toContain('Holiday');
    expect(cell('2026-12-07').getAttribute('data-status')).toBe('due');
  });

  it('lists the weeks still to file with the back-limit rule, linking the ones the POC may still file', async () => {
    renderWeekly();
    const note = (await screen.findByText('Still to file')).parentElement!;
    expect(within(note).getByRole('link', { name: 'Week of 30-11-2026 (Late)' }).getAttribute('href')).toBe('/status-report/weekly/new?projectId=91&week=2026-11-30');
    expect(within(note).getByText('Week of 23-11-2026 (Missed)')).toBeTruthy();                      // past the limit: text, no link
    expect(within(note).queryByRole('link', { name: /23-11-2026/ })).toBeNull();
    expect(within(note).getByText(/up to 4 weeks back\. Older weeks need an Admin or Super Admin\./)).toBeTruthy();
  });

  it('the legend names every status', async () => {
    renderWeekly();
    const legend = await screen.findByRole('list', { name: 'What the colours mean' });
    for (const s of ['Approved', 'Due now', 'Late (can still be filed)', 'Missed (only an Admin can file it)', 'Not open yet', 'Excused', 'Holiday week']) {
      expect(within(legend).getByText(s)).toBeTruthy();
    }
  });

  it('a project that does not owe weeks yet says when weekly reporting starts', async () => {
    weeklyBoard = { ...BOARD, projects: [{ ...BOARD.projects[0], weeks: [], missing: [], nextRequired: null, firstOwedWeek: '2026-12-14' }] };
    renderWeekly();
    expect(await screen.findByText('Weekly reporting for this project starts with the week of 14-12-2026.')).toBeTruthy();
  });

  it('an Admin filing as an override may open a missed week', async () => {
    weeklyBoard = { ...BOARD, projects: [{ ...BOARD.projects[0], adminOverride: true }] };
    renderWeekly();
    await screen.findByRole('list', { name: 'Weeks' });
    expect(within(cell('2026-11-23')).getByRole('link').getAttribute('href')).toBe('/status-report/weekly/new?projectId=91&week=2026-11-23');
  });
});

describe('the weekly list', () => {
  it('shows each report with its week range and renders report text as plain text', async () => {
    renderWeekly();
    const table = await screen.findByRole('table');
    expect(within(table).getByText('30-11-2026 to 04-12-2026')).toBeTruthy();
    expect(within(table).getByText('<b>bold</b> & <script>x</script>')).toBeTruthy();           // text, not markup
    expect(table.querySelector('b, script')).toBeNull();
    expect(within(table).getByRole('link', { name: 'View Weekly - Alpha Platform - 2026-11-30 to 2026-12-04' }).getAttribute('href')).toBe('/status-report/weekly/301');
  });

  it('"Use as new" copies through the weekly endpoint and opens the new draft', async () => {
    post.mockImplementation(() => respond({ id: 999, version: 0, issues: [] }));
    renderWeekly();
    fireEvent.click(await screen.findByRole('button', { name: 'Use Weekly - Alpha Platform - 2026-11-30 to 2026-12-04 as new' }));
    await waitFor(() => expect(screen.getByTestId('where').textContent).toBe('/status-report/weekly/999'));
    expect(post.mock.calls[0][0]).toBe('/status-reports/weekly/301/copy');
  });

  it('says so when there are none, and when a search finds none', async () => {
    weeklyList = [];
    renderWeekly();
    expect(await screen.findByText('No weekly reports yet')).toBeTruthy();
    fireEvent.change(screen.getByPlaceholderText('Search weekly reports'), { target: { value: 'zzz' } });
    expect(await screen.findByText('No weekly reports match your search')).toBeTruthy();
  });
});

describe('when it cannot be shown', () => {
  it('a 403 on the weekly board says weekly reports cannot be filed', async () => {
    weeklyBoard = httpError(403);
    renderWeekly();
    expect(await screen.findByText('You cannot file weekly reports')).toBeTruthy();
  });

  it('a failed load offers a retry', async () => {
    weeklyBoard = httpError(500, { error: 'boom' });
    renderWeekly();
    expect(await screen.findByText("Couldn't load your weekly reports")).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
  });
});
