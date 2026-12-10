import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useSearchParams } from 'react-router-dom';
import {
  FolderKanban, Users, Plus, RefreshCw, AlertTriangle, Trash2, Pencil,
  ArrowUp, ArrowDown, ArrowUpDown, X,
} from 'lucide-react';
import { Modal } from '../../components/Modal';
import { Pagination } from '../../components/Pagination';
import { FilterGrid, FilterSearch, FilterSelect } from '../../components/FilterField';
import { GlobalLoader } from '../../components/GlobalLoader';
import { StrictDateInput } from '../../components/StrictDateInput';
import { useToast } from '../../lib/toast';
import { todayISO, formatDateShort } from '../../lib/date';
import { useQuery } from '@tanstack/react-query';
import { extractApiError, listProjectTypes } from '../../api/admin';
import {
  useAllProjects, useAllocations, useAssignableEmployees,
  useCreateProject, useUpdateProject, useCreateAllocation, useUpdateAllocation, useDeleteAllocation,
  useAssignableLeads,
  useAssignableProjectManagers,
} from '../../api/projects';
import type { ProjectFullDto, AllocationDto } from '../../api/projects';
import {
  windowsOverlap, overlappingAllocations, overlappingAllocationTotal, findAllocationClash, hasStarted,
} from '../../lib/allocationHelpers';

// ── Shared styles ─────────────────────────────────────────────────────────────

const inputStyle: React.CSSProperties = {
  width: '100%',
  background: 'var(--shell)',
  border: '1px solid var(--line2)',
  borderRadius: 6,
  padding: '9px 12px',
  color: 'var(--txt)',
  fontSize: 13,
  outline: 'none',
  fontFamily: 'Inter, sans-serif',
  boxSizing: 'border-box',
};

const labelStyle: React.CSSProperties = {
  display: 'block', fontSize: 11, fontWeight: 550,
  color: 'var(--txt-mut)', marginBottom: 5, letterSpacing: '0.03em',
};

const thStyle: React.CSSProperties = {
  padding: '10px 16px',
  fontSize: 11,
  fontWeight: 600,
  color: 'var(--txt-dim)',
  textAlign: 'left',
  letterSpacing: '0.06em',
  textTransform: 'uppercase',
  background: 'var(--raised)',
  borderBottom: '1px solid var(--line)',
  whiteSpace: 'nowrap',
};

const tdStyle: React.CSSProperties = {
  padding: '12px 16px',
  verticalAlign: 'middle',
  borderBottom: '1px solid var(--line)',
  fontSize: 13,
  color: 'var(--txt)',
};

export type Tab = 'projects' | 'allocation';

const STATUS_CFG: Record<string, { color: string; label: string }> = {
  ACTIVE:    { color: '#2FB67C', label: 'Active' },
  ON_HOLD:   { color: '#E0A93B', label: 'On Hold' },
  COMPLETED: { color: '#4C8DD6', label: 'Completed' },
  INACTIVE:  { color: '#9BA1AC', label: 'Inactive' },
};

function StatusBadge({ status }: { status: string }) {
  const cfg = STATUS_CFG[status] ?? { color: '#9BA1AC', label: status };
  return (
    <span style={{
      display: 'inline-block', padding: '3px 8px', borderRadius: 20,
      fontSize: 11, fontWeight: 500,
      background: `color-mix(in srgb, ${cfg.color} 14%, transparent)`,
      border: `1px solid color-mix(in srgb, ${cfg.color} 30%, transparent)`,
      color: cfg.color,
    }}>
      {cfg.label}
    </span>
  );
}

type AllocationSortKey = 'employee' | 'project';

/**
 * Clickable column header: first click sorts A–Z, the next flips to Z–A. `dir` is null when this
 * column isn't the active sort, which shows a faint double arrow to advertise that it is sortable.
 */
function SortableTh({ label, dir, onToggle }: {
  label: string; dir: 'asc' | 'desc' | null; onToggle: () => void;
}) {
  return (
    <th
      style={{ ...thStyle, padding: 0 }}
      aria-sort={dir === 'asc' ? 'ascending' : dir === 'desc' ? 'descending' : 'none'}
    >
      <button
        type="button"
        onClick={onToggle}
        title={dir === 'asc' ? 'Sorted A–Z, click for Z–A'
          : dir === 'desc' ? 'Sorted Z–A, click for A–Z'
            : `Sort by ${label.toLowerCase()} A–Z`}
        style={{
          display: 'inline-flex', alignItems: 'center', gap: 5,
          width: '100%', padding: '10px 16px',
          background: 'transparent', border: 'none', cursor: 'pointer',
          font: 'inherit', color: dir ? 'var(--txt)' : 'var(--txt-dim)',
          letterSpacing: 'inherit', textTransform: 'inherit', textAlign: 'left',
        }}
      >
        {label}
        {dir === 'asc' ? <ArrowUp size={12} aria-hidden="true" />
          : dir === 'desc' ? <ArrowDown size={12} aria-hidden="true" />
            : <ArrowUpDown size={12} aria-hidden="true" style={{ opacity: 0.55 }} />}
      </button>
    </th>
  );
}

function ErrorBanner({ message }: { message: string }) {
  return (
    <div style={{
      display: 'flex', alignItems: 'flex-start', gap: 8,
      padding: '10px 14px', borderRadius: 7, marginBottom: 14,
      background: 'rgba(228,55,61,.10)', border: '1px solid rgba(228,55,61,.25)',
      fontSize: 12, color: 'var(--risk)',
    }} role="alert">
      <AlertTriangle size={14} style={{ flexShrink: 0, marginTop: 1 }} aria-hidden="true" />
      {message}
    </div>
  );
}

function IconButton({ icon, label, danger, onClick, disabled }: {
  icon: React.ReactNode; label: string; danger?: boolean; onClick: () => void; disabled?: boolean;
}) {
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      aria-label={label}
      title={label}
      style={{
        display: 'inline-flex', alignItems: 'center', gap: 5,
        padding: '5px 10px', background: 'transparent',
        border: `1px solid ${danger ? 'rgba(228,55,61,.3)' : 'var(--line2)'}`,
        borderRadius: 6, color: danger ? '#E4373D' : 'var(--txt-mut)',
        fontSize: 11, fontWeight: 500,
        cursor: disabled ? 'not-allowed' : 'pointer',
      }}
    >
      {icon}
    </button>
  );
}

function Toolbar({ count, noun, onAdd, addLabel, filters, hideAdd }: {
  count: number | undefined; noun: string;
  onAdd: () => void; addLabel: string;
  /** Optional filter row (a <FilterGrid>), rendered full-width under the header row. */
  filters?: React.ReactNode;
  /** Super Admin Reportee Views are read-only — hides the "New X" affordance without touching
   *  the PM's own page, which never sets this. */
  hideAdd?: boolean;
}) {
  return (
    <>
      <div style={{
        padding: '10px 20px', borderBottom: '1px solid var(--line)', minHeight: 34,
        display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12,
      }}>
        <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
          {count != null && (
            <span style={{ color: 'var(--txt-dim)', fontWeight: 400, whiteSpace: 'nowrap' }}>
              {count} {count === 1 ? noun : `${noun}s`}
            </span>
          )}
        </div>
        <div style={{ display: 'flex', gap: 8, flexShrink: 0 }}>
          {!hideAdd && (
            <button
              onClick={onAdd}
              style={{
                display: 'inline-flex', alignItems: 'center', gap: 6,
                padding: '7px 14px', background: 'var(--brand)', border: 'none',
                borderRadius: 6, color: '#fff', fontSize: 12, fontWeight: 600, cursor: 'pointer',
              }}
            >
              <Plus size={14} aria-hidden="true" /> {addLabel}
            </button>
          )}
        </div>
      </div>
      {filters}
    </>
  );
}

// ── Project create / edit modal ────────────────────────────────────────────────

interface ProjectFormState {
  code: string;
  name: string;
  client: string;
  /** Project Type id from the Organization Master, as a string for the <select>. */
  projectTypeId: string;
  status: ProjectFullDto['status'];
  startDate: string;
  endDate: string;
  /** The project's Team Lead, held as a string because it is bound to a <select>. */
  leadId: string;
  /** The overseeing PM — what scopes their Approvals queue, dashboard and reports. */
  pmId: string;
}

/**
 * Trailing-edge debounce. Keeps a fast-typing search box from re-filtering on every keystroke.
 * Local because the repo has no debounce utility and no new dependency is warranted for it.
 */
function useDebouncedValue<T>(value: T, delayMs: number): T {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delayMs);
    return () => clearTimeout(timer);
  }, [value, delayMs]);
  return debounced;
}


/**
 * ISO `yyyy-MM-dd` → `DD-MM-YYYY` for display; a plain hyphen when absent.
 *
 * Splits the string rather than going through `new Date(iso)`, which parses a bare date as UTC
 * midnight and would render the previous day for anyone west of UTC.
 */
function fmtDateDMY(iso: string | null | undefined): string {
  if (!iso) return '-';
  const [y, m, d] = iso.split('-');
  return y && m && d ? `${d}-${m}-${y}` : iso;
}

/** The only allocation % values the form accepts — multiples of 10 from 10 through 100. */
const ALLOCATION_PCT_OPTIONS = [10, 20, 30, 40, 50, 60, 70, 80, 90, 100];

/** Mirrors AllocationService.requirePctValid — kept as a single source so the "which values are
 * even offered" list and "is this value valid" check can never drift apart. */
function isValidAllocationPct(pct: number | null): pct is number {
  return pct !== null && Number.isInteger(pct) && pct >= 10 && pct <= 100 && pct % 10 === 0;
}

/** Shared wording for the clash message, so both allocation modals read identically. */
function describeClash(a: AllocationDto): string {
  const window = a.effectiveTo
    ? `from ${fmtDateDMY(a.effectiveFrom)} to ${fmtDateDMY(a.effectiveTo)}`
    : `from ${fmtDateDMY(a.effectiveFrom)} onwards (no end date)`;
  return `${a.employeeName} is already allocated to ${a.projectCode} ${window}.`
    + ' Choose dates outside that window.';
}

/**
 * Shared "Current / New / Total Allocation" summary shown in both allocation modals. When
 * `currentItems` / `incomingLabel` are given (Edit), each row names its project; otherwise it
 * shows the bare percentages (Create).
 */
