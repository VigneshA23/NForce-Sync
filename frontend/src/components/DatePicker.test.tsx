// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { DatePicker } from './DatePicker';

afterEach(cleanup);

describe('DatePicker', () => {
  it('shows the stored yyyy-MM-dd date as DD-MM-YYYY, whatever the browser language is', () => {
    render(<DatePicker value="2026-12-01" onChange={() => {}} />);
    expect((screen.getByPlaceholderText('Select date') as HTMLInputElement).value).toBe('01-12-2026');
  });

  it('opens on a click, hands back an ISO date for the day chosen and closes', () => {
    const onChange = vi.fn();
    render(<DatePicker value="2026-12-01" onChange={onChange} />);
    fireEvent.click(screen.getByPlaceholderText('Select date'));
    fireEvent.click(screen.getByRole('button', { name: '15' }));
    expect(onChange).toHaveBeenCalledWith('2026-12-15');
    expect(screen.queryByRole('button', { name: 'Next month' })).toBeNull();
  });

  it('greys out days before min, so they cannot be chosen', () => {
    const onChange = vi.fn();
    render(<DatePicker value="2026-12-10" min="2026-12-05" onChange={onChange} />);
    fireEvent.click(screen.getByPlaceholderText('Select date'));
    expect((screen.getByRole('button', { name: '4' }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('button', { name: '5' }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('puts the id and the accessibility flags on the text box, so a label can name it and a form can focus it', () => {
    render(<><label htmlFor="d">Sprint start</label><DatePicker id="d" value="" onChange={() => {}} ariaRequired ariaInvalid ariaDescribedBy="d-err" /></>);
    const box = screen.getByLabelText('Sprint start');
    expect(box.getAttribute('aria-required')).toBe('true');
    expect(box.getAttribute('aria-invalid')).toBe('true');
    expect(box.getAttribute('aria-describedby')).toBe('d-err');
  });
});
