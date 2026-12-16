import { useEffect, useState } from 'react';
import { AlertTriangle, Bell, CalendarX, Search, ShieldAlert, Users } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { DatePicker } from '../../components/DatePicker';
import { EmptyState } from '../../components/EmptyState';
import { KpiCard } from '../../components/KpiCard';
import { Modal } from '../../components/Modal';
import { ReportRangePresets, RangeDayCount } from '../../components/ReportRangePresets';
import { NotAuthorized } from '../NotAuthorized';
import { useMissingStatusReports, useRemindAll, useRemindPoc, type MissingFilters, type MissingRow } from '../../api/missingStatusReports';
import type { ScopedRole } from '../../api/scopedStatusReports';
import { httpStatusOf } from '../../api/statusReport';
import { initialReportRange } from '../../lib/reportDefaultRange';
import { useReportPreset } from '../../lib/useReportPreset';
import { todayISO } from '../../lib/date';
import { extractError } from '../../lib/extractError';
import { useToast } from '../../lib/toast';
import { formatDay, monthLabel } from '../../lib/statusReportFormat';
import { tableCardStyle } from '../../lib/tableStyles';
import { btnNeutral, btnPrimary, btnSm, fieldLabelStyle, fieldStyle, selectStyle, statusPillStyle } from '../../lib/uiStyles';

const SEARCH_DELAY_MS = 400;
const GRID = 'minmax(180px,1.2fr) minmax(220px,1.5fr) minmax(110px,0.8fr) minmax(90px,0.6fr) minmax(190px,auto)';

/** "10:35 AM" in IST: when the POC was reminded today. */
function timeIst(iso: string): string {
  const t = new Date(iso);
  if (Number.isNaN(t.getTime())) return '';
  return new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Kolkata', hour: '2-digit', minute: '2-digit', hour12: true }).format(t).toUpperCase();
}

/**
 * Missing status reports (SYNC-752), laid out like the Sync Reports "Missing EOD" tab: the projects whose POC has not filed the Daily report on
 * some working days, summary tiles, the Gaps list and Remind. The server decides what is missing and who may be reminded; a project is
 * reminded at most once a day, and the button then says "Reminded" with the time.
 */