function AllocationTotalSummary({ current, incoming, currentItems, incomingLabel }: {
  current: number;
  incoming: number;
  currentItems?: Array<{ key: number; label: string; pct: number }>;
  incomingLabel?: string;
}) {
  const total = current + incoming;
  const over = total > 100;
  return (
    <div style={{
      display: 'flex', flexDirection: 'column', gap: 4,
      padding: '10px 14px', borderRadius: 7, marginBottom: 14,
      background: over ? 'rgba(224,169,59,.10)' : 'var(--raised)',
      border: `1px solid ${over ? 'rgba(224,169,59,.35)' : 'var(--line)'}`,
      fontSize: 12,
    }}>
      {/* Project names sit beside the label on the same row ("Name – 50%"), not on lines below it.
          Several current allocations stack inside the value cell, right-aligned. */}
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, color: 'var(--txt-mut)' }}>
        <span style={{ flexShrink: 0 }}>Current Allocation</span>
        {currentItems && currentItems.length > 0 ? (
          <span style={{ textAlign: 'right', minWidth: 0, overflowWrap: 'anywhere' }}>
            {currentItems.map(item => (
              <span key={item.key} style={{ display: 'block' }}>{item.label} – {item.pct}%</span>
            ))}
          </span>
        ) : (
          <span>{current}%</span>
        )}
      </div>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, color: 'var(--txt-mut)' }}>
        <span style={{ flexShrink: 0 }}>New Allocation</span>
        <span style={{ textAlign: 'right', minWidth: 0, overflowWrap: 'anywhere' }}>
          {incomingLabel ? `${incomingLabel} – ${incoming}%` : `${incoming}%`}
        </span>
      </div>
      <div style={{
        display: 'flex', justifyContent: 'space-between', fontWeight: 600, paddingTop: 4,
        marginTop: 2, borderTop: '1px solid var(--line)',
        color: over ? 'var(--warn)' : 'var(--txt)',
      }}>
        <span>Total Allocation</span><span>{total}%</span>
      </div>
      {over && (
        <div style={{ display: 'flex', alignItems: 'flex-start', gap: 6, color: 'var(--warn)', marginTop: 4 }}>
          <AlertTriangle size={12} style={{ flexShrink: 0, marginTop: 1 }} aria-hidden="true" />
          <span>This employee's total allocation across overlapping projects will exceed 100% for this period.</span>
        </div>
      )}
    </div>
  );
}

/** Earliest selectable end date: the day after the start, since the two may not be equal. */
function dayAfterISO(iso: string): string | undefined {
  if (!iso) return undefined;
  const d = new Date(`${iso}T00:00:00Z`);
  if (Number.isNaN(d.getTime())) return undefined;
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().slice(0, 10);
}

const EMPTY_PROJECT_FORM: ProjectFormState = {
  code: '', name: '', client: '', projectTypeId: '',
  status: 'ACTIVE', startDate: todayISO(), endDate: '', leadId: '', pmId: '',
};

/** Inline validation message shown directly under the field it belongs to. */
function FieldError({ msg }: { msg?: string }) {
  if (!msg) return null;
  return (
    <p role="alert" style={{ fontSize: 11, margin: '5px 0 0', color: 'var(--risk)' }}>{msg}</p>
  );
}

/**
 * Combobox that filters a list of options by free-text search. Replaces plain <select> where
 * the list is long enough that scrolling is impractical (leads, managers, employees).
 *
 * `clearable` (opt-in) shows a × button while a value is selected; it calls onChange('') so the
 * caller can treat the field as empty. Other selects are unchanged.
 */
