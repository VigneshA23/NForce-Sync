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
  const { preset, onPresetSelect, noteRangeEdit } = useReportPreset(({ from, to }) => setFilters(f => ({ ...f, from, to })));
  const [search, setSearch] = useState('');
  const [gapsFor, setGapsFor] = useState<MissingRow | null>(null);
  const [confirmAll, setConfirmAll] = useState(false);
  const { show } = useToast();
  const remindOne = useRemindPoc(role);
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
  const set = <K extends keyof MissingFilters>(k: K, v: MissingFilters[K]) => change({ ...filters, [k]: v });

  async function remind(row: MissingRow) {
    try {
      await remindOne.mutateAsync({ projectId: row.projectId, filters });
      show(`Reminder sent to ${row.pocName} for ${row.projectName}.`, 'success');
    } catch (err) {
      show(extractError(err), 'error');
    }
  }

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
        <div style={{ marginTop: 10, fontSize: 12, color: 'var(--txt-dim)' }}>
          Only working days count: weekends, Sync holidays, waivers and days before the POC was assigned are left out, and today counts only after the shift cutoff.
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
                    <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled={remindOne.isPending}
                      aria-label={`Remind ${r.pocName} about ${r.projectName}`} onClick={() => void remind(r)}>
                      <Bell size={12} aria-hidden="true" style={{ marginRight: 4, verticalAlign: -1 }} />Remind
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      <GapsModal row={gapsFor} onClose={() => setGapsFor(null)} />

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

/** The exact missing dates of one project, grouped by month. */
function GapsModal({ row, onClose }: { row: MissingRow | null; onClose: () => void }) {
  if (!row) return null;
  const months = new Map<string, string[]>();
  for (const d of row.dates) {
    const key = d.slice(0, 7);
    const list = months.get(key);
    if (list) list.push(d); else months.set(key, [d]);
  }
  return (
    <Modal open title={`${row.projectName}: missing status reports`} onClose={onClose} width={440}>
      <div style={{ marginBottom: 12, fontSize: 12.5, color: 'var(--txt-mut)' }}>
        {row.pocName} has not filed {row.missedDays} of {row.workingDays} working days ({row.missedPct}%).
      </div>
      {[...months.entries()].map(([key, days]) => (
        <div key={key} style={{ marginBottom: 14 }}>
          <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', marginBottom: 6 }}>{monthLabel(`${key}-01`)}</div>
          <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexWrap: 'wrap', gap: 6 }}>
            {days.map(d => (
              <li key={d} style={{ ...statusPillStyle('var(--risk)'), fontVariantNumeric: 'tabular-nums' }}>{formatDay(d)}</li>
            ))}
          </ul>
        </div>
      ))}
    </Modal>
  );
}