export function MissingStatusReports({ role }: { role: ScopedRole }) {
  const [filters, setFilters] = useState<MissingFilters>(() => ({ project: null, q: '', ...initialReportRange() }));
  const { preset, onPresetSelect, noteRangeEdit, reset: resetPreset } = useReportPreset(({ from, to }) => setFilters(f => ({ ...f, from, to })));
  const [search, setSearch] = useState('');
  const [gapsFor, setGapsFor] = useState<MissingRow | null>(null);
  const [remindFor, setRemindFor] = useState<MissingRow | null>(null);
  const [confirmAll, setConfirmAll] = useState(false);
  const { show } = useToast();
  const remindAll = useRemindAll(role);

  // the POC search is sent a moment after the typing stops
  useEffect(() => {
    const t = setTimeout(() => setFilters(f => (f.q === search.trim() ? f : { ...f, q: search.trim() })), SEARCH_DELAY_MS);
    return () => clearTimeout(t);
  }, [search]);

  // Both ends are required: nothing is asked for until both are picked.
  const hasRange = filters.from !== '' && filters.to !== '';
  const query = useMissingStatusReports(role, filters, hasRange);

  if (query.isError && httpStatusOf(query.error) === 403) return <NotAuthorized />;
  const data = query.data;
  const rows = hasRange ? data?.rows ?? [] : [];
  const today = todayISO();

  function change(next: MissingFilters) {
    noteRangeEdit(filters, next);
    setFilters(next);
  }
  // SYNC-877: one Clear filters for the page; back to the defaults (this month, all projects, no POC search)
  const defaults = initialReportRange();
  const filtersActive = filters.project !== null || filters.q !== '' || search !== '' || filters.from !== defaults.from || filters.to !== defaults.to;
  function clearFilters() {
    setSearch('');
    setFilters({ project: null, q: '', ...initialReportRange() });
    resetPreset();
  }
  const set = <K extends keyof MissingFilters>(k: K, v: MissingFilters[K]) => change({ ...filters, [k]: v });

  async function confirmedRemindAll() {
    try {
      const res = await remindAll.mutateAsync(filters);
      const skipped = res.alreadyReminded > 0 ? ` ${res.alreadyReminded} already reminded today.` : '';
      show(`${res.sent} reminder${res.sent === 1 ? '' : 's'} sent.${skipped}`, 'success');
    } catch (err) {
      show(extractError(err), 'error');
    } finally {
      setConfirmAll(false);
    }
  }

  const notYetReminded = rows.filter(r => r.remindedAt === null).length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
        <div style={{ fontSize: 13.5, color: 'var(--txt-mut)' }} aria-live="polite">
          {data && hasRange ? (
            <><strong style={{ color: 'var(--brand-bright)' }}>{data.pocs}</strong> {data.pocs === 1 ? 'POC' : 'POCs'} · <strong style={{ color: 'var(--brand-bright)' }}>{data.missingDays}</strong> missing report {data.missingDays === 1 ? 'day' : 'days'} in range</>
          ) : ' '}
        </div>
        <button
          type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={rows.length === 0 || notYetReminded === 0 || remindAll.isPending}
          title={rows.length > 0 && notYetReminded === 0 ? 'Every POC in this list was already reminded today' : undefined}
          onClick={() => setConfirmAll(true)}
        >
          <Bell size={14} aria-hidden="true" style={{ marginRight: 6, verticalAlign: -2 }} />Send reminder to everyone
        </button>
      </div>

      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 16px' }}>
        <ReportRangePresets active={preset} onSelect={onPresetSelect} />
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
          <div>
            <label htmlFor="ms-from" style={fieldLabelStyle}>From *</label>
            <DatePicker id="ms-from" inputStyle={fieldStyle} value={filters.from} max={filters.to || today} quickNav clearable onChange={v => set('from', v)} />
          </div>
          <div>
            <span style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 8 }}>
              <label htmlFor="ms-to" style={fieldLabelStyle}>To *</label>
              <RangeDayCount from={filters.from} to={filters.to} />
            </span>
            <DatePicker id="ms-to" inputStyle={fieldStyle} value={filters.to} min={filters.from || undefined} max={today} quickNav clearable onChange={v => set('to', v)} />
          </div>
          <div>
            <label htmlFor="ms-project" style={fieldLabelStyle}>Project</label>
            <select id="ms-project" value={filters.project ?? ''} style={selectStyle} onChange={e => set('project', e.target.value === '' ? null : Number(e.target.value))}>
              <option value="">All projects</option>
              {(data?.projects ?? []).map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
            </select>
          </div>
          <div>
            <label htmlFor="ms-poc" style={fieldLabelStyle}>POC</label>
            <span style={{ position: 'relative', display: 'block' }}>
              <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 10, top: 11, color: 'var(--txt-dim)' }} />
              <input
                id="ms-poc" type="search" value={search} maxLength={100} placeholder="Name or ID" onChange={e => setSearch(e.target.value)}
                style={{ ...fieldStyle, width: '100%', paddingLeft: 30, boxSizing: 'border-box' }}
              />
            </span>
          </div>
        </div>
        <div style={{ marginTop: 10, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
          <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>
            Only working days count: weekends, Sync holidays and waivers are left out, and today counts only after the shift cutoff.
          </span>
          <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled={!filtersActive} onClick={clearFilters}>Clear filters</button>
        </div>
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12 }}>
        <KpiCard icon={<Users size={18} aria-hidden="true" />} accent="var(--info)" label="Projects with gaps" title="Projects whose POC has at least one missing Daily report in the range"
          loading={query.isLoading} value={data && hasRange ? data.tiles.projectsWithGaps : '—'} />
        <KpiCard icon={<CalendarX size={18} aria-hidden="true" />} accent="var(--brand)" label="Missing report days" title="Working days without a submitted report, across all listed projects"
          loading={query.isLoading} value={data && hasRange ? data.tiles.missingDays : '—'} />
        <KpiCard icon={<ShieldAlert size={18} aria-hidden="true" />} accent="var(--risk)" label="At risk" title="Projects with some working days missing"
          loading={query.isLoading} value={data && hasRange ? data.tiles.atRisk : '—'} />
        <KpiCard icon={<AlertTriangle size={18} aria-hidden="true" />} accent="var(--warn)" label="Missing" title="Projects with every working day in the range missing"
          loading={query.isLoading} value={data && hasRange ? data.tiles.missing : '—'} />
      </div>

      {!hasRange ? (
        <EmptyState title="Pick a date range" hint="Choose both From and To, or one of the presets above." />
      ) : query.isLoading ? (
        <div role="status" aria-label="Loading missing reports">
          <div className="nf-skeleton" style={{ height: 52, borderRadius: 10, marginBottom: 8 }} />
          <div className="nf-skeleton" style={{ height: 52, borderRadius: 10 }} />
        </div>
      ) : query.isError ? (
        <EmptyState
          title="Couldn't load the missing reports" hint={extractError(query.error)}
          action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => query.refetch()}>Retry</button>}
        />
      ) : rows.length === 0 ? (
        <EmptyState title="No missing reports" hint="Every POC in this range has filed the Daily report on each working day." />
      ) : (
        <div style={{ ...tableCardStyle, overflowX: 'auto' }}>
          <div role="table" aria-label="Projects with missing status reports" style={{ minWidth: 820 }}>
            <div role="row" style={{ ...rowStyle, background: 'color-mix(in srgb, var(--txt-dim) 7%, var(--panel))', fontSize: 11, fontWeight: 700, letterSpacing: '0.06em', textTransform: 'uppercase', color: 'var(--txt-mut)' }}>
              <div role="columnheader">Project</div><div role="columnheader">POC</div><div role="columnheader">Missing</div><div role="columnheader">Status</div>
              <div role="columnheader"><span className="sr-only">Actions</span></div>
            </div>
            {rows.map(r => (
              <div role="row" key={r.projectId} style={rowStyle}>
                <div role="cell" style={{ color: 'var(--txt)', fontWeight: 600 }}>{r.projectName}</div>
                <div role="cell">
                  <div style={{ color: 'var(--txt)', fontWeight: 600 }}>{r.pocName}</div>
                  <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>{[r.designation, r.employeeCode].filter(Boolean).join(' · ')}</div>
                </div>
                <div role="cell" style={{ color: 'var(--txt)', fontWeight: 600 }}>{r.missedDays}/{r.workingDays} ({r.missedPct}%)</div>
                <div role="cell">
                  <span style={statusPillStyle(r.status === 'MISSING' ? 'var(--warn)' : 'var(--risk)')}>{r.status === 'MISSING' ? 'Missing' : 'At risk'}</span>
                </div>
                <div role="cell" style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
                  <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} aria-label={`Gaps for ${r.projectName}`} onClick={() => setGapsFor(r)}>Gaps</button>
                  {r.remindedAt ? (
                    <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled aria-label={`${r.pocName} was reminded at ${timeIst(r.remindedAt)} IST`}>
                      Reminded {timeIst(r.remindedAt)}
                    </button>
                  ) : (
                    <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} aria-label={`Remind ${r.pocName} about ${r.projectName}`} onClick={() => setRemindFor(r)}>
                      <Bell size={12} aria-hidden="true" style={{ marginRight: 4, verticalAlign: -1 }} />Remind
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      <GapsModal row={gapsFor} filters={filters} role={role} onClose={() => setGapsFor(null)} />
      <RemindConfirm row={remindFor} filters={filters} role={role} onClose={() => setRemindFor(null)} />

      <ConfirmModal
        open={confirmAll} onClose={() => setConfirmAll(false)} onConfirm={() => void confirmedRemindAll()} isPending={remindAll.isPending}
        title="Send reminder to everyone?" confirmLabel={`Remind ${notYetReminded}`} confirmTone="primary" initialFocus="cancel"
        message={`Send a reminder to the ${notYetReminded} ${notYetReminded === 1 ? 'POC' : 'POCs'} in this list who ${notYetReminded === 1 ? 'has' : 'have'} not been reminded today, each about their own project's missing days.`}
      />
    </div>
  );
}

const rowStyle: React.CSSProperties = {
  display: 'grid', gridTemplateColumns: GRID, gap: 12, alignItems: 'center', padding: '12px 16px', borderBottom: '1px solid var(--line)', fontSize: 13,
  color: 'color-mix(in srgb, var(--txt) 72%, var(--txt-mut))',
};

const DAY_HEADERS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const CELL_PX = 38;
const CELL_GAP = 4;

/** Every day of the month of `firstIso` (yyyy-MM-dd), as yyyy-MM-dd strings. */
function daysOfMonth(firstIso: string): string[] {
  const y = Number(firstIso.slice(0, 4));
  const m = Number(firstIso.slice(5, 7));
  const last = new Date(y, m, 0).getDate();
  return Array.from({ length: last }, (_, i) => `${firstIso.slice(0, 7)}-${String(i + 1).padStart(2, '0')}`);
}
/** Monday-first column of the first day of the month (0..6). */
function leadingEmpty(firstIso: string): number {
  const dow = new Date(`${firstIso.slice(0, 7)}-01T12:00:00`).getDay();
  return dow === 0 ? 6 : dow - 1;
}

/**
 * SYNC-874: the Gaps dialog, identical to the Missing EOD one: a calendar of the project's missing days, click the red days to choose which ones
 * the reminder is about (or Select all missing), then Send reminder, which asks to confirm first. The server re-checks that every picked day
 * is really missing.
 */
function GapsModal({ row, filters, role, onClose }: { row: MissingRow | null; filters: MissingFilters; role: ScopedRole; onClose: () => void }) {
  const remind = useRemindPoc(role);
  const { show } = useToast();
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [confirmOpen, setConfirmOpen] = useState(false);
  useEffect(() => { setSelected(new Set()); setConfirmOpen(false); }, [row?.projectId]);
  if (!row) return null;
  const missing = new Set(row.dates);
  const months = [...new Set(row.dates.map(d => d.slice(0, 7)))].sort();
  const gridWidth = CELL_PX * 7 + CELL_GAP * 6;
  const canSend = selected.size > 0 && !remind.isPending;

  function toggle(d: string) {
    setSelected(prev => { const next = new Set(prev); if (next.has(d)) next.delete(d); else next.add(d); return next; });
  }
  async function send() {
    if (!row || selected.size === 0) return;
    try {
      await remind.mutateAsync({ projectId: row.projectId, filters, dates: [...selected] });
      show(`Reminder sent to ${row.pocName} for ${selected.size} missing day${selected.size === 1 ? '' : 's'}.`, 'success');
      setConfirmOpen(false);
      onClose();
    } catch (err) {
      show(extractError(err), 'error');
      setConfirmOpen(false);
    }
  }

  return (
    <Modal open title={`${row.projectName}: missing status report gaps`} onClose={onClose} width={420}>
      <div style={{ marginBottom: 12, fontSize: 12.5, color: 'var(--txt-mut)' }}>
        {row.missedDays} missing of {row.workingDays} working days ({row.missedPct}%). Click a red day to select it, or use Select all missing. A reminder is only sent for the days you pick.
      </div>
      {months.map(key => (
        <div key={key} style={{ marginBottom: 16 }}>
          <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', marginBottom: 8, textAlign: 'center' }}>{monthLabel(`${key}-01`)}</div>
          <div style={{ display: 'grid', gridTemplateColumns: `repeat(7, ${CELL_PX}px)`, gap: CELL_GAP, marginBottom: CELL_GAP, width: gridWidth, marginInline: 'auto' }}>
            {DAY_HEADERS.map(h => <div key={h} style={{ textAlign: 'center', fontSize: 8.5, color: 'var(--txt-dim)', fontWeight: 700, textTransform: 'uppercase' }}>{h}</div>)}
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: `repeat(7, ${CELL_PX}px)`, gap: CELL_GAP, width: gridWidth, marginInline: 'auto' }}>
            {Array.from({ length: leadingEmpty(`${key}-01`) }).map((_, i) => <div key={`pad-${i}`} style={{ width: CELL_PX, height: CELL_PX }} />)}
            {daysOfMonth(`${key}-01`).map(d => {
              const isMissing = missing.has(d);
              const isSelected = selected.has(d);
              return (
                <button
                  type="button" key={d} disabled={!isMissing} aria-pressed={isMissing ? isSelected : undefined}
                  aria-label={isMissing ? `${formatDay(d)}, missing${isSelected ? ', selected' : ''}` : formatDay(d)}
                  title={`${formatDay(d)}: ${isMissing ? 'missing' : 'not missing'}`} onClick={() => toggle(d)}
                  style={{
                    width: CELL_PX, height: CELL_PX, borderRadius: 6, boxSizing: 'border-box', fontSize: 12, fontWeight: 600, color: isMissing ? 'var(--txt)' : 'var(--txt-dim)',
                    background: isMissing ? `color-mix(in srgb, var(--risk) ${isSelected ? 45 : 22}%, var(--raised2))` : 'transparent',
                    border: isSelected ? '1.5px solid var(--risk)' : '1.5px solid transparent', cursor: isMissing ? 'pointer' : 'default', opacity: isMissing ? 1 : 0.5,
                  }}
                >
                  {Number(d.slice(8, 10))}
                </button>
              );
            })}
          </div>
        </div>
      ))}
      <div style={{ display: 'flex', gap: 8, marginTop: 16 }}>
        <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={() => setSelected(new Set(row.dates))}>Select all missing</button>
        {selected.size > 0 && <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={() => setSelected(new Set())}>Clear</button>}
        <div style={{ flex: 1 }} />
        <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={!canSend}
          title={selected.size === 0 ? 'Select at least one missing day first' : undefined} onClick={() => setConfirmOpen(true)}>
          <Bell size={13} aria-hidden="true" style={{ marginRight: 6, verticalAlign: -2 }} />
          {selected.size > 0 ? `Send reminder (${selected.size})` : 'Send reminder'}
        </button>
      </div>
      <ConfirmModal
        open={confirmOpen} onClose={() => setConfirmOpen(false)} onConfirm={() => void send()} isPending={remind.isPending}
        title="Send reminder?" confirmLabel="Confirm" confirmTone="primary" initialFocus="cancel"
        message={`Send a reminder to ${row.pocName} about ${selected.size} missing day${selected.size === 1 ? '' : 's'}${selected.size <= 5 ? `: ${[...selected].sort().map(formatDay).join(', ')}` : ''}?`}
      />
    </Modal>
  );
}

/** SYNC-874: Remind, identical to Missing EOD: one confirmation, then a reminder about every missing day in the range (no dates are sent). */
function RemindConfirm({ row, filters, role, onClose }: { row: MissingRow | null; filters: MissingFilters; role: ScopedRole; onClose: () => void }) {
  const remind = useRemindPoc(role);
  const { show } = useToast();
  if (!row) return null;
  async function send() {
    if (!row) return;
    try {
      await remind.mutateAsync({ projectId: row.projectId, filters });
      show(`Reminder sent to ${row.pocName}.`, 'success');   // SYNC-911: days already reminded today are left out, so no count here
    } catch (err) {
      show(extractError(err), 'error');
    } finally {
      onClose();
    }
  }
  return (
    <ConfirmModal
      open onClose={onClose} onConfirm={() => void send()} isPending={remind.isPending}
      title="Send reminder?" confirmLabel="Confirm" confirmTone="primary" initialFocus="cancel"
      message={`Send a reminder to ${row.pocName} about all ${row.missedDays} missing day${row.missedDays === 1 ? '' : 's'} of ${row.projectName}?`}
    />
  );
}