function SearchableSelect({ value, onChange, options, placeholder, autoFocus, clearable }: {
  value: string;
  onChange: (id: string) => void;
  options: Array<{ id: number | string; label: string }>;
  placeholder?: string;
  autoFocus?: boolean;
  clearable?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');

  const selected = options.find(o => String(o.id) === value);
  const displayValue = open ? query : (selected?.label ?? '');

  const filtered = useMemo(() => {
    if (!query) return options;
    const q = query.toLowerCase();
    return options.filter(o => o.label.toLowerCase().includes(q));
  }, [options, query]);

  function handleFocus() {
    setOpen(true);
    setQuery('');
  }

  function handleBlur() {
    setTimeout(() => setOpen(false), 120);
  }

  function handleSelect(id: string) {
    onChange(id);
    setQuery('');
    setOpen(false);
  }

  return (
    <div style={{ position: 'relative' }}>
      <input
        style={clearable && value !== '' ? { ...inputStyle, paddingRight: 34 } : inputStyle}
        value={displayValue}
        onChange={e => { setQuery(e.target.value); setOpen(true); }}
        onFocus={handleFocus}
        onBlur={handleBlur}
        autoFocus={autoFocus}
        placeholder={placeholder}
        autoComplete="off"
      />
      {clearable && value !== '' && (
        <button
          type="button"
          aria-label="Clear selection"
          // mouse-down, not click: the input's blur would otherwise close the list and swallow the click
          onMouseDown={e => { e.preventDefault(); handleSelect(''); }}
          style={{
            position: 'absolute', top: '50%', right: 8, transform: 'translateY(-50%)',
            display: 'flex', alignItems: 'center', justifyContent: 'center',
            width: 22, height: 22, padding: 0, border: 'none', borderRadius: 4,
            background: 'transparent', color: 'var(--txt-mut)', cursor: 'pointer',
          }}
        >
          <X size={14} aria-hidden="true" />
        </button>
      )}
      {open && (
        <div style={{
          position: 'absolute', top: '100%', left: 0, right: 0, zIndex: 1000,
          background: 'var(--panel)', border: '1px solid var(--line2)',
          borderRadius: 6, marginTop: 2, maxHeight: 200, overflowY: 'auto',
          boxShadow: '0 4px 16px rgba(0,0,0,0.18)',
        }}>
          {filtered.length > 0 ? filtered.map(o => (
            <div
              key={o.id}
              onMouseDown={e => { e.preventDefault(); handleSelect(String(o.id)); }}
              style={{
                padding: '8px 12px', fontSize: 13, cursor: 'pointer',
                color: String(o.id) === value ? 'var(--brand)' : 'var(--txt)',
                background: String(o.id) === value
                  ? 'color-mix(in srgb, var(--brand) 10%, transparent)'
                  : 'transparent',
              }}
              onMouseEnter={e => { e.currentTarget.style.background = 'var(--raised)'; }}
              onMouseLeave={e => {
                e.currentTarget.style.background = String(o.id) === value
                  ? 'color-mix(in srgb, var(--brand) 10%, transparent)'
                  : 'transparent';
              }}
            >
              {o.label}
            </div>
          )) : (
            <div style={{ padding: '8px 12px', fontSize: 13, color: 'var(--txt-dim)' }}>
              No matches
            </div>
          )}
        </div>
      )}
    </div>
  );
}

/** Multi-employee version of SearchableSelect — the New Allocation form's "add several employees
 *  to one project in one go" picker. Already-selected employees drop out of the search results
 *  (picking them again would just be a no-op) and render as removable chips INSIDE the same
 *  text-box as the search input (tag-input style, like an email "To:" field) rather than in a
 *  separate block below it — the field itself is the one place that shows who's picked. */
function SearchableMultiSelect({ selectedIds, onAdd, onRemove, options, placeholder, disabled }: {
  selectedIds: number[];
  onAdd: (id: number) => void;
  onRemove: (id: number) => void;
  options: Array<{ id: number; label: string }>;
  placeholder?: string;
  disabled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const inputRef = useRef<HTMLInputElement>(null);
  const boxRef = useRef<HTMLDivElement>(null);
  // The dropdown is portaled to document.body (see below) — this field sits inside the New
  // Allocation modal's scrollable, overflow-clipped body, so an absolutely-positioned dropdown
  // nested in that DOM subtree gets cut off by the ancestor's `overflow`, which is what made the
  // options list appear to render "behind" the fields below it. Escaping to body and tracking the
  // box's own screen position (fixed, recomputed on scroll/resize) sidesteps that entirely.
  const [menuRect, setMenuRect] = useState<{ top: number; left: number; width: number } | null>(null);

  useEffect(() => {
    if (!open) return;
    function updateRect() {
      const r = boxRef.current?.getBoundingClientRect();
      if (r) setMenuRect({ top: r.bottom + 4, left: r.left, width: r.width });
    }
    updateRect();
    window.addEventListener('scroll', updateRect, true);
    window.addEventListener('resize', updateRect);
    return () => {
      window.removeEventListener('scroll', updateRect, true);
      window.removeEventListener('resize', updateRect);
    };
  }, [open]);

  const selected = useMemo(
    () => selectedIds
      .map(id => options.find(o => o.id === id))
      .filter((o): o is { id: number; label: string } => o != null),
    [selectedIds, options],
  );

  const available = useMemo(
    () => options.filter(o => !selectedIds.includes(o.id)),
    [options, selectedIds],
  );

  const filtered = useMemo(() => {
    if (!query) return available;
    const q = query.toLowerCase();
    return available.filter(o => o.label.toLowerCase().includes(q));
  }, [available, query]);

  function handleBlur() {
    setTimeout(() => setOpen(false), 120);
  }

  function handleSelect(id: number) {
    onAdd(id);
    setQuery('');
    // Left open on purpose — adding several employees in a row shouldn't need re-clicking
    // the input after every pick.
  }

  function handleKeyDown(e: React.KeyboardEvent<HTMLInputElement>) {
    // Backspace on an empty query removes the most recently added chip — the same shorthand
    // email "To:" fields use, so undoing an accidental click doesn't require reaching for the ×.
    if (e.key === 'Backspace' && query === '' && selected.length > 0) {
      onRemove(selected[selected.length - 1].id);
    }
  }

  return (
    <div style={{ position: 'relative' }}>
      <div
        ref={boxRef}
        onMouseDown={e => {
          // Clicking anywhere in the box (padding, around a chip) should focus the text input,
          // not just a direct hit on it — otherwise most of the field does nothing when clicked.
          if (e.target === inputRef.current) return;
          e.preventDefault();
          inputRef.current?.focus();
        }}
        style={{
          ...inputStyle,
          height: 'auto',
          minHeight: 38,
          display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 6,
          cursor: disabled ? 'not-allowed' : 'text',
          opacity: disabled ? 0.6 : 1,
        }}
      >
        {selected.map(o => (
          <span
            key={o.id}
            style={{
              display: 'inline-flex', alignItems: 'center', gap: 5,
              padding: '3px 5px 3px 9px', borderRadius: 13,
              background: 'var(--raised)', border: '1px solid var(--line2)',
              fontSize: 12.5, color: 'var(--txt)', whiteSpace: 'nowrap',
            }}
          >
            {o.label}
            <button
              type="button"
              onClick={() => onRemove(o.id)}
              aria-label={`Remove ${o.label}`}
              disabled={disabled}
              style={{
                display: 'flex', alignItems: 'center', justifyContent: 'center',
                width: 15, height: 15, borderRadius: '50%', border: 'none',
                background: 'transparent', color: 'var(--txt-dim)',
                cursor: disabled ? 'not-allowed' : 'pointer', padding: 0, flexShrink: 0,
              }}
            >
              <X size={11} aria-hidden="true" />
            </button>
          </span>
        ))}
        <input
          ref={inputRef}
          style={{
            flex: '1 0 80px', minWidth: 80, border: 'none', outline: 'none',
            background: 'transparent', color: 'var(--txt)', fontSize: 13,
            fontFamily: 'inherit', padding: 0,
          }}
          value={query}
          onChange={e => { setQuery(e.target.value); setOpen(true); }}
          onFocus={() => setOpen(true)}
          onBlur={handleBlur}
          onKeyDown={handleKeyDown}
          placeholder={selected.length === 0 ? placeholder : undefined}
          autoComplete="off"
          disabled={disabled}
        />
      </div>
      {open && !disabled && menuRect && createPortal(
        <div style={{
          position: 'fixed', top: menuRect.top, left: menuRect.left, width: menuRect.width,
          zIndex: 2000,
          background: 'var(--panel)', border: '1px solid var(--line2)',
          borderRadius: 6, maxHeight: 200, overflowY: 'auto',
          boxShadow: '0 4px 16px rgba(0,0,0,0.18)',
        }}>
          {filtered.length > 0 ? filtered.map(o => (
            <div
              key={o.id}
              onMouseDown={e => { e.preventDefault(); handleSelect(o.id); }}
              style={{ padding: '8px 12px', fontSize: 13, cursor: 'pointer', color: 'var(--txt)' }}
              onMouseEnter={e => { e.currentTarget.style.background = 'var(--raised)'; }}
              onMouseLeave={e => { e.currentTarget.style.background = 'transparent'; }}
            >
              {o.label}
            </div>
          )) : (
            <div style={{ padding: '8px 12px', fontSize: 13, color: 'var(--txt-dim)' }}>
              {available.length === 0 ? 'All employees added' : 'No matches'}
            </div>
          )}
        </div>,
        document.body,
      )}
    </div>
  );
}

function ProjectModal({ open, onClose, editing }: {
  open: boolean; onClose: () => void; editing: ProjectFullDto | null;
}) {
  const { showToast } = useToast();
  const createMutation = useCreateProject();
  const updateMutation = useUpdateProject();
  const { data: leads } = useAssignableLeads();
  const { data: projectManagers } = useAssignableProjectManagers();
  const { data: projectTypes } = useQuery({
    queryKey: ['org', 'project-types'],
    queryFn: listProjectTypes,
  });
  const [form, setForm] = useState<ProjectFormState>(EMPTY_PROJECT_FORM);
  const [error, setError] = useState<string | null>(null);
  // Set only while Start Date/End Date's typed text is not (yet) a valid, complete DD-MM-YYYY
  // date — see StrictDateInput. A field left in this state never updates form.startDate/endDate.
  const [startDateInvalid, setStartDateInvalid] = useState(false);
  const [endDateInvalid, setEndDateInvalid] = useState(false);
  // Per-field messages stay hidden until the first submit, so an untouched form isn't covered in
  // red before the user has done anything. After that they update live as fields are filled in.
  const [showErrors, setShowErrors] = useState(false);

  useEffect(() => {
    if (!open) return;
    setForm(editing ? {
      code: editing.code,
      name: editing.name,
      client: editing.client ?? '',
      projectTypeId: editing.projectTypeId != null ? String(editing.projectTypeId) : '',
      status: editing.status,
      startDate: editing.startDate ?? '',
      endDate: editing.endDate ?? '',
      leadId: editing.leadId != null ? String(editing.leadId) : '',
      pmId: editing.pmId != null ? String(editing.pmId) : '',
    } : EMPTY_PROJECT_FORM);
    setStartDateInvalid(false);
    setEndDateInvalid(false);
    setShowErrors(false);
  }, [open, editing]);

  const isPending = createMutation.isPending || updateMutation.isPending;

  // Several seeded projects are owned by a SUPERADMIN, who is not an eligible TL. Offer the current
  // holder as an extra option so editing an unrelated field can't silently reassign the project —
  // the server likewise accepts the unchanged holder.
  const leadOptions = leads ?? [];
  const currentLeadMissing = editing?.leadId != null
    && !leadOptions.some(l => l.id === editing.leadId);

  // Same grandfathering for the overseeing PM: a deactivated PM stays selectable on projects they
  // already hold, so an unrelated edit can't silently move oversight.
  const managerOptions = projectManagers ?? [];
  const currentManagerMissing = editing?.pmId != null
    && !managerOptions.some(m => m.id === editing.pmId);

  // Project types come from the Organization Master; a project already on a deactivated one keeps
  // it (option rendered below), matching the server's grandfathering.
  const activeProjectTypes = (projectTypes ?? []).filter(t => t.active);
  const currentProjectTypeMissing = editing?.projectTypeId != null
    && !activeProjectTypes.some(t => t.id === editing.projectTypeId);

  // Whether a client is required is a property of the chosen type, not a hardcoded "CLIENT" — so a
  // Super Admin adding a client-bearing type gets the Client Name field with no code change.
  const selectedProjectType = (projectTypes ?? []).find(t => String(t.id) === form.projectTypeId);
  const showClient = selectedProjectType?.requiresClient === true;
  // End must be strictly after start — a project cannot begin and end on the same day.
  const badDateOrder = form.endDate !== '' && form.endDate <= form.startDate;
  const dateFormatInvalid = startDateInvalid || endDateInvalid;
  // A completed project has to record when it finished. Status only appears when editing.
  const endDateRequired = editing != null && form.status === 'COMPLETED';

  // One message per mandatory field, derived from the current form so they clear as soon as the
  // field is filled. Also the single source of truth for whether the form can be submitted.
  const fieldErrors: Partial<Record<keyof ProjectFormState, string>> = {};
  if (form.code.trim() === '')       fieldErrors.code = 'Code is required.';
  if (form.name.trim() === '')       fieldErrors.name = 'Name is required.';
  if (form.projectTypeId === '')     fieldErrors.projectTypeId = 'Select a project type.';
  if (showClient && form.client.trim() === '') fieldErrors.client = 'Client name is required for this project type.';
  if (form.leadId === '')            fieldErrors.leadId = 'Select a team lead.';
  if (form.pmId === '')              fieldErrors.pmId = 'Select a project manager.';
  if (form.startDate === '')         fieldErrors.startDate = 'Start date is required.';
  if (badDateOrder)                  fieldErrors.endDate = 'End Date must be after Start Date.';
  else if (endDateRequired && form.endDate === '') fieldErrors.endDate = 'Required when status is Completed.';

  // Preserve strict date validation from Branch08-17.
  if (dateFormatInvalid) {
    fieldErrors.startDate = 'Enter a valid date in DD-MM-YYYY format.';
  }

  const canSubmit = Object.keys(fieldErrors).length === 0;

  // Shown only after a submit attempt, except the date-order clash, which contradicts a value the
  // user can already see and so is worth flagging the moment it happens.
  const errorFor = (field: keyof ProjectFormState) =>
    (showErrors || (field === 'endDate' && badDateOrder)) ? fieldErrors[field] : undefined;

  function handleClose() {
    setForm(EMPTY_PROJECT_FORM);
    setError(null);
    setStartDateInvalid(false);
    setEndDateInvalid(false);
    setShowErrors(false);
    onClose();
  }

  // Switching to a type that doesn't require a client clears the name, so a value hidden from the
  // form is never submitted (the server nulls it too).
  function handleProjectTypeChange(value: string) {
    const nextType = (projectTypes ?? []).find(t => String(t.id) === value);
    setForm(f => ({
      ...f,
      projectTypeId: value,
      client: nextType?.requiresClient ? f.client : '',
    }));
  }

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!canSubmit) {
      // Reveal the messages rather than failing silently — the button used to be disabled, so a
      // click on an incomplete form gave no feedback at all about what was missing.
      setShowErrors(true);
      return;
    }
    setError(null);
    try {
      if (editing) {
        await updateMutation.mutateAsync({
          id: editing.id,
          data: {
            code: form.code.trim(),
            name: form.name.trim(),
            // Server also nulls this for a type without requiresClient; sent as null so the two agree.
            client: showClient ? form.client.trim() : null,
            projectTypeId: Number(form.projectTypeId),
            status: form.status,
            startDate: form.startDate,
            endDate: form.endDate || null,
            leadId: Number(form.leadId),
            pmId: Number(form.pmId),
          },
        });
        showToast('success', 'Project updated');
      } else {
        await createMutation.mutateAsync({
          code: form.code.trim(),
          name: form.name.trim(),
          client: showClient ? form.client.trim() : null,
          projectTypeId: Number(form.projectTypeId),
          startDate: form.startDate,
          endDate: form.endDate || null,
          leadId: Number(form.leadId),
          pmId: Number(form.pmId),
        });
        showToast('success', 'Project created');
      }
      handleClose();
    } catch (err) {
      setError(extractApiError(err, editing ? 'Failed to update project' : 'Failed to create project'));
    }
  }

  return (
    <Modal open={open} title={editing ? 'Edit Project' : 'New Project'} onClose={handleClose} width={480}>
      <form onSubmit={handleSubmit} noValidate>
        {error && <ErrorBanner message={error} />}
        {/* Summary of what is blocking the save. The per-field messages below say exactly what to
            fix; this makes the rejected submit obvious without hunting down the form. */}
        {showErrors && !canSubmit && (
          <div role="alert" style={{
            display: 'flex', alignItems: 'flex-start', gap: 8,
            padding: '9px 12px', borderRadius: 7, marginBottom: 14,
            background: 'color-mix(in srgb, var(--risk) 12%, transparent)',
            border: '1px solid color-mix(in srgb, var(--risk) 30%, transparent)',
            fontSize: 12, color: 'var(--risk)', fontWeight: 600,
          }}>
            <AlertTriangle size={14} style={{ flexShrink: 0, marginTop: 1 }} aria-hidden="true" />
            {Object.keys(fieldErrors).length === 1
              ? 'Please fill in the required field below.'
              : `Please fill in the ${Object.keys(fieldErrors).length} required fields below.`}
          </div>
        )}
        <div className="nf-r-stack-sm" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 14 }}>
          {/* Editable on both create and edit; the server keeps it unique across projects. */}
          <div>
            <label style={labelStyle}>Code *</label>
            <input style={inputStyle} value={form.code} autoFocus
              onChange={e => setForm(f => ({ ...f, code: e.target.value.toUpperCase() }))} />
            <FieldError msg={errorFor('code')} />
          </div>
          <div>
            <label style={labelStyle}>Name *</label>
            <input style={inputStyle} value={form.name}
              onChange={e => setForm(f => ({ ...f, name: e.target.value }))} />
            <FieldError msg={errorFor('name')} />
          </div>
        </div>
        {/* Project Type leads, because whether Client Name is shown depends on it. */}
        <div style={{ display: 'grid', gridTemplateColumns: showClient ? '1fr 1fr' : '1fr', gap: 14, marginBottom: 14 }}>
          <div>
            {/* Maintained by a Super Admin in Organization Masters → Project Types. */}
            <label style={labelStyle}>Project Type *</label>
            <select style={inputStyle} value={form.projectTypeId}
              onChange={e => handleProjectTypeChange(e.target.value)}>
              <option value="">Select Project Type…</option>
              {/* Inactive types are hidden, but keep this project's own so editing can't clear it. */}
              {currentProjectTypeMissing && (
                <option value={String(editing!.projectTypeId)}>{editing!.projectType} (inactive)</option>
              )}
              {activeProjectTypes.map(t => (
                <option key={t.id} value={t.id}>{t.name}</option>
              ))}
            </select>
            <FieldError msg={errorFor('projectTypeId')} />
          </div>
          {showClient && (
            <div>
              <label style={labelStyle}>Client Name *</label>
              <input style={inputStyle} value={form.client} placeholder="e.g. Meridian Bank"
                onChange={e => setForm(f => ({ ...f, client: e.target.value }))} />
              <FieldError msg={errorFor('client')} />
            </div>
          )}
        </div>
        {editing && (
          <div style={{ display: 'grid', gridTemplateColumns: '1fr', gap: 14, marginBottom: 14 }}>
            <div>
              <label style={labelStyle}>Status</label>
              <select style={inputStyle} value={form.status}
                onChange={e => setForm(f => ({ ...f, status: e.target.value as ProjectFullDto['status'] }))}>
                <option value="ACTIVE">Active</option>
                <option value="ON_HOLD">On Hold</option>
                <option value="COMPLETED">Completed</option>
                <option value="INACTIVE">Inactive</option>
              </select>
            </div>
          </div>
        )}

        {/* Two distinct roles: the Team Lead decides this project's EOD entries, while the Project
            Manager oversees it — that is what puts the project in their Approvals queue, Project
            Dashboard and reports. Both are required. */}
        <div className="nf-r-stack-sm" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 14 }}>
          <div>
            <label style={labelStyle}>Team Lead *</label>
            <SearchableSelect
              value={form.leadId}
              onChange={id => setForm(f => ({ ...f, leadId: id }))}
              options={[
                ...(currentLeadMissing ? [{ id: editing!.leadId!, label: `${editing!.leadName} (current)` }] : []),
                ...leadOptions.map(l => ({ id: l.id, label: `${l.fullName} (${l.employeeCode})` })),
              ]}
              placeholder="Select Team Lead…"
            />
            <FieldError msg={errorFor('leadId')} />
          </div>
          <div>
            <label style={labelStyle}>Project Manager *</label>
            <SearchableSelect
              value={form.pmId}
              onChange={id => setForm(f => ({ ...f, pmId: id }))}
              options={[
                ...(currentManagerMissing ? [{ id: editing!.pmId!, label: `${editing!.pmName} (current)` }] : []),
                ...managerOptions.map(m => ({ id: m.id, label: `${m.fullName} (${m.employeeCode})` })),
              ]}
              placeholder="Select Project Manager…"
            />
            <FieldError msg={errorFor('pmId')} />
          </div>
        </div>
        <div className="nf-r-stack-sm" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 20 }}>
          <div>
            <label style={labelStyle}>Start Date *</label>
            <StrictDateInput
              ariaLabel="Start Date"
              value={form.startDate}
              onChange={iso => setForm(f => ({ ...f, startDate: iso }))}
              onInvalidChange={setStartDateInvalid}
            />
            <FieldError msg={errorFor('startDate')} />
          </div>
          <div>
            {/* Optional in general, but mandatory once the status is Completed. */}
            <label style={labelStyle}>
              End Date{endDateRequired
                ? ' *'
                : <span style={{ fontWeight: 400, color: 'var(--txt-dim)' }}> (Optional)</span>}
            </label>
            <StrictDateInput
              ariaLabel="End Date"
              value={form.endDate}
              min={dayAfterISO(form.startDate)}
              onChange={iso => setForm(f => ({ ...f, endDate: iso }))}
              onInvalidChange={setEndDateInvalid}
            />
            <FieldError msg={errorFor('endDate')} />
            {(badDateOrder || (endDateRequired && form.endDate === '')) && (
              <p style={{ fontSize: 11, margin: '5px 0 0', color: 'var(--risk)' }}>
                {badDateOrder
                  ? 'End Date must be after Start Date.'
                  : 'Required when status is Completed.'}
              </p>
            )}
          </div>
        </div>
        {dateFormatInvalid && (
          <div style={{
            display: 'flex', alignItems: 'center', gap: 6,
            padding: '8px 12px', borderRadius: 6, marginBottom: 12,
            background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.2)',
            fontSize: 12, color: 'var(--risk)',
          }} role="alert">
            <AlertTriangle size={13} aria-hidden />
            Invalid date. Please enter a valid date in DD-MM-YYYY format.
          </div>
        )}
        <div style={{ display: 'flex', gap: 10 }}>
          {/* Deliberately NOT disabled on an incomplete form: a disabled button swallows the click
              and explains nothing. Submitting reveals the per-field messages instead. */}
          <button
            type="submit"
            disabled={isPending}
            style={{
              padding: '9px 20px', background: 'var(--brand)', border: 'none', borderRadius: 7,
              color: '#fff', fontSize: 13, fontWeight: 600,
              cursor: isPending ? 'not-allowed' : 'pointer',
            }}
          >
            {isPending ? 'Saving…' : editing ? 'Save Changes' : 'Create Project'}
          </button>
          <button type="button" onClick={handleClose} style={{
            padding: '9px 16px', background: 'transparent', border: '1px solid var(--line2)',
            borderRadius: 7, color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer',
          }}>
            Cancel
          </button>
        </div>
      </form>
    </Modal>
  );
}

