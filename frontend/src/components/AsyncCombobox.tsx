import { useEffect, useId, useRef, useState } from 'react';
import { Check, ChevronDown } from 'lucide-react';
import { fieldLabelStyle, fieldStyle } from '../lib/uiStyles';

export interface ComboOption {
  id: number;
  label: string;
}

/**
 * A searchable single-select whose options come from the SERVER: the parent debounces what is typed, fetches, and passes the
 * results in. (ProjectsAllocation.tsx's SearchableSelect filters a fixed list in the browser; this one cannot, because the list
 * is too large or too sensitive to send whole.)
 *
 * Follows the WAI-ARIA 1.2 combobox-with-listbox pattern: a labelled `role="combobox"` input that owns a `role="listbox"`,
 * the highlighted option is announced through `aria-activedescendant`, and loading / empty / error text is a polite live
 * region. Keyboard: ArrowDown/ArrowUp open and move, Home/End jump, Enter picks, Escape closes (and is swallowed, so it does
 * not also close a dialog around it), Tab leaves.
 *
 * Closed, the input shows the current selection; opening it clears the text so the first results are the unfiltered list.
 */
export function AsyncCombobox({
  id, label, value, onSelect, options, loading, error, emptyText, onQueryChange, onOpenChange,
  placeholder = 'Search by name…', disabled = false, maxLength, hint,
}: {
  id: string;
  label: string;
  /** The current selection, shown while closed. */
  value: ComboOption | null;
  onSelect: (option: ComboOption) => void;
  /** Results for the text typed so far (the parent fetches them). */
  options: ComboOption[];
  loading: boolean;
  error?: string | null;
  emptyText: string;
  /** Called with the raw text on every keystroke; the parent debounces. */
  onQueryChange: (query: string) => void;
  onOpenChange?: (open: boolean) => void;
  placeholder?: string;
  disabled?: boolean;
  maxLength?: number;
  hint?: string;
}) {
  const uid = useId();
  const listId = `${uid}-list`;
  const statusId = `${uid}-status`;
  const hintId = `${uid}-hint`;
  const optionId = (i: number) => `${uid}-opt-${i}`;

  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(-1);
  const wrapRef = useRef<HTMLDivElement>(null);
  const activeRef = useRef<HTMLLIElement>(null);

  function changeOpen(next: boolean) {
    setOpen(next);
    onOpenChange?.(next);
  }

  function openList() {
    if (disabled || open) return;
    setQuery('');
    setActive(-1);
    onQueryChange('');
    changeOpen(true);
  }

  function close() {
    if (!open) return;
    changeOpen(false);
    setQuery('');
    setActive(-1);
  }

  function choose(option: ComboOption) {
    onSelect(option);
    close();
  }

  // keep the highlighted option scrolled into view
  useEffect(() => {
    activeRef.current?.scrollIntoView?.({ block: 'nearest' });
  }, [active]);

  // a new result list invalidates the highlight
  useEffect(() => {
    setActive(-1);
  }, [options]);

  function onKeyDown(e: React.KeyboardEvent<HTMLInputElement>) {
    if (disabled) return;
    switch (e.key) {
      case 'ArrowDown':
        e.preventDefault();
        if (!open) { openList(); return; }
        if (options.length) setActive(i => Math.min(options.length - 1, i + 1));
        break;
      case 'ArrowUp':
        e.preventDefault();
        if (!open) { openList(); return; }
        if (options.length) setActive(i => Math.max(0, i === -1 ? 0 : i - 1));
        break;
      case 'Home':
        if (open && options.length) { e.preventDefault(); setActive(0); }
        break;
      case 'End':
        if (open && options.length) { e.preventDefault(); setActive(options.length - 1); }
        break;
      case 'Enter':
        if (open && active >= 0 && options[active]) { e.preventDefault(); choose(options[active]); }
        break;
      case 'Escape':
        if (open) { e.preventDefault(); e.stopPropagation(); close(); }
        break;
      case 'Tab':
        close();
        break;
      default:
    }
  }

  function onBlur(e: React.FocusEvent) {
    if (!wrapRef.current?.contains(e.relatedTarget as Node | null)) close();
  }

  const showStatus = open && (loading || !!error || options.length === 0);
  const statusText = error ? error : loading ? 'Searching…' : emptyText;

  return (
    <div ref={wrapRef} style={{ position: 'relative' }} onBlur={onBlur}>
      <label htmlFor={id} style={fieldLabelStyle}>{label}</label>
      <div style={{ position: 'relative' }}>
        <input
          id={id}
          className="nf-field"
          type="text"
          role="combobox"
          aria-expanded={open}
          aria-controls={listId}
          aria-autocomplete="list"
          aria-activedescendant={open && active >= 0 ? optionId(active) : undefined}
          aria-describedby={[showStatus ? statusId : null, hint ? hintId : null].filter(Boolean).join(' ') || undefined}
          autoComplete="off"
          disabled={disabled}
          maxLength={maxLength}
          placeholder={value ? undefined : placeholder}
          value={open ? query : (value?.label ?? '')}
          onChange={e => { setQuery(e.target.value); setActive(-1); onQueryChange(e.target.value); if (!open) changeOpen(true); }}
          onFocus={openList}
          onClick={openList}
          onKeyDown={onKeyDown}
          style={{ ...fieldStyle, paddingRight: 38, cursor: disabled ? 'not-allowed' : 'text', opacity: disabled ? 0.6 : 1 }}
        />
        <ChevronDown
          size={16}
          aria-hidden="true"
          style={{ position: 'absolute', right: 12, top: 13, color: 'var(--txt-dim)', pointerEvents: 'none' }}
        />
      </div>
      {hint && <div id={hintId} style={{ marginTop: 6, fontSize: 12, color: 'var(--txt-mut)' }}>{hint}</div>}

      {open && (
        <div
          style={{
            position: 'absolute', left: 0, right: 0, top: '100%', marginTop: 4, zIndex: 20,
            background: 'var(--panel)', border: '1px solid var(--line2)', borderRadius: 9,
            boxShadow: '0 12px 32px rgba(0,0,0,0.35)', maxHeight: 260, overflowY: 'auto',
          }}
        >
          <ul id={listId} role="listbox" aria-label={label} style={{ listStyle: 'none', margin: 0, padding: 4 }}>
            {options.map((o, i) => {
              const selected = value?.id === o.id;
              return (
                <li
                  key={o.id}
                  id={optionId(i)}
                  ref={i === active ? activeRef : undefined}
                  role="option"
                  aria-selected={selected}
                  // mouse-down, not click: the input must keep focus or its blur would close the list before the click lands
                  onMouseDown={e => e.preventDefault()}
                  onClick={() => choose(o)}
                  onMouseEnter={() => setActive(i)}
                  style={{
                    display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8,
                    padding: '9px 10px', borderRadius: 6, cursor: 'pointer', fontSize: 13, color: 'var(--txt)',
                    background: i === active ? 'var(--raised2)' : 'transparent',
                  }}
                >
                  <span>{o.label}</span>
                  {selected && <Check size={14} aria-hidden="true" style={{ color: 'var(--brand-bright)' }} />}
                </li>
              );
            })}
          </ul>
          <div
            id={statusId}
            role="status"
            aria-live="polite"
            style={showStatus
              ? { padding: '10px 12px', fontSize: 12, color: error ? 'var(--risk)' : 'var(--txt-mut)' }
              : { position: 'absolute', width: 1, height: 1, overflow: 'hidden', clip: 'rect(0 0 0 0)' }}
          >
            {showStatus ? statusText : ''}
          </div>
        </div>
      )}
    </div>
  );
}
