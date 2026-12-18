// @vitest-environment jsdom
/**
 * The native Status Report page. The API client is mocked at the HTTP layer so the real react-query hooks run: what is asserted
 * is which requests are made and what the person sees.
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { BoardDto, DayDto, DayStatus, ReportRowDto } from '../../api/statusReport';
import StatusReportPage from './StatusReportPage';

vi.mock('../../api/client', () => ({ api: { get: vi.fn(), post: vi.fn() } }));
vi.mock('../NotAuthorized', () => ({ NotAuthorized: () => <div data-testid="not-authorized">Not authorized</div> }));

const get = vi.mocked(api.get);
const post = vi.mocked(api.post);

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });

const ALL: DayStatus[] = ['approved', 'submitted', 'draft', 'sent_back', 'missed', 'due', 'excused', 'weekend', 'holiday', 'previous_poc'];
const day = (n: number, status: DayStatus, reportId: number | null = null): DayDto => ({
  date: `2026-11-${String(n).padStart(2, '0')}`, weekday: 'Mon', status, reportId, orphaned: status === 'previous_poc',
  note: status === 'previous_poc' ? 'Filed by a previous POC, file again' : null,
});

const BOARD: BoardDto = {
  today: '2026-11-27', workingDay: true,
  counts: { DRAFT: 2, SUBMITTED: 3, ESCALATED: 4, APPROVED: 11, SENT_BACK: 1 },
  projects: [{
    projectId: 91, projectName: 'Alpha Platform', canFile: true, reportingFrom: '2026-11-01',
    days: ALL.map((s, i) => day(i + 1, s, ['approved', 'submitted', 'draft', 'sent_back', 'previous_poc'].includes(s) ? 100 + i : null)),
    missing: [], nextRequired: '2026-11-05',
  }],
};

const ROWS: ReportRowDto[] = [
  { id: 101, projectId: 91, projectName: 'Alpha Platform', ownerId: 1, ownerName: 'Asha Example', ownedByMe: true, state: 'SUBMITTED',
    periodDate: '2026-11-02', title: 'Alpha Platform — 2 Nov', updatedAt: '2026-11-02T10:00:00Z', editable: false },
  { id: 102, projectId: 91, projectName: 'Alpha Platform', ownerId: 2, ownerName: 'Ravi Example', ownedByMe: false, state: 'SENT_BACK',
    periodDate: '2026-11-03', title: '<b>bold</b> & <script>x</script>', updatedAt: '2026-11-03T10:00:00Z', editable: false },
];

/** Routes the mocked GETs by URL; a value that is an Error is rejected. */
function serve(routes: { board?: unknown; list?: unknown; weeklyBoard?: unknown; weeklyList?: unknown }) {
  get.mockImplementation((url: string) => {
    const v = url === '/status-reports/board' ? routes.board
      : url === '/status-reports/weekly/board' ? routes.weeklyBoard
        : url === '/status-reports/weekly' ? routes.weeklyList
          : routes.list;
    return (v instanceof Error ? Promise.reject(v) : Promise.resolve({ data: v })) as never;
  });
}

function Where() { const l = useLocation(); return <div data-testid="where">{l.pathname + l.search}</div>; }