// ── Projects tab ───────────────────────────────────────────────────────────────

// `showPmFilter` adds a client-side "Filter by Project Manager" dropdown — only shown in the
// Super Admin Reportee Views context (see readOnly, which is only ever true there); PM's own
// "Projects & Allocation" page is unaffected, since a PM viewing their own portfolio doesn't
// need to filter it by which PM it belongs to.
function ProjectsTab({ readOnly = false, showPmFilter = false }: { readOnly?: boolean; showPmFilter?: boolean }) {
  const { data, isPending, isError, refetch } = useAllProjects();
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<ProjectFullDto | null>(null);
  // Deep-link from a KPI tile elsewhere (e.g. Project Dashboard's Active/On Hold/Completed
  // tiles) — `?status=` seeds the same filter the on-page dropdown offers.
  const [searchParams] = useSearchParams();
  const [search, setSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState(searchParams.get('status') ?? '');
  const [leadFilter, setLeadFilter] = useState('');
  const [pmFilter, setPmFilter] = useState('');

  // Only the free-text box is debounced; the selects apply immediately.
  const debouncedSearch = useDebouncedValue(search, 300);

  const filtered = useMemo(() => {
    const term = debouncedSearch.trim().toLowerCase();
    return (data ?? []).filter(p =>
      (term === '' || p.name.toLowerCase().includes(term))
      && (statusFilter === '' || p.status === statusFilter)
      && (leadFilter === '' || String(p.leadId) === leadFilter)
      && (pmFilter === '' || String(p.pmId) === pmFilter),
    );
  }, [data, debouncedSearch, statusFilter, leadFilter, pmFilter]);

  // ── Pagination — 12 rows per page (see the shared Pagination component) ──────
  const PROJECTS_PAGE_SIZE = 12;
  const [page, setPage] = useState(1);
  // Jump back to page 1 whenever the filtered set changes shape — adjusted during render
  // (React's own pattern for this) rather than in an effect, so it takes effect in the same
  // pass instead of causing an extra render.
  const filterKey = `${debouncedSearch}|${statusFilter}|${leadFilter}|${pmFilter}`;
  const [prevFilterKey, setPrevFilterKey] = useState(filterKey);
  if (filterKey !== prevFilterKey) {
    setPrevFilterKey(filterKey);
    setPage(1);
  }
  const totalPages = Math.max(1, Math.ceil(filtered.length / PROJECTS_PAGE_SIZE));
  const paged = useMemo(
    () => filtered.slice((page - 1) * PROJECTS_PAGE_SIZE, page * PROJECTS_PAGE_SIZE),
    [filtered, page],
  );

  // Project Manager options, same derivation as leadOptions below but keyed off pmId.
  const pmOptions = useMemo(() => {
    const byId = new Map<number, string>();
    for (const p of data ?? []) {
      if (p.pmId != null) byId.set(p.pmId, p.pmName ?? `#${p.pmId}`);
    }
    return [...byId.entries()]
      .map(([id, name]) => ({ id, name }))
      .sort((a, b) => a.name.localeCompare(b.name));
  }, [data]);

  // Team Lead options come from the leads actually holding a project, not the full assignable
  // list — filtering by someone with no projects would only ever yield an empty table.
  const leadOptions = useMemo(() => {
    const byId = new Map<number, string>();
    for (const p of data ?? []) {
      if (p.leadId != null) byId.set(p.leadId, p.leadName ?? `#${p.leadId}`);
    }
    return [...byId.entries()]
      .map(([id, name]) => ({ id, name }))
      .sort((a, b) => a.name.localeCompare(b.name));
  }, [data]);

  // Drives the empty-state wording, so it tracks the debounced term the list was actually filtered by.
  const filtersActive = debouncedSearch.trim() !== '' || statusFilter !== '' || leadFilter !== '' || pmFilter !== '';

  function openCreate() { setEditing(null); setModalOpen(true); }
  function openEdit(p: ProjectFullDto) { setEditing(p); setModalOpen(true); }

  // Status options come from STATUS_CFG — the same map StatusBadge reads, so the labels and
  // colours stay in one place rather than being restated here.
  const projectFilters = (
    <FilterGrid count={showPmFilter ? 4 : 3}>
      <FilterSearch value={search} onChange={setSearch} label="project by name" placeholder="Search project" />
      <FilterSelect value={statusFilter} onChange={setStatusFilter} onClear={() => setStatusFilter('')}
        label="status" placeholder="Filter by status">
        {Object.entries(STATUS_CFG).map(([value, cfg]) => (
          <option key={value} value={value}>{cfg.label}</option>
        ))}
      </FilterSelect>
      <FilterSelect value={leadFilter} onChange={setLeadFilter} onClear={() => setLeadFilter('')}
        label="Team Lead" placeholder="Filter by Team Lead">
        {leadOptions.map(l => (
          <option key={l.id} value={String(l.id)}>{l.name}</option>
        ))}
      </FilterSelect>
      {showPmFilter && (
        <FilterSelect value={pmFilter} onChange={setPmFilter} onClear={() => setPmFilter('')}
          label="Project Manager" placeholder="Filter by Project Manager">
          {pmOptions.map(p => (
            <option key={p.id} value={String(p.id)}>{p.name}</option>
          ))}
        </FilterSelect>
      )}
    </FilterGrid>
  );

  return (
    <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, overflow: 'hidden' }}>
      <Toolbar count={data ? filtered.length : undefined} noun="project"
        onAdd={openCreate} addLabel="New Project" filters={projectFilters} hideAdd={readOnly} />

      {isPending && (
        <GlobalLoader fullScreen={false} compact label="Loading projects..." />
      )}

      {isError && (
        <div style={{ padding: '40px 20px', textAlign: 'center' }}>
          <div style={{ fontSize: 13, color: 'var(--risk)', marginBottom: 12 }}>Failed to load projects.</div>
          <button onClick={() => refetch()} style={{
            display: 'inline-flex', alignItems: 'center', gap: 6, padding: '8px 14px',
            background: 'var(--raised2)', border: '1px solid var(--line2)', borderRadius: 6,
            color: 'var(--txt)', fontSize: 12, cursor: 'pointer',
          }}>
            <RefreshCw size={13} aria-hidden="true" /> Retry
          </button>
        </div>
      )}

      {data && (
        <div className="nf-r-scroll">
        {/* minWidth stays under the 1074px desktop content width (1366 − 236
            sidebar − 56 gutter) so this never scrolls on an approved desktop
            size; below that the 9 columns swipe sideways instead of
            squeezing. */}
        <table className="nf-r-scroll-inner" style={{ width: '100%', borderCollapse: 'collapse', '--nf-r-min': '980px' } as React.CSSProperties}>
          <thead>
            <tr>
              <th style={thStyle}>Code</th>
              <th style={thStyle}>Project Name</th>
              <th style={thStyle}>Project Type</th>
              <th style={thStyle}>Client</th>
              <th style={{ ...thStyle, minWidth: 196 }}>Timeline</th>
              <th style={thStyle}>Team Lead</th>
              <th style={{ ...thStyle, textAlign: 'center' }}>Headcount</th>
              <th style={thStyle}>Status</th>
              {!readOnly && <th style={{ ...thStyle, textAlign: 'right' }}>Actions</th>}
            </tr>
          </thead>
          <tbody>
            {filtered.length === 0 ? (
              <tr>
                <td colSpan={readOnly ? 8 : 9} style={{ padding: '40px 20px', textAlign: 'center', fontSize: 13, color: 'var(--txt-dim)' }}>
                  {filtersActive
                    ? 'No projects match your search or filter.'
                    : 'No projects yet. Create one above.'}
                </td>
              </tr>
            ) : (
              paged.map(p => (
                <tr key={p.id}>
                  <td style={{ ...tdStyle, color: 'var(--txt-mut)' }}>{p.code}</td>
                  <td style={{ ...tdStyle, fontWeight: 500 }}>{p.name}</td>
                  {/* Master-managed (Organization Masters → Project Types); the DTO sends its name. */}
                  <td style={tdStyle}>{p.projectType ?? '-'}</td>
                  {/* A type without requiresClient has no client by design — the server forces it null. */}
                  <td style={tdStyle}>{p.client ?? '-'}</td>
                  {/* Derived, never stored: a recorded end date always wins; with none, the status supplies the
                      word (labels from STATUS_CFG, so "Active" / "On Hold"). A muted "-" when there is no
                      start date. Short local-date format via formatDateShort (yyyy-MM-dd parsed as local). */}
                  <td style={{ ...tdStyle, whiteSpace: 'nowrap', fontSize: 12 }}>
                    {p.startDate ? (
                      <>
                        {formatDateShort(p.startDate)}
                        <span aria-hidden="true" style={{ color: 'var(--txt-dim)', margin: '0 6px' }}>–</span>
                        {p.endDate ? formatDateShort(p.endDate) : <span style={{ color: 'var(--txt-mut)' }}>{STATUS_CFG[p.status]?.label ?? p.status}</span>}
                      </>
                    ) : (
                      <span style={{ color: 'var(--txt-mut)' }}>-</span>
                    )}
                  </td>
                  <td style={tdStyle}>{p.leadName ?? '-'}</td>
                  <td style={{ ...tdStyle, textAlign: 'center', fontVariantNumeric: 'tabular-nums' }}>{p.allocatedHeadcount}</td>
                  <td style={tdStyle}><StatusBadge status={p.status} /></td>
                  {!readOnly && (
                    <td style={{ ...tdStyle, textAlign: 'right' }}>
                      <IconButton icon={<Pencil size={13} aria-hidden="true" />} label="Edit" onClick={() => openEdit(p)} />
                    </td>
                  )}
                </tr>
              ))
            )}
          </tbody>
        </table>
        </div>
      )}

      {filtered.length > 0 && (
        <Pagination
          page={page} totalPages={totalPages} totalItems={filtered.length} pageSize={PROJECTS_PAGE_SIZE}
          onPageChange={setPage} itemLabel="projects"
        />
      )}

      <ProjectModal open={modalOpen} onClose={() => setModalOpen(false)} editing={editing} />
    </div>
  );
}

