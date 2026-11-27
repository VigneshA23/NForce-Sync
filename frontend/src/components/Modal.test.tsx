// @vitest-environment jsdom
/**
 * Modal focus handling: focus moves into the dialog on open (keeping a child's autoFocus), Tab stays inside it, nested
 * dialogs trap independently, and focus goes back to the opener on close. The panel is a real framer-motion panel; reduced
 * motion is switched on so enter/exit finish immediately.
 */
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { Modal } from './Modal';

beforeAll(() => {
  // jsdom has no matchMedia; framer-motion's useReducedMotion reads it. Reduced motion = no animation delay.
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    value: (query: string) => ({
      matches: query.includes('prefers-reduced-motion'), media: query, onchange: null,
      addEventListener: () => {}, removeEventListener: () => {}, addListener: () => {}, removeListener: () => {}, dispatchEvent: () => false,
    }),
  });
});

afterEach(cleanup);

/** Opener button + a dialog it toggles; `children` is the dialog body. */
function Harness({ children, footer, onClose }: { children?: React.ReactNode; footer?: React.ReactNode; onClose?: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <button onClick={() => setOpen(true)}>open it</button>
      <Modal open={open} title="Test dialog" onClose={() => { onClose?.(); setOpen(false); }} footer={footer}>{children}</Modal>
    </div>
  );
}

const dialog = () => screen.getByRole('dialog');

function openDialog() {
  const opener = screen.getByRole('button', { name: 'open it' });
  opener.focus();
  fireEvent.click(opener);
  return opener;
}

/** Fires Tab / Shift+Tab on whatever has focus; returns false when the keydown's default was prevented (focus was redirected). */
const tab = (shift = false) => fireEvent.keyDown(document.activeElement as Element, { key: 'Tab', shiftKey: shift });

describe('Modal focus handling', () => {
  it('moves focus into the dialog on open (the panel, a named container) when nothing inside took it', () => {
    render(<Harness><p>just text</p></Harness>);
    openDialog();
    expect(document.activeElement).toBe(dialog());
    expect(dialog().getAttribute('tabindex')).toBe('-1');
    expect(dialog().getAttribute('aria-modal')).toBe('true');
    expect(screen.getByRole('dialog', { name: 'Test dialog' })).toBe(dialog());
  });

  it('keeps focus on a child that took it with autoFocus', () => {
    render(<Harness><input aria-label="reason" autoFocus /></Harness>);
    openDialog();
    expect(document.activeElement).toBe(screen.getByLabelText('reason'));
  });

  it('focuses the element marked data-autofocus', () => {
    render(<Harness><button>first</button><button data-autofocus="">chosen</button></Harness>);
    openDialog();
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'chosen' }));
  });

  it('never guesses "the first field": with no marker and no autoFocus, focus lands on the panel, not on a child', () => {
    render(<Harness><input aria-label="a field" /></Harness>);
    openDialog();
    expect(document.activeElement).toBe(dialog());
    expect(document.activeElement).not.toBe(screen.getByLabelText('a field'));
  });

  it('Tab on the last focusable wraps to the first, Shift+Tab on the first wraps to the last', () => {
    render(<Harness footer={<button>footer action</button>}><input aria-label="a field" /></Harness>);
    openDialog();
    const items = [
      screen.getByRole('button', { name: 'Close dialog' }),   // header, first in DOM order
      screen.getByLabelText('a field'),
      screen.getByRole('button', { name: 'footer action' }),
    ];
    items[2].focus();
    expect(tab()).toBe(false);                                // default prevented: we redirected
    expect(document.activeElement).toBe(items[0]);
    expect(tab(true)).toBe(false);
    expect(document.activeElement).toBe(items[2]);
  });

  it('leaves Tab alone in the middle of the dialog (the browser moves focus itself)', () => {
    render(<Harness footer={<button>footer action</button>}><input aria-label="a field" /></Harness>);
    openDialog();
    screen.getByLabelText('a field').focus();
    expect(tab()).toBe(true);                                 // not prevented
    expect(document.activeElement).toBe(screen.getByLabelText('a field'));
  });

  it('with nothing focusable inside, Tab keeps focus on the panel instead of leaving the dialog', () => {
    // no header button to Tab to in this case would be unusual; force it by removing the close button from the query via a stub body
    render(<Harness><p>nothing to tab to</p></Harness>);
    openDialog();
    screen.getByRole('button', { name: 'Close dialog' }).setAttribute('aria-hidden', 'true');   // hidden from the focusable set
    expect(tab()).toBe(false);
    expect(document.activeElement).toBe(dialog());
  });

  it('Escape still closes it (existing behaviour)', async () => {
    const onClose = vi.fn();
    render(<Harness onClose={onClose}><p>x</p></Harness>);
    openDialog();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('on close, focus returns to what had it before the dialog opened', async () => {
    render(<Harness><input aria-label="reason" autoFocus /></Harness>);
    const opener = openDialog();
    fireEvent.click(screen.getByRole('button', { name: 'Close dialog' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(document.activeElement).toBe(opener);               // even though a child's autoFocus had moved focus meanwhile
  });

  it('if the opener is gone by then, closing does not throw and focus is not forced anywhere', async () => {
    function Vanishing() {
      const [open, setOpen] = useState(false);
      const [showOpener, setShowOpener] = useState(true);
      return (
        <div>
          {showOpener && <button onClick={() => { setOpen(true); }}>open it</button>}
          <button onClick={() => setShowOpener(false)}>remove opener</button>
          <Modal open={open} title="Test dialog" onClose={() => setOpen(false)}><p>x</p></Modal>
        </div>
      );
    }
    render(<Vanishing />);
    const opener = screen.getByRole('button', { name: 'open it' });
    opener.focus();
    fireEvent.click(opener);
    fireEvent.click(screen.getByRole('button', { name: 'remove opener' }));
    expect(() => fireEvent.click(screen.getByRole('button', { name: 'Close dialog' }))).not.toThrow();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('stacked dialogs trap independently: Tab on the top dialog\'s last control wraps inside it, not into the one beneath', () => {
    function Stacked() {
      const [inner, setInner] = useState(false);
      return (
        <Modal open title="Outer" onClose={() => {}}>
          <button onClick={() => setInner(true)}>open inner</button>
          <Modal open={inner} title="Inner" onClose={() => setInner(false)} footer={<button>inner footer</button>}>
            <input aria-label="inner field" />
          </Modal>
        </Modal>
      );
    }
    render(<Stacked />);
    fireEvent.click(screen.getByRole('button', { name: 'open inner' }));
    const innerDialog = screen.getByRole('dialog', { name: 'Inner' });
    const innerButtons = Array.from(innerDialog.querySelectorAll('button'));
    const innerLast = innerButtons[innerButtons.length - 1];
    const innerFirst = innerButtons[0];
    innerLast.focus();
    tab();
    expect(document.activeElement).toBe(innerFirst);           // wrapped inside the inner dialog
    expect(innerDialog.contains(document.activeElement)).toBe(true);
  });
});