function renderPage(path = '/status-report') {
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

beforeEach(() => { get.mockReset(); post.mockReset(); });
afterEach(cleanup);

const cal = async (name = 'Alpha Platform') => within(await screen.findByRole('region', { name: `Calendar of ${name}` }));
const grid = (c: ReturnType<typeof within>, title: string): HTMLElement => c.getByRole('list', { name: `Days of ${title}` }) as HTMLElement;
const names = (list: HTMLElement) => Array.from(list.querySelectorAll('li:not([data-pad]) > *')).map(e => e.getAttribute('aria-label'));
const BETA = { ...BOARD.projects[0], projectId: 92, projectName: 'Beta Rollout', days: [day(2, 'approved', 200)], nextRequired: null };

describe('the month calendar', () => {
  it('lays the month out Mon-Sun: a title, a leading gap so the 1st lands on its weekday, then every day', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    expect(c.getByRole('heading', { name: 'November 2026' })).toBeTruthy();
    const list = grid(c, 'November 2026');
    expect(list.querySelectorAll('li[data-pad]')).toHaveLength(6);               // 1 Nov 2026 is a Sunday: six empty Mon-Sat cells before it
    expect(names(list)).toHaveLength(30);
    expect(list.querySelectorAll('li')).toHaveLength(36);                         // 6 + 30
    expect(list.style.gridTemplateColumns).toContain('repeat(7');
    expect(screen.getByText('Next report needed for 05-11-2026')).toBeTruthy();
  });

  it('shows the state of each day with its words (not colour alone), from the board data', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    expect(names(grid(c, 'November 2026')).slice(0, 10)).toEqual([
      '01-11-2026: Approved', '02-11-2026: Pending TL approval', '03-11-2026: Draft', '04-11-2026: Rejected',
      '05-11-2026: Missed', '06-11-2026: Due today', '07-11-2026: Excused', '08-11-2026: Weekend', '09-11-2026: Holiday',
      '10-11-2026: Filed by a previous POC, file again',
    ]);
  });

  it('weekend, holiday and excused days are not links; days outside the 28-day window are plain days with no state', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    const list = grid(c, 'November 2026');
    for (const n of ['Excused', 'Weekend', 'Holiday']) expect(within(list).queryByRole('link', { name: new RegExp(n) })).toBeNull();
    const beyond = names(list).slice(10);
    expect(beyond).toHaveLength(20);
    // SYNC-785: a weekend outside the window is still a weekend; only the weekdays are plain
    expect(beyond.filter(n => n?.endsWith(': Weekend'))).toHaveLength(6);          // 14, 15, 21, 22, 28, 29
    const plain = beyond.filter(n => !n?.endsWith(': Weekend'));
    expect(plain).toHaveLength(14);
    expect(plain.every(n => n?.endsWith(': no status shown'))).toBe(true);
    expect(within(list).queryAllByRole('link')).toHaveLength(7);                  // five days with a report, plus the missed and the due day
    expect(within(list).getAllByRole('img')).toHaveLength(3 + 20);                // excused, weekend, holiday, and the 20 plain days
  });

  it('SYNC-785: a Sync holiday outside the 28-day window (a past one, a future one) is coloured as a holiday, and every weekend is a weekend', async () => {
    serve({ board: { ...BOARD, projects: [{ ...BOARD.projects[0], holidays: ['2026-11-20', '2026-11-30'] }] }, list: [] });
    renderPage();
    const c = await cal();
    const list = within(grid(c, 'November 2026'));
    expect(list.getByRole('img', { name: '20-11-2026: Holiday' })).toBeTruthy();
    expect(list.getByRole('img', { name: '30-11-2026: Holiday' })).toBeTruthy();
    expect(list.getByRole('img', { name: '28-11-2026: Weekend' })).toBeTruthy();
    expect(list.getByRole('img', { name: '29-11-2026: Weekend' })).toBeTruthy();
    expect(list.getByRole('img', { name: '19-11-2026: no status shown' })).toBeTruthy();
  });

  it('today is marked, and only today', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    const ringed = Array.from(grid(c, 'November 2026').querySelectorAll('li > *')).filter((e: Element) => (e as HTMLElement).style.boxShadow !== '');
    expect(ringed.map((e: Element) => e.getAttribute('aria-label'))).toEqual(['27-11-2026: no status shown']);
  });

  it('a day with a report opens it; a due or missed day starts a new one for that date (clicking navigates)', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    expect(c.getByRole('link', { name: '01-11-2026: Approved' }).getAttribute('href')).toBe('/status-report/100');
    expect(c.getByRole('link', { name: '06-11-2026: Due today' }).getAttribute('href')).toBe('/status-report/new?projectId=91&date=2026-11-06');
    expect(c.getByRole('link', { name: '05-11-2026: Missed' }).getAttribute('href')).toBe('/status-report/new?projectId=91&date=2026-11-05');
    fireEvent.click(c.getByRole('link', { name: '06-11-2026: Due today' }));
    expect((await screen.findByTestId('where')).textContent).toBe('/status-report/new?projectId=91&date=2026-11-06');
  });

  it('a project the person can no longer file for opens existing reports but starts none', async () => {
    serve({ board: { ...BOARD, projects: [{ ...BOARD.projects[0], canFile: false }] }, list: [] });
    renderPage();
    const c = await cal();
    expect(c.getByRole('link', { name: '01-11-2026: Approved' })).toBeTruthy();
    expect(c.queryByRole('link', { name: '05-11-2026: Missed' })).toBeNull();
    expect(c.queryByRole('link', { name: '06-11-2026: Due today' })).toBeNull();
  });

  it('Previous walks back to the month reporting started in (older days are plain, with a note); Next walks forward and stops at the current month', async () => {
    serve({ board: { ...BOARD, projects: [{ ...BOARD.projects[0], reportingFrom: '2026-09-15' }] }, list: [] });
    renderPage();
    const c = await cal();
    const prev = c.getByRole('button', { name: 'Previous month' }) as HTMLButtonElement;
    const next = c.getByRole('button', { name: 'Next month' }) as HTMLButtonElement;
    expect(next.disabled).toBe(true);                                             // already on the current month
    expect(prev.disabled).toBe(false);
    expect(c.queryByText(/Status is shown for the last 28 days only/)).toBeNull();   // the 1st is the first day of data: nothing in this month is plain and past
    fireEvent.click(prev);
    expect(c.getByRole('heading', { name: 'October 2026' })).toBeTruthy();
    const oct = grid(c, 'October 2026');
    expect(names(oct)).toHaveLength(31);
    expect(names(oct).filter(n => n?.endsWith(': Weekend'))).toHaveLength(9);     // every Saturday and Sunday, even outside the window
    expect(names(oct).filter(n => n?.endsWith(': no status shown'))).toHaveLength(22);
    expect(oct.querySelectorAll('li[data-pad]')).toHaveLength(3);                 // 1 Oct 2026 is a Thursday
    expect(c.getByText('Status is shown for the last 28 days only. Earlier days appear as plain days.')).toBeTruthy();
    expect(next.disabled).toBe(false);
    fireEvent.click(prev);
    expect(c.getByRole('heading', { name: 'September 2026' })).toBeTruthy();
    expect(prev.disabled).toBe(true);                                             // reporting started in September: no earlier month
    fireEvent.click(next);
    fireEvent.click(next);
    expect(c.getByRole('heading', { name: 'November 2026' })).toBeTruthy();
    expect(next.disabled).toBe(true);
    expect(names(grid(c, 'November 2026'))[0]).toBe('01-11-2026: Approved');
  });

  it('Previous is disabled when reporting started this month', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    expect((c.getByRole('button', { name: 'Previous month' }) as HTMLButtonElement).disabled).toBe(true);
    expect((c.getByRole('button', { name: 'Next month' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('a month crossing a year boundary reads correctly', async () => {
    const jan = { ...BOARD, today: '2027-01-12', projects: [{ ...BOARD.projects[0], reportingFrom: '2026-11-20', days: [{ ...day(1, 'approved', 300), date: '2027-01-04' }] }] };
    serve({ board: jan, list: [] });
    renderPage();
    const c = await cal();
    expect(c.getByRole('heading', { name: 'January 2027' })).toBeTruthy();
    fireEvent.click(c.getByRole('button', { name: 'Previous month' }));
    expect(c.getByRole('heading', { name: 'December 2026' })).toBeTruthy();
    fireEvent.click(c.getByRole('button', { name: 'Previous month' }));
    expect(c.getByRole('heading', { name: 'November 2026' })).toBeTruthy();
  });

  it('with several projects a selector switches the calendar, and each project starts on the current month', async () => {
    serve({ board: { ...BOARD, projects: [{ ...BOARD.projects[0], reportingFrom: '2026-09-15' }, BETA] }, list: [] });
    renderPage();
    let c = await cal();
    const select = screen.getByLabelText('Calendar project') as HTMLSelectElement;
    expect(Array.from(select.options).map(o => o.textContent)).toEqual(['Alpha Platform', 'Beta Rollout']);
    expect(select.value).toBe('91');
    fireEvent.click(c.getByRole('button', { name: 'Previous month' }));
    expect(c.getByRole('heading', { name: 'October 2026' })).toBeTruthy();
    fireEvent.change(select, { target: { value: '92' } });
    c = await cal('Beta Rollout');
    expect(screen.queryByRole('region', { name: 'Calendar of Alpha Platform' })).toBeNull();
    expect(c.getByRole('heading', { name: 'November 2026' })).toBeTruthy();       // a new project starts on the current month
    expect(c.getByRole('link', { name: '02-11-2026: Approved' }).getAttribute('href')).toBe('/status-report/200');
    expect(c.queryByText(/Next report needed/)).toBeNull();                       // Beta has nothing owed
  });

  it('one project: no selector, the project name is the heading', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const c = await cal();
    expect(screen.queryByLabelText('Calendar project')).toBeNull();
    expect(c.getByRole('heading', { name: 'Alpha Platform' })).toBeTruthy();
  });

  it('the legend lists all eleven', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const legend = await screen.findByRole('list', { name: 'What the colours mean' });
    expect(within(legend).getAllByRole('listitem').map(li => li.textContent)).toEqual([
      'Approved', 'Pending TL approval', 'Escalated to PM', 'Draft', 'Rejected', 'Missed', 'Due today', 'Excused', 'Weekend', 'Holiday',
      'Filed by a previous POC, file again',
    ]);
  });

  it('says so when reporting has not started (no calendar, no navigation), and when today is not a working day', async () => {
    serve({ board: { ...BOARD, workingDay: false, projects: [{ ...BOARD.projects[0], days: [], nextRequired: null }] }, list: [] });
    renderPage();
    expect(await screen.findByText('Reporting for this project has not started yet.')).toBeTruthy();
    expect(screen.getByText('Today is not a working day, so nothing is due.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Previous month' })).toBeNull();
  });

  it('uses theme tokens only: no hard-coded colour in the calendar source', () => {
    const src = readFileSync(resolve(process.cwd(), 'src/pages/statusReport/ReportMonthCalendar.tsx'), 'utf8');
    expect(src).not.toMatch(/#[0-9a-fA-F]{3,8}\b/);
    expect(src).not.toMatch(/\brgba?\(|\bhsla?\(/);
  });
});

describe('counters', () => {
  it('shows the five counters from the server', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    const group = await screen.findByRole('group', { name: 'Your reports by state' });
    const read = (s: string) => group.querySelector(`[data-counter="${s}"]`)!.textContent;
    expect(read('DRAFT')).toBe('Draft2');
    expect(read('SUBMITTED')).toBe('Pending TL approval3');
    expect(read('ESCALATED')).toBe('Escalated to PM4');
    expect(read('APPROVED')).toBe('Approved11');
    expect(read('SENT_BACK')).toBe('Rejected1');
  });

  it('a state the server leaves out counts as 0', async () => {
    serve({ board: { ...BOARD, counts: { DRAFT: 4 } }, list: [] });
    renderPage();
    const group = await screen.findByRole('group', { name: 'Your reports by state' });
    expect(group.querySelector('[data-counter="APPROVED"]')!.textContent).toBe('Approved0');
  });
});

describe('tabs', () => {
  it('has a Daily and a Weekly tab, and no placeholder tabs', async () => {
    serve({ board: BOARD, list: [], weeklyBoard: { today: '2026-11-27', thisWeekStart: '2026-11-23', counts: {}, projects: [] }, weeklyList: [] });
    renderPage();
    await screen.findByRole('group', { name: 'Your reports by state' });
    expect(screen.getAllByRole('tab').map(t => t.textContent)).toEqual(['Daily', 'Weekly']);
    expect(screen.getByRole('tab', { name: 'Daily' }).getAttribute('aria-selected')).toBe('true');
    fireEvent.click(screen.getByRole('tab', { name: 'Weekly' }));
    expect(await screen.findByRole('group', { name: 'Your weekly reports by state' })).toBeTruthy();   // the weekly tab, not a placeholder
    expect(screen.queryByText('Weekly reports are coming soon')).toBeNull();
    expect(screen.queryByRole('group', { name: 'Your reports by state' })).toBeNull();
    fireEvent.click(screen.getByRole('tab', { name: 'Daily' }));
    expect(screen.getByRole('group', { name: 'Your reports by state' })).toBeTruthy();
  });
});

describe('my status reports: stages, who decided, the rejection comment and the Excel', () => {
  const row = (over: Partial<ReportRowDto>): ReportRowDto => ({
    id: 200, projectId: 91, projectName: 'Alpha Platform', ownerId: 1, ownerName: 'Asha Example', ownedByMe: true, state: 'SUBMITTED',
    periodDate: '2026-11-02', title: 'Report 200', updatedAt: '2026-11-02T10:00:00Z', editable: false, ...over,
  });
  const COMMENT = 'The Payments row does not add up.\nRe-check the defect count, then send it again.\n' + 'Detail. '.repeat(60);
  const MY_ROWS: ReportRowDto[] = [
    row({ id: 201, title: 'Report 201', state: 'SUBMITTED', stage: 'PENDING_TL', approverName: 'Lead One' }),
    row({ id: 202, title: 'Report 202', state: 'SUBMITTED', stage: 'ESCALATED_PM', approverName: 'PM One' }),
    row({ id: 203, title: 'Report 203', state: 'SUBMITTED', stage: 'PENDING_PM', approverName: 'PM One' }),
    row({ id: 204, title: 'Report 204', state: 'APPROVED', stage: 'APPROVED', decidedByName: 'Lead One' }),
    row({ id: 205, title: 'Report 205', state: 'SENT_BACK', stage: 'REJECTED', decidedByName: 'Lead One', reviewComment: COMMENT, editable: true }),
    row({ id: 206, title: 'Report 206', state: 'DRAFT', stage: 'DRAFT', editable: true }),
  ];
  const rowOf = (title: string) => screen.getByText(title).closest('tr') as HTMLElement;

  it('each report shows its day, project, a stage word and who approved it', async () => {
    serve({ board: BOARD, list: MY_ROWS });
    renderPage();
    await screen.findByText('Report 201');
    const cells = (title: string) => within(rowOf(title)).getAllByRole('cell').map(c => c.textContent);
    expect(cells('Report 201').slice(0, 6)).toEqual(['Report 201', 'Alpha Platform', 'You', '02-11-2026', 'Pending TL approvalWith Lead One', '—']);
    expect(cells('Report 202')[4]).toBe('Escalated to PM');   // no "With …" line once escalated
    expect(cells('Report 203')[4]).toBe('Pending PM approvalWith PM One');   // the Team Lead filed it, so the PM decides
    expect(cells('Report 204').slice(4, 6)).toEqual(['Approved', 'Lead One']);
    expect(cells('Report 205').slice(4, 6)).toEqual(['Rejected', '—']);
    expect(screen.getByRole('columnheader', { name: 'Approved by' })).toBeTruthy();  
    expect(cells('Report 206').slice(4, 6)).toEqual(['Draft', '—']);
  });

  it('a rejected report has an Edit and resubmit link (others do not) and no comment row in the list: the comment is on the form', async () => {
    serve({ board: BOARD, list: MY_ROWS });
    const { container } = renderPage();
    await screen.findByText('Report 205');
    expect(container.querySelectorAll('[role="note"]')).toHaveLength(0);
    expect(screen.queryByText(COMMENT)).toBeNull();
    const edit = screen.getByRole('link', { name: 'Edit and resubmit Report 205' });
    expect(edit.getAttribute('href')).toBe('/status-report/205');
    expect(screen.getAllByRole('link', { name: /^Edit and resubmit/ })).toHaveLength(1);
  });

  it('a rejected report you can edit has Edit and resubmit instead of View (same page); every other row keeps View', async () => {
    serve({ board: BOARD, list: MY_ROWS });
    renderPage();
    await screen.findByText('Report 205');
    expect(screen.queryByRole('link', { name: 'View Report 205' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Edit and resubmit Report 205' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'View Report 201' })).toBeTruthy();
  });

  it('a rejected report you cannot edit any more has no Edit and resubmit', async () => {
    serve({ board: BOARD, list: [row({ id: 207, title: 'Report 207', state: 'SENT_BACK', stage: 'REJECTED', decidedByName: 'Lead One', reviewComment: 'Redo it', editable: false })] });
    renderPage();
    await screen.findByText('Report 207');
    expect(screen.queryByRole('link', { name: /^Edit and resubmit/ })).toBeNull();
  });

  it('an older server without stages still gets the right words from the state', async () => {
    serve({ board: BOARD, list: [row({ id: 208, title: 'Report 208', state: 'SUBMITTED' }), row({ id: 209, title: 'Report 209', state: 'SENT_BACK' })] });
    renderPage();
    await screen.findByText('Report 208');
    expect(within(rowOf('Report 208')).getAllByRole('cell')[4].textContent).toBe('Pending TL approval');
    expect(within(rowOf('Report 209')).getAllByRole('cell')[4].textContent).toBe('Rejected');
  });

  it('Download Excel on a row asks for that report as a file and saves it under the server\'s name', async () => {
    window.URL.createObjectURL = vi.fn(() => 'blob:test');
    window.URL.revokeObjectURL = vi.fn();
    const clicked: string[] = [];
    const orig = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function (this: HTMLAnchorElement) { clicked.push(this.download); };
    try {
      get.mockImplementation((url: string) => {
        if (url === '/status-reports/204/excel') return Promise.resolve({ data: new Blob(['x']), headers: { 'content-disposition': 'attachment; filename="Daily-Report-Alpha-2026-11-02.xlsx"' } }) as never;
        return Promise.resolve({ data: url === '/status-reports/board' ? BOARD : MY_ROWS }) as never;
      });
      renderPage();
      await screen.findByText('Report 204');
      fireEvent.click(screen.getByRole('button', { name: 'Download Excel of Report 204' }));
      await waitFor(() => expect(clicked).toEqual(['Daily-Report-Alpha-2026-11-02.xlsx']));
      expect(get).toHaveBeenCalledWith('/status-reports/204/excel', { responseType: 'blob' });
    } finally {
      HTMLAnchorElement.prototype.click = orig;
    }
  });

  it('says why when a download is refused', async () => {
    get.mockImplementation((url: string) => {
      if (url === '/status-reports/204/excel') return Promise.reject(Object.assign(new Error('Request failed'), { response: { status: 404, data: new Blob([JSON.stringify({ error: 'Report not found' })]) } })) as never;
      return Promise.resolve({ data: url === '/status-reports/board' ? BOARD : MY_ROWS }) as never;
    });
    renderPage();
    await screen.findByText('Report 204');
    fireEvent.click(screen.getByRole('button', { name: 'Download Excel of Report 204' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/not found|could not|failed/i);
  });

  it('the calendar marks an escalated day with its own words', async () => {
    const strip = { ...BOARD.projects[0], days: [day(2, 'escalated', 300), day(3, 'submitted', 301)] };
    serve({ board: { ...BOARD, projects: [strip] }, list: [] });
    renderPage();
    const c = await cal();
    expect(names(grid(c, 'November 2026')).slice(1, 3)).toEqual(['02-11-2026: Escalated to PM', '03-11-2026: Pending TL approval']);
  });
});

describe('the list', () => {
  it('shows rows with View, and renders report text as plain text', async () => {
    serve({ board: BOARD, list: ROWS });
    const { container } = renderPage();
    await screen.findByText('Alpha Platform — 2 Nov');
    expect(screen.getByText('<b>bold</b> & <script>x</script>')).toBeTruthy();   // shown literally
    expect(container.querySelector('script')).toBeNull();
    expect(container.querySelector('table b')).toBeNull();
    expect(screen.getByText('You')).toBeTruthy();
    expect(screen.getByText('Ravi Example')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'View Alpha Platform — 2 Nov' }).getAttribute('href')).toBe('/status-report/101');
    expect(screen.queryByRole('button', { name: /as new$/ })).toBeNull();   // there is no "Use as new"
  });

  it('asks the server to search after a pause, with the trimmed text, and says when nothing matches', async () => {
    serve({ board: BOARD, list: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform — 2 Nov');
    expect(get).toHaveBeenCalledWith('/status-reports', { params: {} });
    serve({ board: BOARD, list: [] });
    fireEvent.change(screen.getByPlaceholderText('Search reports'), { target: { value: '  nothing  ' } });
    await waitFor(() => expect(get).toHaveBeenCalledWith('/status-reports', { params: { q: 'nothing' } }), { timeout: 2000 });
    expect(await screen.findByText('No reports match your search')).toBeTruthy();
  });

  it('with several projects a project filter narrows the list', async () => {
    serve({ board: { ...BOARD, projects: [BOARD.projects[0], { ...BOARD.projects[0], projectId: 92, projectName: 'Beta Rollout' }] }, list: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform — 2 Nov');
    fireEvent.change(screen.getByLabelText('Project'), { target: { value: '92' } });
    await waitFor(() => expect(get).toHaveBeenCalledWith('/status-reports', { params: { projectId: 92 } }));
  });

  it('Clone copies the report and opens the copy, where the date is picked', async () => {
    serve({ board: BOARD, list: ROWS });
    post.mockResolvedValue({ data: { id: 555, version: 0 } } as never);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Clone Alpha Platform — 2 Nov' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith('/status-reports/101/copy'));
    expect((await screen.findByTestId('where')).textContent).toBe('/status-report/555');
  });

  it('a Clone the server refuses shows the server\'s message and stays on the page', async () => {
    serve({ board: BOARD, list: ROWS });
    post.mockRejectedValue(httpError(403, { error: 'You are not the filing POC of this project' }));
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Clone Alpha Platform — 2 Nov' }));
    expect((await screen.findByRole('alert')).textContent).toBe('You are not the filing POC of this project');
    expect(screen.queryByTestId('where')).toBeNull();
  });

  it('no Clone for a project the caller no longer files for', async () => {
    serve({ board: { ...BOARD, projects: [{ ...BOARD.projects[0], canFile: false }] }, list: ROWS });
    renderPage();
    await screen.findByText('Alpha Platform — 2 Nov');
    expect(screen.queryByRole('button', { name: /^Clone / })).toBeNull();
  });

  it('"New daily report" leads to the placeholder (with the project when there is only one)', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    expect((await screen.findByRole('link', { name: /New daily report/ })).getAttribute('href')).toBe('/status-report/new?projectId=91');
  });
});

describe('loading, empty, error and 403', () => {
  it('loading', () => {
    get.mockImplementation(() => new Promise(() => {}));
    renderPage();
    expect(screen.getByRole('status', { name: 'Loading status reports' })).toBeTruthy();
  });

  it('no reports yet', async () => {
    serve({ board: BOARD, list: [] });
    renderPage();
    expect(await screen.findByText('No reports yet')).toBeTruthy();
  });

  it('no projects', async () => {
    serve({ board: { ...BOARD, projects: [] }, list: [] });
    renderPage();
    expect(await screen.findByText('No projects to file for')).toBeTruthy();
  });

  it('a failed board shows the server\'s reason and Retry reloads it', async () => {
    serve({ board: httpError(500, { error: 'The server is busy' }), list: [] });
    renderPage();
    expect(await screen.findByText("Couldn't load your status reports")).toBeTruthy();
    expect(screen.getByText('The server is busy')).toBeTruthy();
    serve({ board: BOARD, list: [] });
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('group', { name: 'Your reports by state' })).toBeTruthy();
  });

  it('a failed list shows its own error with Retry, the board stays', async () => {
    serve({ board: BOARD, list: httpError(500) });
    renderPage();
    expect(await screen.findByText("Couldn't load the reports")).toBeTruthy();
    expect(screen.getByRole('group', { name: 'Your reports by state' })).toBeTruthy();
    serve({ board: BOARD, list: ROWS });
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Alpha Platform — 2 Nov')).toBeTruthy();
  });

  it('a 403 on the board shows the ordinary not-authorized page, and is not retried', async () => {
    serve({ board: httpError(403, { error: 'no' }), list: [] });
    renderPage();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
    expect(get.mock.calls.filter(c => c[0] === '/status-reports/board')).toHaveLength(1);
  });

  it('a 403 on the list also shows the not-authorized page', async () => {
    serve({ board: BOARD, list: httpError(403) });
    renderPage();
    expect(await screen.findByTestId('not-authorized')).toBeTruthy();
  });
});

describe('a link from a notice about your own report (?report=ID)', () => {
  it('opens that report', async () => {
    serve({ board: BOARD, list: [] });
    renderPage('/status-report?report=56');
    expect((await screen.findByTestId('where')).textContent).toBe('/status-report/56');
  });

  it.each(['abc', '0', '-4', '1.5', ''])('%s is not a report id: the page stays as it is', async (bad) => {
    serve({ board: BOARD, list: [] });
    renderPage(`/status-report?report=${bad}`);
    expect(await screen.findByRole('region', { name: 'Calendar of Alpha Platform' })).toBeTruthy();
    expect(screen.queryByTestId('where')).toBeNull();
  });
});

describe('a project that is on hold, inactive or completed is view-only (SYNC-922)', () => {
  it('shows the reports and a note, and offers no New daily report', async () => {
    const viewOnly: BoardDto = { ...BOARD, projects: [{ ...BOARD.projects[0], canFile: false }] };
    serve({ board: viewOnly, list: ROWS });
    renderPage();
    expect((await screen.findAllByText(/Alpha Platform — 2 Nov/)).length).toBeGreaterThan(0);          // the reports stay readable
    expect(screen.getByRole('note').textContent).toMatch(/Alpha Platform is On Hold, Inactive or Completed.*viewed but no new report/);
    expect(screen.queryByRole('link', { name: /New daily report/ })).toBeNull();
  });

  it('a project that can be filed has the button and no note', async () => {
    serve({ board: BOARD, list: ROWS });
    renderPage();
    expect(await screen.findByRole('link', { name: /New daily report/ })).toBeTruthy();
    expect(screen.queryByText(/can be viewed but no new report/)).toBeNull();
  });
});