// ── Allocation create modal ────────────────────────────────────────────────────

function AllocationModal({ open, onClose, projects }: {
  open: boolean; onClose: () => void; projects: ProjectFullDto[];
}) {
  const { showToast } = useToast();
  const { data: employees } = useAssignableEmployees();
  // Unfiltered on purpose: this form can pick any ACTIVE project, while the tab's own list is
  // narrowed server-side by its project filter — reusing that would miss clashes on other projects.
  // With no filter set it is the same cached query, so it costs no extra request.
  const { data: allAllocations } = useAllocations();
  const createMutation = useCreateAllocation();
  const [projectId, setProjectId] = useState('');
  const [employeeIds, setEmployeeIds] = useState<number[]>([]);
  const [effectiveFrom, setEffectiveFrom] = useState(todayISO);
  const [effectiveTo, setEffectiveTo] = useState('');
  const [allocationPct, setAllocationPct] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [effectiveFromInvalid, setEffectiveFromInvalid] = useState(false);
  const [effectiveToInvalid, setEffectiveToInvalid] = useState(false);

  const badDateOrder = effectiveTo !== '' && effectiveTo < effectiveFrom;
  const dateFormatInvalid = effectiveFromInvalid || effectiveToInvalid;
  const pctNum = allocationPct === '' ? null : Number(allocationPct);
  const badPct = pctNum !== null && !isValidAllocationPct(pctNum);

  // Only ACTIVE projects are allocatable — you cannot staff someone onto work that is
  // completed, on hold, or inactive. It would also be invisible to them: the EOD Project
  // dropdown filters to ACTIVE, so such an allocation could never be booked against.
  const activeProjects = useMemo(
    () => projects.filter(p => p.status === 'ACTIVE'),
    [projects],
  );

  const selectedProject = useMemo(
    () => projects.find(p => p.id === Number(projectId)) ?? null,
    [projects, projectId],
  );

  // Mirrors AllocationService.requireNotBeforeProjectStart — an employee cannot be allocated before
  // the project they're being staffed onto officially starts.
  const projectStartDate = selectedProject?.startDate || undefined;
  const badEffectiveFromBeforeStart =
    effectiveFrom !== '' && projectStartDate != null && effectiveFrom < projectStartDate;

  // Mirrors AllocationService.requireNotBeforeJoiningDate (SYNC-756): the selected employees whose joining date is after the start typed.
  const beforeJoining = effectiveFrom === '' ? [] : employeeIds
    .map(id => (employees ?? []).find(e => e.id === id))
    .filter((e): e is NonNullable<typeof e> => e != null && !!e.joiningDate && effectiveFrom < e.joiningDate);

  // Re-picking a project can invalidate a date already typed for the previous one — clear it
  // rather than silently letting a now-invalid value sit in a disabled submit button.
  useEffect(() => {
    if (projectStartDate != null && effectiveFrom !== '' && effectiveFrom < projectStartDate) {
      setEffectiveFrom('');
    }
    // Only re-check when the project (and so its start date) changes, not on every keystroke.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [projectStartDate]);

  // Tells the PM — per selected employee — whether they're already on this project for an
  // overlapping window, and what their total allocation would come to. The server repeats both
  // checks and is the authority; this only saves a round trip for the common case.
  const employeeChecks = useMemo(() => {
    if (!projectId || !effectiveFrom || badDateOrder || pctNum === null) return [];
    return employeeIds.map(id => {
      const name = (employees ?? []).find(e => e.id === id)?.fullName ?? `Employee #${id}`;
      const clash = (allAllocations ?? []).find(a =>
        a.employeeId === id
        && a.projectId === Number(projectId)
        && windowsOverlap(a.effectiveFrom, a.effectiveTo, effectiveFrom, effectiveTo || null)) ?? null;
      const currentTotal = overlappingAllocationTotal(allAllocations ?? [], id, effectiveFrom, effectiveTo || null);
      const wouldExceed = currentTotal + pctNum > 100;
      return { employeeId: id, name, clash, currentTotal, wouldExceed };
    });
  }, [employeeIds, employees, allAllocations, projectId, effectiveFrom, effectiveTo, badDateOrder, pctNum]);

  const hasBlockingIssue = employeeChecks.some(c => c.clash != null || c.wouldExceed);

  const cannotCreate = createMutation.isPending || !projectId || employeeIds.length === 0
    || !effectiveFrom || badDateOrder || dateFormatInvalid || badEffectiveFromBeforeStart || beforeJoining.length > 0
    || pctNum === null || badPct || hasBlockingIssue;

  const employeePlaceholder = selectedProject == null ? 'Select a project first' : 'Search employees…';

  function handleClose() {
    setProjectId('');
    setEmployeeIds([]);
    setEffectiveTo('');
    setAllocationPct('');
    setError(null);
    setEffectiveFromInvalid(false);
    setEffectiveToInvalid(false);
    onClose();
  }

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!projectId || employeeIds.length === 0 || !effectiveFrom || badDateOrder || dateFormatInvalid
      || badEffectiveFromBeforeStart || beforeJoining.length > 0 || pctNum === null || badPct || hasBlockingIssue) return;
    setError(null);
    const succeededIds: number[] = [];
    const failures: string[] = [];
    // Sequential, not Promise.all: each creation changes the next employee's standing capacity
    // (overlappingAllocationTotal), so firing them in parallel would let two requests race against
    // the same stale "current total" and both pass a check that should have failed the second one.
    for (const id of employeeIds) {
      try {
        await createMutation.mutateAsync({
          employeeId: id,
          projectId: Number(projectId),
          effectiveFrom,
          effectiveTo: effectiveTo || null,
          allocationPct: pctNum,
        });
        succeededIds.push(id);
      } catch (err) {
        const name = (employees ?? []).find(e => e.id === id)?.fullName ?? `Employee #${id}`;
        failures.push(`${name}: ${extractApiError(err, 'Failed to create allocation')}`);
      }
    }
    if (failures.length === 0) {
      showToast('success', employeeIds.length === 1 ? 'Allocation created' : `${employeeIds.length} allocations created`);
      handleClose();
    } else {
      // Leave only the failed employees selected so the PM can fix and retry without re-picking
      // everyone who already succeeded.
      if (succeededIds.length > 0) {
        showToast('success', `${succeededIds.length} allocation(s) created`);
        setEmployeeIds(ids => ids.filter(id => !succeededIds.includes(id)));
      }
      setError(failures.join(' '));
    }
  }

  return (
    <Modal open={open} title="New Allocation" onClose={handleClose} width={480}>
      <form onSubmit={handleSubmit} noValidate>
        {error && <ErrorBanner message={error} />}
        <div style={{ marginBottom: 14 }}>
          <label style={labelStyle}>Project *</label>
          {/* Changing the project clears the employee picks: per-employee clash/capacity checks
              below are scoped to this project, so selections kept across a project switch would
              carry stale "already on this project" conclusions from the old one. */}
          <select
            style={inputStyle}
            value={projectId}
            onChange={e => { setProjectId(e.target.value); setEmployeeIds([]); }}
            disabled={activeProjects.length === 0}
          >
            <option value="">{activeProjects.length === 0 ? 'No active projects available' : 'Select project…'}</option>
            {activeProjects.map(p => (
              <option key={p.id} value={p.id}>{p.code}: {p.name}</option>
            ))}
          </select>
          <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 5 }}>
            All active projects are available to allocate.
          </div>
        </div>

        <div style={{ marginBottom: 14 }}>
          <label style={labelStyle}>Employees *</label>
          {/* Multiple employees can be staffed onto this one project in a single attempt — pick as
              many as needed; each gets its own allocation row using the same dates and %. */}
          <SearchableMultiSelect
            selectedIds={employeeIds}
            onAdd={id => setEmployeeIds(ids => [...ids, id])}
            onRemove={id => setEmployeeIds(ids => ids.filter(existing => existing !== id))}
            options={(employees ?? []).map(emp => ({ id: emp.id, label: `${emp.fullName} (${emp.employeeCode})` }))}
            placeholder={employeePlaceholder}
            disabled={selectedProject == null}
          />
        </div>
        <div className="nf-r-stack-sm" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 14 }}>
          <div>
            <label style={labelStyle}>Effective From *</label>
            <StrictDateInput
              ariaLabel="Effective From"
              value={effectiveFrom}
              min={projectStartDate}
              onChange={setEffectiveFrom}
              onInvalidChange={setEffectiveFromInvalid}
            />
            {badEffectiveFromBeforeStart && (
              <p style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                Effective From date cannot be earlier than the project start date
                {' '}({fmtDateDMY(projectStartDate!)}).
              </p>
            )}
            {beforeJoining.map(e => (
              <p key={e.id} role="alert" style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                {e.fullName}: Project allocation start date cannot be earlier than the employee's joining date
                {' '}({fmtDateDMY(e.joiningDate!)}).
              </p>
            ))}
          </div>
          <div>
            {/* Blank means the assignment is open-ended. */}
            <label style={labelStyle}>
              Effective To
              <span style={{ fontWeight: 400, color: 'var(--txt-dim)' }}> (Optional)</span>
            </label>
            <StrictDateInput
              ariaLabel="Effective To"
              value={effectiveTo}
              min={effectiveFrom || undefined}
              onChange={setEffectiveTo}
              onInvalidChange={setEffectiveToInvalid}
            />
            {badDateOrder ? (
              <p style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                Effective To cannot be earlier than Effective From.
              </p>
            ) : effectiveTo === '' && (
              <p style={{ fontSize: 11, color: 'var(--txt-dim)', margin: '5px 0 0' }}>
                No end date means the allocation remains active until it is changed or ended.
              </p>
            )}
          </div>
        </div>
        {dateFormatInvalid && (
          <div style={{
            display: 'flex', alignItems: 'center', gap: 6,
            padding: '8px 12px', borderRadius: 6, marginBottom: 14,
            background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.2)',
            fontSize: 12, color: 'var(--risk)',
          }} role="alert">
            <AlertTriangle size={13} aria-hidden />
            Invalid date. Please enter a valid date in DD-MM-YYYY format.
          </div>
        )}

        <div style={{ marginBottom: 14 }}>
          <label style={labelStyle}>Allocation % *</label>
          <select
            style={{ ...inputStyle, width: 140 }}
            value={allocationPct}
            onChange={e => setAllocationPct(e.target.value)}
          >
            <option value="">Select %…</option>
            {ALLOCATION_PCT_OPTIONS.map(pct => <option key={pct} value={pct}>{pct}%</option>)}
          </select>
          <p style={{ fontSize: 11, color: 'var(--txt-dim)', margin: '5px 0 0' }}>
            Share of the employee's available capacity planned for this project.
          </p>
          {badPct && (
            <p style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
              Allocation must be between 10% and 100% and must be a multiple of 10.
            </p>
          )}
        </div>

        {employeeChecks.length > 0 && (
          <div style={{ marginBottom: 14, display: 'flex', flexDirection: 'column', gap: 6 }}>
            {employeeChecks.map(c => {
              const problem = c.clash != null || c.wouldExceed;
              return (
                <div
                  key={c.employeeId}
                  style={{
                    display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10,
                    padding: '8px 12px', borderRadius: 7, fontSize: 12,
                    background: problem ? 'rgba(228,55,61,.08)' : 'var(--raised)',
                    border: `1px solid ${problem ? 'rgba(228,55,61,.25)' : 'var(--line)'}`,
                  }}
                  role={problem ? 'alert' : undefined}
                >
                  <span style={{ color: 'var(--txt)', fontWeight: 550, flexShrink: 0 }}>{c.name}</span>
                  {c.clash ? (
                    <span style={{ color: 'var(--risk)', textAlign: 'right' }}>{describeClash(c.clash)}</span>
                  ) : c.wouldExceed ? (
                    <span style={{ color: 'var(--risk)', textAlign: 'right' }}>
                      Would total {c.currentTotal + (pctNum ?? 0)}% — only {Math.max(0, 100 - c.currentTotal)}%
                      {' '}capacity remaining for this period.
                    </span>
                  ) : (
                    <span style={{ color: 'var(--txt-dim)' }}>{c.currentTotal}% → {c.currentTotal + (pctNum ?? 0)}%</span>
                  )}
                </div>
              );
            })}
          </div>
        )}
        <div style={{ display: 'flex', gap: 10 }}>
          <button
            type="submit"
            disabled={cannotCreate}
            style={{
              padding: '9px 20px', background: 'var(--brand)', border: 'none', borderRadius: 7,
              color: '#fff', fontSize: 13, fontWeight: 600,
              cursor: cannotCreate ? 'not-allowed' : 'pointer',
              opacity: cannotCreate ? 0.5 : 1,
            }}
          >
            {createMutation.isPending
              ? 'Saving…'
              : employeeIds.length > 1 ? `Create ${employeeIds.length} Allocations` : 'Create Allocation'}
          </button>
          <button type="button" onClick={handleClose} style={{
            padding: '9px 16px', background: 'transparent', border: '1px solid var(--line2)',
            borderRadius: 7, color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer',
          }}>
            Cancel
          </button>
        </div>
      </form>
    </Modal>
  );
}

