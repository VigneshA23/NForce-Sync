// @vitest-environment jsdom
/**
 * AsyncCombobox: the WAI-ARIA combobox/listbox contract, the keyboard, and its loading / empty / error text. The options come
 * from the parent (the server), so these tests drive it with plain props.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { AsyncCombobox, type ComboOption } from './AsyncCombobox';

const RAVI: ComboOption = { id: 2, label: 'Ravi Kumar' };
const ASHA: ComboOption = { id: 3, label: 'Asha Rao' };

function Harness(props: Partial<React.ComponentProps<typeof AsyncCombobox>> & { onKeyDownOutside?: () => void }) {
  const [value, setValue] = useState<ComboOption | null>(props.value ?? null);
  return (
    <div onKeyDown={props.onKeyDownOutside}>
      <AsyncCombobox
        id="poc"
        label="Status report POC"
        value={value}
        onSelect={o => { setValue(o); props.onSelect?.(o); }}
        options={props.options ?? [RAVI, ASHA]}
        loading={props.loading ?? false}
        error={props.error}
        emptyText="No active allocated users match"
        onQueryChange={props.onQueryChange ?? (() => {})}
        onOpenChange={props.onOpenChange}
        disabled={props.disabled}
        maxLength={props.maxLength}
      />
    </div>
  );
}

afterEach(cleanup);

// by role + accessible name: the open listbox carries the same label, so a plain label lookup would match both
const input = () => screen.getByRole('combobox', { name: 'Status report POC' }) as HTMLInputElement;

describe('AsyncCombobox', () => {
  it('is a labelled combobox that owns a listbox, closed until used', () => {
    render(<Harness />);
    expect(input().getAttribute('role')).toBe('combobox');
    expect(input().getAttribute('aria-expanded')).toBe('false');
    expect(input().getAttribute('aria-autocomplete')).toBe('list');
    expect(screen.queryByRole('listbox')).toBeNull();
  });

  it('shows the current selection while closed', () => {
    render(<Harness value={ASHA} />);
    expect(input().value).toBe('Asha Rao');
  });

  it('opens on focus with the unfiltered list and asks the parent for it', () => {
    const onQueryChange = vi.fn();
    const onOpenChange = vi.fn();
    render(<Harness onQueryChange={onQueryChange} onOpenChange={onOpenChange} />);
    fireEvent.focus(input());
    expect(input().getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByRole('listbox').getAttribute('aria-label')).toBe('Status report POC');
    expect(screen.getAllByRole('option').map(o => o.textContent)).toEqual(['Ravi Kumar', 'Asha Rao']);
    expect(onQueryChange).toHaveBeenCalledWith('');
    expect(onOpenChange).toHaveBeenCalledWith(true);
    expect(input().value).toBe(''); // opening clears the text so the first results are the whole list
  });

  it('reports every keystroke raw, for the parent to debounce', () => {
    const onQueryChange = vi.fn();
    render(<Harness onQueryChange={onQueryChange} />);
    fireEvent.focus(input());
    fireEvent.change(input(), { target: { value: 'Ra' } });
    fireEvent.change(input(), { target: { value: 'Rav' } });
    expect(onQueryChange).toHaveBeenLastCalledWith('Rav');
    expect(onQueryChange.mock.calls.map(c => c[0])).toEqual(['', 'Ra', 'Rav']);
  });

  it('moves with the arrow keys, announces the highlight with aria-activedescendant, and picks with Enter', () => {
    const onSelect = vi.fn();
    render(<Harness onSelect={onSelect} />);
    fireEvent.focus(input());

    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    const options = screen.getAllByRole('option');
    expect(input().getAttribute('aria-activedescendant')).toBe(options[0].id);
    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    expect(input().getAttribute('aria-activedescendant')).toBe(options[1].id);
    fireEvent.keyDown(input(), { key: 'ArrowDown' }); // stops at the end
    expect(input().getAttribute('aria-activedescendant')).toBe(options[1].id);
    fireEvent.keyDown(input(), { key: 'ArrowUp' });
    expect(input().getAttribute('aria-activedescendant')).toBe(options[0].id);
    fireEvent.keyDown(input(), { key: 'End' });
    expect(input().getAttribute('aria-activedescendant')).toBe(options[1].id);
    fireEvent.keyDown(input(), { key: 'Home' });
    expect(input().getAttribute('aria-activedescendant')).toBe(options[0].id);

    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(onSelect).toHaveBeenCalledWith(ASHA);
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(input().value).toBe('Asha Rao');
  });

  it('opens from the keyboard when closed (ArrowDown)', () => {
    render(<Harness value={ASHA} />);
    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    expect(input().getAttribute('aria-expanded')).toBe('true');
  });

  it('Enter with nothing highlighted picks nothing', () => {
    const onSelect = vi.fn();
    render(<Harness onSelect={onSelect} />);
    fireEvent.focus(input());
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(onSelect).not.toHaveBeenCalled();
  });

  it('Escape closes the list and is swallowed, so it cannot also close a dialog around it', () => {
    const outside = vi.fn();
    render(<Harness onKeyDownOutside={outside} />);
    fireEvent.focus(input());
    fireEvent.keyDown(input(), { key: 'Escape' });
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(input().getAttribute('aria-expanded')).toBe('false');
    expect(outside).not.toHaveBeenCalled();
    // with nothing open, Escape is left alone for whoever is listening
    fireEvent.keyDown(input(), { key: 'Escape' });
    expect(outside).toHaveBeenCalledTimes(1);
  });

  it('picks with the mouse and marks the chosen option', () => {
    const onSelect = vi.fn();
    render(<Harness value={RAVI} onSelect={onSelect} />);
    fireEvent.focus(input());
    const options = screen.getAllByRole('option');
    expect(options[0].getAttribute('aria-selected')).toBe('true');
    expect(options[1].getAttribute('aria-selected')).toBe('false');
    fireEvent.click(options[1]);
    expect(onSelect).toHaveBeenCalledWith(ASHA);
  });

  it('says it is searching while loading, and says nothing matches when the list is empty', () => {
    const { rerender } = render(<Harness options={[]} loading />);
    fireEvent.focus(input());
    expect(screen.getByRole('status').textContent).toBe('Searching…');
    rerender(<Harness options={[]} loading={false} />);
    expect(screen.getByRole('status').textContent).toBe('No active allocated users match');
  });

  it('shows a search error in the live region', () => {
    render(<Harness options={[]} error="Search text is too long" />);
    fireEvent.focus(input());
    expect(screen.getByRole('status').textContent).toBe('Search text is too long');
  });

  it('does not open when disabled', () => {
    render(<Harness disabled />);
    expect(input().disabled).toBe(true);
    fireEvent.focus(input());
    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    expect(screen.queryByRole('listbox')).toBeNull();
  });

  it('limits what can be typed', () => {
    render(<Harness maxLength={100} />);
    expect(input().maxLength).toBe(100);
  });
});
