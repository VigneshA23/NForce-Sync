// @vitest-environment jsdom
/** ConfirmModal: unchanged behaviour for existing confirms, plus the opt-in "initial focus on Cancel". */
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { ConfirmModal } from './ConfirmModal';

beforeAll(() => {
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    value: (query: string) => ({
      matches: query.includes('prefers-reduced-motion'), media: query, onchange: null,
      addEventListener: () => {}, removeEventListener: () => {}, addListener: () => {}, removeListener: () => {}, dispatchEvent: () => false,
    }),
  });
});

afterEach(cleanup);

const renderConfirm = (extra: Partial<React.ComponentProps<typeof ConfirmModal>> = {}) => {
  const onClose = vi.fn();
  const onConfirm = vi.fn();
  render(<ConfirmModal open title="Delete it?" message="This cannot be undone." confirmLabel="Delete" onClose={onClose} onConfirm={onConfirm} {...extra} />);
  return { onClose, onConfirm };
};

describe('ConfirmModal', () => {
  it('renders as before: title, message, Cancel then the action, and both still work', () => {
    const { onClose, onConfirm } = renderConfirm();
    expect(screen.getByRole('dialog', { name: 'Delete it?' })).toBeTruthy();
    expect(screen.getByText('This cannot be undone.')).toBeTruthy();
    const buttons = screen.getAllByRole('button').map(b => b.textContent);
    expect(buttons.indexOf('Cancel')).toBeLessThan(buttons.indexOf('Delete'));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onClose).toHaveBeenCalledTimes(1);
    fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });

  it('by default NO button is pre-focused: focus goes to the dialog itself, so existing confirms do not change behaviour', () => {
    renderConfirm();
    expect(document.activeElement).toBe(screen.getByRole('dialog'));
    expect(screen.getByRole('button', { name: 'Cancel' }).hasAttribute('data-autofocus')).toBe(false);
  });

  it('with initialFocus="cancel" (opt-in) keyboard focus starts on Cancel', () => {
    renderConfirm({ initialFocus: 'cancel' });
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Cancel' }));
  });

  it('shows the pending label and disables the action while working', () => {
    renderConfirm({ isPending: true });
    const action = screen.getByRole('button', { name: 'Working…' }) as HTMLButtonElement;
    expect(action.disabled).toBe(true);
  });
});