function EditAllocationModal({ allocation, onClose, projects }: {
  allocation: AllocationDto | null; onClose: () => void; projects: ProjectFullDto[];
}) {
  const { showToast } = useToast();
  const updateMutation = useUpdateAllocation();
  const { data: allAllocations } = useAllocations();
  const [effectiveFrom, setEffectiveFrom] = useState('');
  const [effectiveTo, setEffectiveTo] = useState('');
  const [allocationPct, setAllocationPct] = useState('');
  const [projectId, setProjectId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [effectiveFromInvalid, setEffectiveFromInvalid] = useState(false);
  const [effectiveToInvalid, setEffectiveToInvalid] = useState(false);

  // Re-seed whenever a different row is opened.
  useEffect(() => {
    if (!allocation) return;
    setEffectiveFrom(allocation.effectiveFrom);
    setEffectiveTo(allocation.effectiveTo ?? '');
    setAllocationPct(String(allocation.allocationPct));
    setProjectId(String(allocation.projectId));
    setError(null);
    setEffectiveFromInvalid(false);
    setEffectiveToInvalid(false);
  }, [allocation]);

  // Active projects, plus this row's own project even if it is no longer active, so the field
  // always opens on the current value. (The server still only accepts an ACTIVE project for a change.)
  const projectOptions = useMemo(
    () => projects
      .filter(p => p.status === 'ACTIVE' || p.id === allocation?.projectId)
      .map(p => ({ id: p.id, label: `${p.code}: ${p.name}` })),
    [projects, allocation],
  );
  const selectedProject = useMemo(
    () => projects.find(p => String(p.id) === projectId),
    [projects, projectId],
  );
  const projectChanged = allocation != null && projectId !== '' && Number(projectId) !== allocation.projectId;
  // A project change always edits this same row, so on a running allocation it also re-labels its
  // past dates — worth a heads-up (not a block).
  const changesPastDates = projectChanged && allocation != null && hasStarted(allocation, todayISO());
  const projectMissing = projectId === '';

  const badDateOrder = effectiveTo !== '' && effectiveTo < effectiveFrom;
  const dateFormatInvalid = effectiveFromInvalid || effectiveToInvalid;
  const pctNum = allocationPct === '' ? null : Number(allocationPct);
  const badPct = pctNum !== null && !isValidAllocationPct(pctNum);

  // Mirrors AllocationService.requireNotBeforeProjectStart — checked against the SELECTED project,
  // since a project change is re-validated against the new one.
  const projectStartDate = selectedProject?.startDate || undefined;
  const badEffectiveFromBeforeStart =
    effectiveFrom !== '' && projectStartDate != null && effectiveFrom < projectStartDate;

  // Mirrors AllocationService.requireNotBeforeJoiningDate (SYNC-756). Shown the moment the form opens on a row that already
  // starts before the joining date, not only after Save is pressed.
  const joiningDate = allocation?.employeeJoiningDate || undefined;
  const badEffectiveFromBeforeJoining = effectiveFrom !== '' && joiningDate != null && effectiveFrom < joiningDate;

  // The duplicate guard, for the selected project. Excludes this row, so re-saving its own dates
  // is never a conflict with itself.
  const clash = useMemo(() => {
    if (!allocation || !effectiveFrom || badDateOrder || projectId === '') return null;
    return findAllocationClash(allAllocations ?? [], {
      employeeId: allocation.employeeId, projectId: Number(projectId),
      from: effectiveFrom, to: effectiveTo || null, excludeId: allocation.id,
    });
  }, [allAllocations, allocation, projectId, effectiveFrom, effectiveTo, badDateOrder]);

  // The employee's OTHER allocations overlapping the new window. This row is excluded: it is being
  // replaced (in place) or ended before the new window starts (end-and-create), so it never stacks
  // on top of itself — matching the server's capacity check.
  const otherAllocations = useMemo(() => {
    if (!allocation || !effectiveFrom || badDateOrder) return [];
    return overlappingAllocations(
      allAllocations ?? [], allocation.employeeId, effectiveFrom, effectiveTo || null, allocation.id);
  }, [allAllocations, allocation, effectiveFrom, effectiveTo, badDateOrder]);
  const currentAllocationTotal = useMemo(
    () => otherAllocations.reduce((sum, a) => sum + a.allocationPct, 0),
    [otherAllocations],
  );

  // Mirrors AllocationService.requireWithinCapacity — advisory here (the server enforces it), but
  // blocking submission client-side saves a round trip for the by-far most common case.
  const wouldExceedCapacity = pctNum !== null && currentAllocationTotal + pctNum > 100;

  const cannotSave = !effectiveFrom || badDateOrder || dateFormatInvalid || projectMissing
    || badEffectiveFromBeforeStart || badEffectiveFromBeforeJoining || clash != null
    || pctNum === null || badPct || wouldExceedCapacity;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!allocation || cannotSave || pctNum === null) return;
    setError(null);
    try {
      await updateMutation.mutateAsync({
        id: allocation.id,
        data: {
          effectiveFrom,
          effectiveTo: effectiveTo || null,
          allocationPct: pctNum,
          ...(projectChanged ? { projectId: Number(projectId) } : {}),
        },
      });
      showToast('success', 'Allocation updated');
      onClose();
    } catch (err) {
      setError(extractApiError(err, 'Failed to update allocation'));
    }
  }

  return (
    <Modal open={allocation != null} title="Edit Allocation" onClose={onClose} width={480}>
      {allocation && (
        <form onSubmit={handleSubmit} noValidate>
          {error && <ErrorBanner message={error} />}

          {/* The employee is fixed — reassigning that is a different allocation. */}
          <div style={{
            marginBottom: 14, padding: '10px 14px', borderRadius: 7,
            background: 'var(--raised)', border: '1px solid var(--line)',
          }}>
            <div style={labelStyle}>Employee</div>
            <div style={{ fontSize: 13, color: 'var(--txt)', fontWeight: 500 }}>
              {allocation.employeeName}{' '}
              <span style={{ color: 'var(--txt-dim)', fontSize: 11 }}>
                {allocation.employeeCode}
              </span>
            </div>
          </div>

          <div style={{ marginBottom: 14 }}>
            <label style={labelStyle}>Project *</label>
            <SearchableSelect
              value={projectId}
              onChange={v => { setError(null); setProjectId(v); }}
              options={projectOptions}
              placeholder="Search projects…"
              clearable
            />
            <FieldError msg={projectMissing ? 'Project is required' : undefined} />
            {changesPastDates && (
              <p style={{ fontSize: 11, color: 'var(--warn)', margin: '5px 0 0', lineHeight: 1.5 }}>
                This changes the project for the entire allocation period, including past dates.
              </p>
            )}
          </div>

          <div className="nf-r-stack-sm" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 14 }}>
            <div>
              <label style={labelStyle}>Effective From *</label>
              <StrictDateInput
                ariaLabel="Effective From"
                value={effectiveFrom}
                min={projectStartDate}
                autoFocus
                onChange={v => { setError(null); setEffectiveFrom(v); }}
                onInvalidChange={setEffectiveFromInvalid}
              />
              {badEffectiveFromBeforeStart && (
                <p style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                  Effective From date cannot be earlier than the project start date
                  {' '}({fmtDateDMY(projectStartDate!)}).
                </p>
              )}
              {badEffectiveFromBeforeJoining && (
                <p role="alert" style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                  Project allocation start date cannot be earlier than the employee's joining date
                  {' '}({fmtDateDMY(joiningDate!)}).
                </p>
              )}
            </div>
            <div>
              <label style={labelStyle}>Effective To</label>
              <StrictDateInput
                ariaLabel="Effective To"
                value={effectiveTo}
                min={effectiveFrom || undefined}
                onChange={v => { setError(null); setEffectiveTo(v); }}
                onInvalidChange={setEffectiveToInvalid}
              />
              <p style={{ fontSize: 11, color: badDateOrder ? 'var(--risk)' : 'var(--txt-dim)', margin: '5px 0 0' }}>
                {badDateOrder
                  ? 'Effective To cannot be earlier than Effective From.'
                  : 'Leave blank for an open-ended assignment.'}
              </p>
            </div>
          </div>
          {dateFormatInvalid && (
            <div style={{
              display: 'flex', alignItems: 'center', gap: 6,
              padding: '8px 12px', borderRadius: 6, marginBottom: 14,
              background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.2)',
              fontSize: 12, color: 'var(--risk)',
            }} role="alert">
              <AlertTriangle size={13} aria-hidden />
              Invalid date. Please enter a valid date in DD-MM-YYYY format.
            </div>
          )}

          <div style={{ marginBottom: 14 }}>
            <label style={labelStyle}>Allocation % *</label>
            <select
              style={{ ...inputStyle, width: 140 }}
              value={allocationPct}
              onChange={e => { setError(null); setAllocationPct(e.target.value); }}
            >
              <option value="">Select %…</option>
              {ALLOCATION_PCT_OPTIONS.map(pct => <option key={pct} value={pct}>{pct}%</option>)}
            </select>
            {badPct && (
              <p style={{ fontSize: 11, color: 'var(--risk)', margin: '5px 0 0' }}>
                Allocation must be between 10% and 100% and must be a multiple of 10.
              </p>
            )}
          </div>

          {effectiveFrom && !badDateOrder && (
            <AllocationTotalSummary
              current={currentAllocationTotal}
              incoming={pctNum ?? 0}
              currentItems={otherAllocations.map(a => ({
                key: a.id, label: a.projectName, pct: a.allocationPct,
              }))}
              incomingLabel={selectedProject?.name}
            />
          )}
          {wouldExceedCapacity && (
            <p style={{ fontSize: 11, color: 'var(--risk)', margin: '0 0 14px' }} role="alert">
              Cannot allocate {pctNum}%. This employee has only {Math.max(0, 100 - currentAllocationTotal)}%
              {' '}allocation capacity remaining for this period.
            </p>
          )}

          {clash && (
            <p style={{ fontSize: 11, color: 'var(--risk)', margin: '0 0 14px' }} role="alert">
              {describeClash(clash)}
            </p>
          )}

          <div style={{ display: 'flex', gap: 10 }}>
            <button
              type="submit"
              disabled={updateMutation.isPending || cannotSave}
              style={{
                padding: '9px 20px', background: 'var(--brand)', border: 'none', borderRadius: 7,
                color: '#fff', fontSize: 13, fontWeight: 600,
                cursor: updateMutation.isPending || cannotSave ? 'not-allowed' : 'pointer',
                opacity: cannotSave ? 0.5 : 1,
              }}
            >
              {updateMutation.isPending ? 'Saving…' : 'Save Changes'}
            </button>
            <button type="button" onClick={onClose} style={{
              padding: '9px 16px', background: 'transparent', border: '1px solid var(--line2)',
              borderRadius: 7, color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer',
            }}>
              Cancel
            </button>
          </div>
        </form>
      )}
    </Modal>
  );
}

