// @vitest-environment jsdom
/**
 * The sprint plan card on the PM's project settings page. The API client is mocked at the HTTP layer so the real react-query hooks
 * run; what is asserted is what the PM sees and what is sent: the table, the add / edit form, the server's messages, the remove
 * confirmation, a closed project, and that saving refreshes the report form's copy of the plan. No real names: @example.test only.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { api } from '../../api/client';
import type { SprintPlanDto } from '../../api/sprintPlan';
import { SprintPlanCard } from './SprintPlanCard';

vi.mock('../../components/DatePicker', async () => import('../../lib/testStubs/DatePickerStub'));  // the real calendar has its own tests
vi.mock('../../api/client', () => ({ api: { get: vi.fn(), put: vi.fn(), delete: vi.fn() } }));
const showToast = vi.fn();
vi.mock('../../lib/toast', () => ({ useToast: () => ({ showToast, show: vi.fn() }) }));

const get = vi.mocked(api.get);
const put = vi.mocked(api.put);
const del = vi.mocked(api.delete);

const PLAN = (over: Partial<SprintPlanDto> = {}): SprintPlanDto => ({
  projectId: 91, projectCode: 'ALPHA', projectName: 'Alpha Platform', projectStatus: 'ACTIVE', closed: false, projectStartDate: '2026-11-02',
  sprints: [
    { number: 3, startDate: '2026-11-02', endDate: '2026-11-27' },
    { number: 4, startDate: '2026-11-30', endDate: '2026-12-11' },
  ],
  ...over,
});

const httpError = (status: number, data: unknown = {}) => Object.assign(new Error('Request failed'), { response: { status, data } });
const ok = (data: unknown) => Promise.resolve({ data }) as never;

function renderCard() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryDelay: 0 }, mutations: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const utils = render(<QueryClientProvider client={client}><SprintPlanCard projectId={91} /></QueryClientProvider>);
  return { ...utils, client, invalidate };
}

const field = (label: string) => screen.getByLabelText(label) as HTMLInputElement;
const type = (el: HTMLElement, value: string) => fireEvent.change(el, { target: { value } });
const saveButton = () => screen.getByRole('button', { name: /^(Save sprint|Saving…)/ }) as HTMLButtonElement;
const fill = (n: string, s: string, e: string) => { type(field('Sprint number'), n); type(field('Sprint starts on'), s); type(field('Sprint ends on'), e); };

beforeEach(() => {
  get.mockReset(); put.mockReset(); del.mockReset(); showToast.mockReset();
  get.mockImplementation(() => ok(PLAN()));
});
afterEach(cleanup);

describe('the plan', () => {
  it('lists the sprints in a table with their planned dates', async () => {
    renderCard();
    await screen.findByText('Sprint 3');
    const rows = screen.getAllByRole('row').slice(1).map(r => within(r).getAllByRole('cell').slice(0, 3).map(c => c.textContent));
    expect(rows).toEqual([['Sprint 3', '02-11-2026', '27-11-2026'], ['Sprint 4', '30-11-2026', '11-12-2026']]);
    expect(get).toHaveBeenCalledWith('/projects/91/sprint-plan');
  });

  it('says so when nothing is planned yet', async () => {
    get.mockImplementation(() => ok(PLAN({ sprints: [] })));
    renderCard();
    expect(await screen.findByText(/No sprints planned yet/)).toBeTruthy();
    expect(screen.queryByRole('table')).toBeNull();
  });

  it('a load failure says so, offers Retry, and is not an alert (the page has its own)', async () => {
    get.mockImplementation(() => Promise.reject(httpError(500, { error: 'boom' })) as never);
    renderCard();
    expect(await screen.findByText(/Couldn't load the sprint plan/)).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
    get.mockImplementation(() => ok(PLAN()));
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Sprint 3')).toBeTruthy();
  });
});

describe('adding a sprint', () => {
  it('Save stays disabled until the number and both dates are filled, strips non-digits, and starts the dates at the project start', async () => {
    renderCard();
    await screen.findByText('Sprint 3');
    expect(saveButton().disabled).toBe(true);
    type(field('Sprint number'), '5a');
    expect(field('Sprint number').value).toBe('5');
    expect(field('Sprint starts on').min).toBe('2026-11-02');
    type(field('Sprint starts on'), '2026-12-14');
    expect(saveButton().disabled).toBe(true);
    expect(field('Sprint ends on').min).toBe('2026-12-14');
    type(field('Sprint ends on'), '2026-12-25');
    expect(saveButton().disabled).toBe(false);
  });

  it('saves with the number in the address and the dates in the body, shows the server\'s plan, toasts and clears the form', async () => {
    const after = PLAN({ sprints: [...PLAN().sprints, { number: 5, startDate: '2026-12-14', endDate: '2026-12-25' }] });
    put.mockImplementation(() => ok(after));
    const { invalidate } = renderCard();
    await screen.findByText('Sprint 3');
    fill('5', '2026-12-14', '2026-12-25');
    fireEvent.click(saveButton());
    await waitFor(() => expect(showToast).toHaveBeenCalledWith('success', 'Sprint 5 saved'));
    expect(put).toHaveBeenCalledWith('/projects/91/sprint-plan/5', { startDate: '2026-12-14', endDate: '2026-12-25' });
    expect(await screen.findByText('Sprint 5')).toBeTruthy();
    expect(field('Sprint number').value).toBe('');
    // the POC's report form copy of the plan is refreshed too
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['status-report', 'context', 91] });
  });

  it('shows the server\'s message when a rule refuses it, keeps what was typed, and does not toast', async () => {
    put.mockImplementation(() => Promise.reject(httpError(422, {
      error: 'Sprint 5 (2026-11-20 to 2026-12-03) overlaps sprint 3 (2026-11-02 to 2026-11-27). Change the dates, or remove that sprint first.',
      reason: 'SPRINT_OVERLAP',
    })) as never);
    renderCard();
    await screen.findByText('Sprint 3');
    fill('5', '2026-11-20', '2026-12-03');
    fireEvent.click(saveButton());
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('overlaps sprint 3');
    expect(alert.textContent).toContain('Change the dates, or remove that sprint first.');
    expect(field('Sprint number').value).toBe('5');
    expect(field('Sprint starts on').value).toBe('2026-11-20');
    expect(showToast).not.toHaveBeenCalled();
    expect(saveButton().disabled).toBe(false);   // can be corrected and sent again
  });
});

describe('editing a sprint', () => {
  it('Edit fills the form, locks the number (a new number would be a new sprint), saves under the same number, and Cancel resets', async () => {
    put.mockImplementation(() => ok(PLAN({ sprints: [{ number: 3, startDate: '2026-11-03', endDate: '2026-11-28' }, PLAN().sprints[1]] })));
    renderCard();
    await screen.findByText('Sprint 3');
    fireEvent.click(screen.getByRole('button', { name: 'Edit sprint 3' }));
    expect(field('Sprint number').value).toBe('3');
    expect(field('Sprint number').disabled).toBe(true);
    expect(field('Sprint starts on').value).toBe('2026-11-02');
    type(field('Sprint starts on'), '2026-11-03');
    type(field('Sprint ends on'), '2026-11-28');
    fireEvent.click(screen.getByRole('button', { name: 'Save sprint 3' }));
    await waitFor(() => expect(put).toHaveBeenCalledWith('/projects/91/sprint-plan/3', { startDate: '2026-11-03', endDate: '2026-11-28' }));
    expect(await screen.findByText('03-11-2026')).toBeTruthy();
    expect(field('Sprint number').disabled).toBe(false);

    fireEvent.click(screen.getByRole('button', { name: 'Edit sprint 4' }));
    expect(field('Sprint number').value).toBe('4');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(field('Sprint number').value).toBe('');
    expect(field('Sprint number').disabled).toBe(false);
    expect(put).toHaveBeenCalledTimes(1);
  });
});

describe('removing a sprint', () => {
  it('asks first (focus on Cancel), sends nothing on Cancel, and removes only after the confirmation', async () => {
    del.mockImplementation(() => ok(PLAN({ sprints: [PLAN().sprints[1]] })));
    renderCard();
    await screen.findByText('Sprint 3');
    fireEvent.click(screen.getByRole('button', { name: 'Remove sprint 3' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Remove sprint 3?')).toBeTruthy();
    await waitFor(() => expect(document.activeElement).toBe(within(dialog).getByRole('button', { name: 'Cancel' })));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(del).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Remove sprint 3' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remove sprint' }));
    await waitFor(() => expect(del).toHaveBeenCalledWith('/projects/91/sprint-plan/3'));
    await waitFor(() => expect(showToast).toHaveBeenCalledWith('success', 'Sprint 3 removed'));
    await waitFor(() => expect(screen.queryByText('Sprint 3')).toBeNull());
    expect(screen.getByText('Sprint 4')).toBeTruthy();
  });

  it('shows the server\'s message when the sprint is already gone', async () => {
    del.mockImplementation(() => Promise.reject(httpError(404, { error: 'Sprint not found' })) as never);
    renderCard();
    await screen.findByText('Sprint 3');
    fireEvent.click(screen.getByRole('button', { name: 'Remove sprint 3' }));
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Remove sprint' }));
    expect((await screen.findByRole('alert')).textContent).toContain('Sprint not found');
    expect(showToast).not.toHaveBeenCalled();
  });
});

describe('a closed project', () => {
  it('shows the plan but offers no form, no Edit and no Remove', async () => {
    get.mockImplementation(() => ok(PLAN({ closed: true, projectStatus: 'COMPLETED' })));
    renderCard();
    await screen.findByText('Sprint 3');
    expect(screen.getByText(/This project is closed\. Its sprint plan can no longer be changed\./)).toBeTruthy();
    expect(screen.queryByLabelText('Sprint number')).toBeNull();
    expect(screen.queryByRole('button', { name: /^(Edit|Remove) sprint/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Save sprint/ })).toBeNull();
  });
});
