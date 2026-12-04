// @vitest-environment jsdom
/**
 * The Status Report escalation time on the Business Rules page ("Notifications & Escalation" card): how many hours a submitted report
 * waits for its Team Lead before it goes to the Project Manager too. It sits beside the EOD escalation time but is a separate setting,
 * is saved with the same Save button, and is limited to 1 to 168 hours. The API client is mocked at the module boundary.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ToastProvider } from '../../lib/toast';

const api = vi.hoisted(() => ({
  getBusinessRuleConfig: vi.fn(),
  updateTimeAttendance: vi.fn(),
  updateNotifications: vi.fn(),
  updateAllowances: vi.fn(),
  listShifts: vi.fn(),
  createShift: vi.fn(),
  updateShift: vi.fn(),
  toggleShift: vi.fn(),
  deleteShift: vi.fn(),
  listHolidays: vi.fn(),
  createHoliday: vi.fn(),
  updateHoliday: vi.fn(),
  deleteHoliday: vi.fn(),
}));
vi.mock('../../api/businessRules', () => api);
const listAuditLog = vi.hoisted(() => vi.fn());
vi.mock('../../api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../api/admin')>()),
  listAuditLog,
}));

import BusinessRules from './BusinessRules';

const CONFIG = {
  workingHoursPerDay: 8, weekendRule: 'SAT_SUN', escalationSlaHours: 1, statusReportEscalationSlaHours: 48,
  lockoutAttemptThreshold: 5, lockoutDurationMinutes: 15, monthlyAdjustmentMinutes: 120,
};

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <ToastProvider><BusinessRules /></ToastProvider>
    </QueryClientProvider>,
  );
}

const sr = () => screen.getByLabelText('Status Report escalation') as HTMLInputElement;
const eod = () => screen.getByLabelText('EOD escalation') as HTMLInputElement;
const type = (el: HTMLElement, value: string) => fireEvent.change(el, { target: { value } });
/** The Save button of the Notifications & Escalation card. */
const saveNotifications = () => {
  const card = screen.getByRole('heading', { name: 'Notifications & Escalation' }).closest('section, div[class], div') as HTMLElement;
  let node: HTMLElement | null = card;
  while (node && !node.querySelector('#sr-sla-input')) node = node.parentElement;
  return (node as HTMLElement).querySelector('button:not([disabled])[class*="primary"], button') as HTMLButtonElement;
};

beforeEach(() => {
  api.getBusinessRuleConfig.mockResolvedValue(CONFIG);
  api.listShifts.mockResolvedValue([]);
  api.listHolidays.mockResolvedValue([]);
  api.updateNotifications.mockImplementation(async (p: Record<string, number>) => ({ ...CONFIG, ...p }));
  listAuditLog.mockResolvedValue({ content: [], totalPages: 0, totalElements: 0, number: 0, size: 1 });
});
afterEach(() => { cleanup(); vi.clearAllMocks(); });

describe('Status Report escalation on the Business Rules page', () => {
  it('shows its own field beside the EOD one, filled from the server, with a plain explanation', async () => {
    renderPage();
    await waitFor(() => expect(sr().value).toBe('48'));
    expect(eod().value).toBe('1');                          // the EOD time is untouched by it
    expect(screen.getByText(/not decided by its Team Lead within this time goes to the Project Manager too/)).toBeTruthy();
    expect(sr().getAttribute('aria-describedby')).toBe('sr-sla-help');
  });

  it('saves it together with the other notification settings, as a whole number', async () => {
    renderPage();
    await waitFor(() => expect(sr().value).toBe('48'));
    type(sr(), '72');
    fireEvent.click(saveNotifications());
    await waitFor(() => expect(api.updateNotifications).toHaveBeenCalledTimes(1));
    // (react-query passes a second argument to the mutation function: only the payload matters here)
    expect(api.updateNotifications.mock.calls[0][0]).toEqual({
      escalationSlaHours: 1, statusReportEscalationSlaHours: 72, lockoutAttemptThreshold: 5, lockoutDurationMinutes: 15,
    });
  });

  it('refuses a value outside 1 to 168, or empty, or fractional, before anything is sent', async () => {
    renderPage();
    await waitFor(() => expect(sr().value).toBe('48'));
    for (const bad of ['0', '169', '-3', '', '2.5']) {
      type(sr(), bad);
      fireEvent.click(saveNotifications());
      expect(await screen.findByText('Enter a whole number of hours between 1 and 168.'), bad).toBeTruthy();
    }
    expect(api.updateNotifications).not.toHaveBeenCalled();
    type(sr(), '168');                                       // the limit itself is fine
    fireEvent.click(saveNotifications());
    await waitFor(() => expect(api.updateNotifications).toHaveBeenCalledTimes(1));
  });

  it('the two escalation times are labelled so they cannot be mixed up', async () => {
    renderPage();
    await waitFor(() => expect(sr().value).toBe('48'));
    expect(screen.getByText('EOD escalation')).toBeTruthy();
    expect(screen.getByText('Status Report escalation')).toBeTruthy();
    expect(screen.queryByLabelText('Escalation SLA')).toBeNull();      // the old, ambiguous name is gone
  });

  it('the "last updated" caption also looks for the Status Report setting in the audit log', async () => {
    renderPage();
    await waitFor(() => expect(sr().value).toBe('48'));
    await waitFor(() => expect(listAuditLog).toHaveBeenCalled());
    const names = listAuditLog.mock.calls.map(c => String((c[0] as { entityNames?: string }).entityNames ?? ''));
    expect(names.some(n => n.includes('Status Report Escalation SLA'))).toBe(true);
  });
});