function DeleteAllocationModal({ allocation, onClose }: { allocation: AllocationDto | null; onClose: () => void }) {
  const { showToast } = useToast();
  const deleteMutation = useDeleteAllocation();
  const [error, setError] = useState<string | null>(null);

  async function handleConfirm() {
    if (!allocation) return;
    setError(null);
    try {
      await deleteMutation.mutateAsync(allocation.id);
      showToast('success', 'Allocation removed');
      onClose();
    } catch (err) {
      setError(extractApiError(err, 'Failed to remove allocation'));
    }
  }

  return (
    <Modal open={allocation != null} title="Remove Allocation" onClose={onClose} width={420}>
      {allocation && (
        <div>
          {error && <ErrorBanner message={error} />}
          <p style={{ fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.7, marginBottom: 20 }}>
            Remove <b style={{ color: 'var(--txt)' }}>{allocation.employeeName}</b> from{' '}
            <b style={{ color: 'var(--txt)' }}>{allocation.projectName}</b>?
          </p>
          <div style={{ display: 'flex', gap: 10 }}>
            <button
              onClick={handleConfirm}
              disabled={deleteMutation.isPending}
              style={{
                padding: '9px 20px', background: 'rgba(228,55,61,.15)', border: '1px solid rgba(228,55,61,.4)',
                borderRadius: 7, color: '#E4373D', fontSize: 13, fontWeight: 600,
                cursor: deleteMutation.isPending ? 'not-allowed' : 'pointer',
              }}
            >
              {deleteMutation.isPending ? 'Removing…' : 'Remove'}
            </button>
            <button onClick={onClose} style={{
              padding: '9px 16px', background: 'transparent', border: '1px solid var(--line2)',
              borderRadius: 7, color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer',
            }}>
              Cancel
            </button>
          </div>
        </div>
      )}
    </Modal>
  );
}

