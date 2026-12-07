/**
 * Test-only stand-in for `components/DatePicker`: a plain `<input type="date">` with the same props, so a page test can set a
 * date with one `fireEvent.change` and read the ISO value back. The real picker (calendar panel, DD-MM-YYYY box) has its own
 * tests in `components/DatePicker.test.tsx`. Use it as:
 *   vi.mock('../../components/DatePicker', async () => import('../../lib/testStubs/DatePickerStub'));
 */
export function DatePicker({ id, value, onChange, min, max, disabled, ariaRequired, ariaInvalid, ariaDescribedBy }: {
  id?: string; value: string; onChange: (iso: string) => void; min?: string; max?: string; disabled?: boolean;
  ariaRequired?: boolean; ariaInvalid?: boolean; ariaDescribedBy?: string;
  inputStyle?: unknown; quickNav?: boolean; clearable?: boolean; placeholder?: string;
}) {
  return (
    <input
      id={id} type="date" value={value} min={min} max={max} disabled={disabled}
      aria-required={ariaRequired ? true : undefined} aria-invalid={ariaInvalid ? true : undefined} aria-describedby={ariaDescribedBy}
      onChange={e => onChange(e.target.value)}
    />
  );
}