// ── Allocation tab ─────────────────────────────────────────────────────────────

export function AllocationTab({ readOnly = false, teamLeadId }: { readOnly?: boolean; teamLeadId?: number | null }) {
  const { data: projects } = useAllProjects();
  const [projectFilter, setProjectFilter] = useState('');
  const { data, isPending, isError, refetch } = useAllocations(
    projectFilter ? Number(projectFilter) : undefined, teamLeadId);
  const [employeeSearch, setEmployeeSearch] = useState('');
  const [modalOpen, setModalOpen] = useState(false);
  const [toEdit, setToEdit] = useState<AllocationDto | null>(null);
  const [toDelete, setToDelete] = useState<AllocationDto | null>(null);

  // null = the order the API returned. Single-column sort: clicking a different header moves the
  // sort to it rather than layering a second one.
  const [sort, setSort] = useState<{ key: AllocationSortKey; dir: 'asc' | 'desc' } | null>(null);

  function toggleSort(key: AllocationSortKey) {
    setSort(prev => (prev?.key === key
      ? { key, dir: prev.dir === 'asc' ? 'desc' : 'asc' }
      : { key, dir: 'asc' }));
  }

  // The project filter is applied server-side by useAllocations; the employee search narrows the
  // rows it returns and the sort orders what's left, so all three combine.
  const debouncedEmployeeSearch = useDebouncedValue(employeeSearch, 300);
  const filtered = useMemo(() => {
    const term = debouncedEmployeeSearch.trim().toLowerCase();
    const rows = term === ''
      ? (data ?? [])
      : (data ?? []).filter(a =>
          a.employeeName.toLowerCase().includes(term) || a.employeeCode.toLowerCase().includes(term));
    if (sort === null) return rows;
    // Sort on the leading text of each cell, so the visible order matches what's read: the
    // Project column renders "CODE — Name". Copy first — the array belongs to React Query's cache.
    const valueOf = (a: AllocationDto) => (sort.key === 'employee' ? a.employeeName : a.projectCode);
    return [...rows].sort((a, b) => {
      const cmp = valueOf(a).localeCompare(valueOf(b), undefined, { sensitivity: 'base' });
      return sort.dir === 'asc' ? cmp : -cmp;
    });
  }, [data, debouncedEmployeeSearch, sort]);

  // ── Pagination — 12 rows per page (see the shared Pagination component) ──────
  const ALLOCATIONS_PAGE_SIZE = 12;
  const [page, setPage] = useState(1);
  // Jump back to page 1 whenever the filtered/sorted set changes shape — adjusted during render
  // (React's own pattern for this) rather than in an effect, so it takes effect in the same
  // pass instead of causing an extra render.
  const filterKey = `${projectFilter}|${debouncedEmployeeSearch}|${sort?.key ?? ''}|${sort?.dir ?? ''}`;
  const [prevFilterKey, setPrevFilterKey] = useState(filterKey);
  if (filterKey !== prevFilterKey) {
    setPrevFilterKey(filterKey);
    setPage(1);
  }
  const totalPages = Math.max(1, Math.ceil(filtered.length / ALLOCATIONS_PAGE_SIZE));
  const paged = useMemo(
    () => filtered.slice((page - 1) * ALLOCATIONS_PAGE_SIZE, page * ALLOCATIONS_PAGE_SIZE),
    [filtered, page],
  );

  const filtersActive = debouncedEmployeeSearch.trim() !== '';

  return (
    <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, overflow: 'hidden' }}>
      <div style={{
        padding: '10px 20px', borderBottom: '1px solid var(--line)', minHeight: 34,
        display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12,
      }}>
        <span style={{ fontSize: 13, color: 'var(--txt-dim)', whiteSpace: 'nowrap' }}>
          {filtered.length} allocation{filtered.length === 1 ? '' : 's'}
        </span>
        <div style={{ display: 'flex', gap: 8, flexShrink: 0 }}>
          {!readOnly && (
            <button
              onClick={() => setModalOpen(true)}
              style={{
                display: 'inline-flex', alignItems: 'center', gap: 6,
                padding: '7px 14px', background: 'var(--brand)', border: 'none',
                borderRadius: 6, color: '#fff', fontSize: 12, fontWeight: 600, cursor: 'pointer',
              }}
            >
              <Plus size={14} aria-hidden="true" /> New Allocation
            </button>
          )}
        </div>
      </div>
      <FilterGrid count={2}>
        <FilterSearch value={employeeSearch} onChange={setEmployeeSearch}
          label="employee by name or ID" placeholder="Search employee" />
        <FilterSelect value={projectFilter} onChange={setProjectFilter} onClear={() => setProjectFilter('')}
          label="project" placeholder="All projects">
          {projects?.map(p => (
            <option key={p.id} value={p.id}>{p.code}: {p.name}</option>
          ))}
        </FilterSelect>
      </FilterGrid>

      {isPending && (
        <GlobalLoader fullScreen={false} compact label="Loading allocations..." />
      )}

      {isError && (
        <div style={{ padding: '40px 20px', textAlign: 'center' }}>
          <div style={{ fontSize: 13, color: 'var(--risk)', marginBottom: 12 }}>Failed to load allocations.</div>
          <button onClick={() => refetch()} style={{
            display: 'inline-flex', alignItems: 'center', gap: 6, padding: '8px 14px',
            background: 'var(--raised2)', border: '1px solid var(--line2)', borderRadius: 6,
            color: 'var(--txt)', fontSize: 12, cursor: 'pointer',
          }}>
            <RefreshCw size={13} aria-hidden="true" /> Retry
          </button>
        </div>
      )}

      {data && (
        <div className="nf-r-scroll">
        <table className="nf-r-scroll-inner" style={{ width: '100%', borderCollapse: 'collapse', '--nf-r-min': '780px' } as React.CSSProperties}>
          <thead>
            <tr>
              <SortableTh label={readOnly ? 'Employee Name' : 'Employee'} dir={sort?.key === 'employee' ? sort.dir : null}
                onToggle={() => toggleSort('employee')} />
              <SortableTh label="Project" dir={sort?.key === 'project' ? sort.dir : null}
                onToggle={() => toggleSort('project')} />
              <th style={thStyle}>Allocation %</th>
              <th style={thStyle}>Effective From</th>
              <th style={thStyle}>Effective To</th>
              {!readOnly && <th style={{ ...thStyle, textAlign: 'right' }}>Actions</th>}
            </tr>
          </thead>
          <tbody>
            {filtered.length === 0 ? (
              <tr>
                <td colSpan={readOnly ? 5 : 6} style={{ padding: '40px 20px', textAlign: 'center', fontSize: 13, color: 'var(--txt-dim)' }}>
                  {filtersActive
                    ? 'No allocations match that employee.'
                    : 'No allocations yet. Create one above.'}
                </td>
              </tr>
            ) : (
              paged.map(a => (
                <tr key={a.id}>
                  <td style={{ ...tdStyle, fontWeight: 500 }}>{a.employeeName} <span style={{ color: 'var(--txt-dim)', fontSize: 11 }}>{a.employeeCode}</span></td>
                  <td style={tdStyle}>{a.projectCode}: {a.projectName}</td>
                  <td style={tdStyle}>{a.allocationPct}%</td>
                  <td style={tdStyle}>{fmtDateDMY(a.effectiveFrom)}</td>
                  <td style={tdStyle}>{fmtDateDMY(a.effectiveTo)}</td>
                  {!readOnly && (
                    <td style={{ ...tdStyle, textAlign: 'right' }}>
                      <div style={{ display: 'flex', gap: 6, justifyContent: 'flex-end' }}>
                        <IconButton icon={<Pencil size={13} aria-hidden="true" />} label="Edit" onClick={() => setToEdit(a)} />
                        <IconButton icon={<Trash2 size={13} aria-hidden="true" />} label="Remove" danger onClick={() => setToDelete(a)} />
                      </div>
                    </td>
                  )}
                </tr>
              ))
            )}
          </tbody>
        </table>
        </div>
      )}

      {filtered.length > 0 && (
        <Pagination
          page={page} totalPages={totalPages} totalItems={filtered.length} pageSize={ALLOCATIONS_PAGE_SIZE}
          onPageChange={setPage} itemLabel="allocations"
        />
      )}

      <AllocationModal open={modalOpen} onClose={() => setModalOpen(false)} projects={projects ?? []} />
      <EditAllocationModal allocation={toEdit} onClose={() => setToEdit(null)} projects={projects ?? []} />
      <DeleteAllocationModal allocation={toDelete} onClose={() => setToDelete(null)} />
    </div>
  );
}

// ── Main page ──────────────────────────────────────────────────────────────────

export default function ProjectsAllocation({ initialTab, readOnly = false }: { initialTab?: Tab; readOnly?: boolean } = {}) {
  const [tab, setTab] = useState<Tab>(initialTab ?? 'projects');

  const tabs = useMemo(() => ([
    { key: 'projects' as const, label: 'Projects', icon: FolderKanban },
    { key: 'allocation' as const, label: 'Allocation', icon: Users },
  ]), []);

  return (
    <div>
      <div style={{ marginBottom: 20 }}>
        <h1 style={{ fontFamily: '"Inter", "Segoe UI", "Roboto", "Helvetica Neue", Arial, sans-serif', fontSize: 22, fontWeight: 700, color: 'var(--txt)', margin: '0 0 4px', letterSpacing: '-0.01em' }}>
          Projects & Allocation
        </h1>
        <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: 0 }}>
          Manage projects and employee allocations across your portfolio.
        </p>
      </div>

      <div style={{ display: 'flex', gap: 4, marginBottom: 16, borderBottom: '1px solid var(--line)' }}>
        {tabs.map(t => {
          const Icon = t.icon;
          const active = tab === t.key;
          return (
            <button
              key={t.key}
              onClick={() => setTab(t.key)}
              style={{
                display: 'inline-flex', alignItems: 'center', gap: 6,
                padding: '10px 16px', background: 'transparent', border: 'none',
                borderBottom: active ? '2px solid var(--brand)' : '2px solid transparent',
                color: active ? 'var(--txt)' : 'var(--txt-mut)',
                fontSize: 13, fontWeight: 600, cursor: 'pointer', marginBottom: -1,
              }}
            >
              <Icon size={14} aria-hidden="true" /> {t.label}
            </button>
          );
        })}
      </div>

      {tab === 'projects' ? <ProjectsTab readOnly={readOnly} showPmFilter={readOnly} /> : <AllocationTab readOnly={readOnly} />}
      <style>{`@keyframes spin { to { transform: rotate(360deg); } }`}</style>
    </div>
  );
}
