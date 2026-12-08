import { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { FileText } from 'lucide-react';
import { DatePicker } from '../../components/DatePicker';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import {
  EMPTY_ADMIN_FILTERS, exportAdminReports, useAdminReports,
  type AdminReportFilters, type AdminReportRow, type AdminReportState, type AdminReportType, type ExportFormat, type ExportScope,
} from '../../api/adminStatusReports';
import { httpStatusOf } from '../../api/statusReport';
import { MissingTodayTable } from './MissingTodayTable';
import { StatusSummaryTiles, type TileState } from './StatusSummaryTiles';
import { REPORT_REVIEW_PATH } from '../../lib/nav';
import { exportErrorMessage } from '../../lib/exportError';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import {
  btnNeutral, btnPrimary, btnSm, chipStyle, fieldLabelStyle, fieldStyle, selectStyle, statusPillStyle, tabBarStyle, tabCountStyle, tabStyle,
} from '../../lib/uiStyles';

const TABS: { type: AdminReportType; label: string }[] = [{ type: 'daily', label: 'Daily' }, { type: 'weekly', label: 'Weekly' }];

const STATE_LABEL: Record<AdminReportState, string> = {
  PENDING: 'Pending', PENDING_TL: 'Pending with TL', PENDING_PM: 'Pending with PM', ESCALATED: 'Escalated to PM', APPROVED: 'Approved', REJECTED: 'Rejected',
};
const STATE_COLOR: Record<AdminReportState, string> = {
  PENDING: 'var(--warn)', PENDING_TL: 'var(--warn)', PENDING_PM: 'var(--warn)', ESCALATED: '#9B6DFF', APPROVED: 'var(--ok)', REJECTED: 'var(--risk)',
};

/** yyyy-MM-dd to dd-MM-yyyy, as the exports print it. */
function formatDay(d: string | null): string {
  if (!d) return '';
  const [y, m, day] = d.split('-');
  return y && m && day ? `${day}-${m}-${y}` : d;
}

/** The period column: one day for Daily, "Mon to Fri" for Weekly. */
function periodLabel(type: AdminReportType, r: Pick<AdminReportRow, 'periodStart' | 'periodDate'>): string {
  return type === 'weekly' ? `${formatDay(r.periodStart)} to ${formatDay(r.periodDate)}` : formatDay(r.periodDate);
}

function formatIst(iso: string | null): string {
  if (!iso) return '';
  const t = new Date(iso);
  if (Number.isNaN(t.getTime())) return '';
  // Same shape as the exports: 25-11-2026 10:00 AM IST.
  const text = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Kolkata', day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: true }).format(t);
  return `${text.replace(/\//g, '-').replace(',', '').replace(/\b(am|pm)\b/i, m => m.toUpperCase())} IST`;
}

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

/**
 * Admin / Super Admin: every submitted Status Report across all projects, in a Daily and a Weekly tab, with the filters, the state
 * counts and the PDF / Excel downloads. The server decides everything (who may see it, which reports are listed, what an export may
 * hold); a draft is never listed. Escalated shows only when the server says the Team Lead step exists (it does not yet).
 */
export default function AdminStatusReports() {
  const [type, setType] = useState<AdminReportType>('daily');
  const [filters, setFilters] = useState<AdminReportFilters>(EMPTY_ADMIN_FILTERS);
  const [search, setSearch] = useState('');
  const [ticked, setTicked] = useState<Set<number>>(new Set());
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ kind: 'error' | 'ok'; text: string } | null>(null);
  /** The "Missing today" tile is open: a small table of projects replaces the list (a missing report has no row). Daily only. */
  const [missingOpen, setMissingOpen] = useState(false);
  const query = useAdminReports(type, filters);

  // The search box is sent half a second after the typing stops, not on every key.
  useEffect(() => {
    const t = setTimeout(() => setFilters(f => (f.q === search ? f : { ...f, q: search })), 400);
    return () => clearTimeout(t);
  }, [search]);

  const data = query.data;
  const rows = useMemo(() => data?.rows ?? [], [data]);
  // A ticked report that left the list (filters changed, or a refresh) is no longer ticked: the selection is DERIVED from what is
  // shown, so a download can never include a row the person cannot see.
  const selected = useMemo(() => {
    const visible = new Set(rows.map(r => r.id));
    return new Set([...ticked].filter(id => visible.has(id)));
  }, [ticked, rows]);

  if (query.isError && httpStatusOf(query.error) === 403) return <NotAuthorized />;

  // Choosing a date after "Submitted today" was clicked means the person wants that date range: the tile is deselected (it replaced the range).
  const set = <K extends keyof AdminReportFilters>(k: K, v: AdminReportFilters[K]) => {
    setFilters(f => ({ ...f, [k]: v, ...((k === 'from' || k === 'to') && f.submittedToday ? { submittedToday: false } : {}) }));
  };
  const num = (v: string) => (v === '' ? null : Number(v));

  function switchTab(next: AdminReportType) {
    if (next === type) return;
    // Ids and names differ per type, so nothing carries over.
    setType(next); setFilters(EMPTY_ADMIN_FILTERS); setSearch(''); setTicked(new Set()); setNotice(null); setMissingOpen(false);
  }

  // The tiles. Each opens the list below filtered to exactly what it counts, keeping the other filters (project, POC, TL, PM, search).
  function pickSubmittedToday() {
    setMissingOpen(false);
    // "Submitted today" replaces the date range: the dates are cleared (the server ignores them anyway); clicking it again turns it off
    setFilters(f => (f.submittedToday ? { ...f, submittedToday: false } : { ...f, submittedToday: true, state: '', from: '', to: '' }));
  }
  function pickState(s: TileState) {
    setMissingOpen(false);
    setFilters(f => (!f.submittedToday && f.state === s && !missingOpen ? { ...f, state: '' } : { ...f, state: s, submittedToday: false }));
  }

  async function download(format: ExportFormat, scope: ExportScope, ids: number[]) {
    setBusy(true); setNotice(null);
    try {
      await exportAdminReports(type, format, scope, ids, filters);
      setNotice({ kind: 'ok', text: 'The download has started.' });
    } catch (err) {
      setNotice({ kind: 'error', text: exportErrorMessage(err) });
    } finally {
      setBusy(false);
    }
  }

  const toggle = (id: number) => setTicked(() => { const n = new Set(selected); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const allTicked = rows.length > 0 && rows.every(r => selected.has(r.id));
  const toggleAll = () => setTicked(allTicked ? new Set() : new Set(rows.map(r => r.id)));

  const states: (AdminReportState | '')[] = ['', 'PENDING', 'PENDING_TL', 'PENDING_PM', 'ESCALATED', 'APPROVED', 'REJECTED'];
  const count = (s: AdminReportState | '') => data?.counts[s === '' ? 'ALL' : s] ?? 0;
  const filtersActive = JSON.stringify({ ...filters, state: '' }) !== JSON.stringify(EMPTY_ADMIN_FILTERS);
  const missingView = type === 'daily' && missingOpen;

  return (
    <div>
      <PageHeader title="Status Reports" subtitle="Every submitted report across all projects. Drafts are never shown." icon={FileText} />

      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
        <div role="tablist" aria-label="Report type" style={tabBarStyle}>
          {TABS.map(t => (
            <button
              key={t.type} type="button" role="tab" id={`sr-tab-${t.type}`} aria-selected={type === t.type} aria-controls="sr-panel"
              className="nf-tab" style={tabStyle(type === t.type)} onClick={() => switchTab(t.type)}
            >
              {t.label}
              {type === t.type && data && <span style={tabCountStyle(true)}>{count('')}</span>}
            </button>
          ))}
        </div>

        <div id="sr-panel" role="tabpanel" aria-labelledby={`sr-tab-${type}`} style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          {/* Status summary: Daily only, read-only counts above the filters. The Weekly tab has none. */}
          {type === 'daily' && (
            <StatusSummaryTiles
              filters={filters} missingOpen={missingView} onSubmittedToday={pickSubmittedToday} onState={pickState}
              onMissing={() => setMissingOpen(o => !o)}
            />
          )}

          {!missingView && (
          <div role="group" aria-label="State" style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
            {states.map(s => (
              <button
                key={s || 'ALL'} type="button" className="nf-chip" style={chipStyle(filters.state === s)} aria-pressed={filters.state === s}
                onClick={() => set('state', s)}
              >
                {s === '' ? 'All' : STATE_LABEL[s]} <span style={tabCountStyle(filters.state === s)}>{count(s)}</span>
              </button>
            ))}
          </div>
          )}

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(190px, 1fr))', gap: 12 }}>
            <Select id="sr-project" label="Project" value={filters.project} options={data?.options.projects} onChange={v => set('project', num(v))} />
            <Select id="sr-poc" label="POC" value={filters.poc} options={data?.options.pocs} onChange={v => set('poc', num(v))} />
            <Select id="sr-tl" label="Team Lead" value={filters.tl} options={data?.options.tls} onChange={v => set('tl', num(v))} />
            <Select id="sr-pm" label="PM" value={filters.pm} options={data?.options.pms} onChange={v => set('pm', num(v))} />
            <div>
              <label htmlFor="sr-from" style={fieldLabelStyle}>{type === 'weekly' ? 'Week ending from' : 'From'}</label>
              <DatePicker id="sr-from" inputStyle={fieldStyle} value={filters.from} max={filters.to || undefined} quickNav clearable onChange={v => set('from', v)} />
            </div>
            <div>
              <label htmlFor="sr-to" style={fieldLabelStyle}>{type === 'weekly' ? 'Week ending to' : 'To'}</label>
              <DatePicker id="sr-to" inputStyle={fieldStyle} value={filters.to} min={filters.from || undefined} quickNav clearable onChange={v => set('to', v)} />
            </div>
            <div>
              <label htmlFor="sr-q" style={fieldLabelStyle}>Search</label>
              <input
                id="sr-q" type="search" value={search} maxLength={100} placeholder="Search reports"
                onChange={e => setSearch(e.target.value)} style={fieldStyle}
              />
            </div>
          </div>

          {missingView ? (
            <>
              <div role="note" style={noticeStyle('var(--info)')}>
                Missing today uses the project, POC, Team Lead and PM filters only. The date range, status and search do not apply to it.
              </div>
              <MissingTodayTable filters={filters} />
            </>
          ) : (<>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center' }}>
            <button
              type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
              disabled={!filtersActive && filters.state === ''} onClick={() => { setFilters(EMPTY_ADMIN_FILTERS); setSearch(''); setMissingOpen(false); }}
            >Clear filters</button>
            <span style={{ flex: 1 }} />
            <button
              type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
              disabled={busy || selected.size === 0} onClick={() => void download('xlsx', 'selection', [...selected])}
            >Excel: selected ({selected.size})</button>
            <button
              type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
              disabled={busy || selected.size === 0} onClick={() => void download('pdf', 'selection', [...selected])}
            >PDF: selected ({selected.size})</button>
            <button
              type="button" className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm }}
              disabled={busy || rows.length === 0} onClick={() => void download('xlsx', 'filter', [])}
            >Excel: all {count(filters.state)} shown</button>
            <button
              type="button" className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm }}
              disabled={busy || rows.length === 0} onClick={() => void download('pdf', 'filter', [])}
            >PDF: all {count(filters.state)} shown</button>
          </div>

          {notice && <div role={notice.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(notice.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>{notice.text}</div>}
          {data?.truncated && (
            <div role="status" style={noticeStyle('var(--warn)')}>
              Only the newest {rows.length} reports are listed. Narrow the filters to see the rest.
            </div>
          )}

          {query.isLoading ? (
            <div role="status" aria-label="Loading reports">
              <div className="nf-skeleton" style={{ height: 44, borderRadius: 10, marginBottom: 8 }} />
              <div className="nf-skeleton" style={{ height: 44, borderRadius: 10 }} />
            </div>
          ) : query.isError || !data ? (
            <EmptyState
              title="Couldn't load the reports" hint={extractError(query.error)}
              action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => void query.refetch()}>Retry</button>}
            />
          ) : rows.length === 0 ? (
            <EmptyState
              // nothing at all (no filter, no state chosen) is "none yet"; with a filter set it is "no match, clear a filter"
              title={!filtersActive && filters.state === '' ? `No ${type} reports yet` : 'No reports match'}
              hint={!filtersActive && filters.state === '' ? `${type === 'weekly' ? 'Weekly' : 'Daily'} reports will appear here once they are submitted.` : 'Try clearing a filter.'}
            />
          ) : (
            <div style={tableCardStyle}>
              <div style={{ overflowX: 'auto' }}>
                <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
                  <caption className="sr-only">{type === 'weekly' ? 'Weekly' : 'Daily'} status reports</caption>
                  <thead>
                    <tr>
                      <th scope="col" style={tableThStyle}>
                        <input type="checkbox" aria-label="Select all shown reports" checked={allTicked} onChange={toggleAll} />
                      </th>
                      <th scope="col" style={tableThStyle}>{type === 'weekly' ? 'Week' : 'Date'}</th>
                      <th scope="col" style={tableThStyle}>Project</th>
                      <th scope="col" style={tableThStyle}>POC</th>
                      <th scope="col" style={tableThStyle}>Team Lead</th>
                      <th scope="col" style={tableThStyle}>PM</th>
                      <th scope="col" style={tableThStyle}>State</th>
                      <th scope="col" style={tableThStyle}>Decided by</th>
                      <th scope="col" style={tableThStyle}>Rejection comment</th>
                      <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {rows.map(r => {
                      const label = `${r.projectName} ${periodLabel(type, r)}`;
                      return (
                        <tr key={r.id}>
                          <td style={tableTdStyle}>
                            <input type="checkbox" aria-label={`Select ${label}`} checked={selected.has(r.id)} onChange={() => toggle(r.id)} />
                          </td>
                          <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600, whiteSpace: 'nowrap' }}>{periodLabel(type, r)}</td>
                          <td style={tableTdStyle}>{r.projectName}</td>
                          <td style={tableTdStyle}>{r.pocName}</td>
                          <td style={tableTdStyle}>{r.tlName ?? ''}</td>
                          <td style={tableTdStyle}>{r.pmName ?? ''}</td>
                          <td style={tableTdStyle}><span style={statusPillStyle(STATE_COLOR[r.state])}>{STATE_LABEL[r.state]}</span></td>
                          <td style={tableTdStyle}>
                            {r.decidedByName ? `${r.decidedByName}${r.decidedByRole ? ` (${r.decidedByRole})` : ''}` : ''}
                            {r.decidedAt && <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>{formatIst(r.decidedAt)}</div>}
                          </td>
                          <td style={{ ...tableTdStyle, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{r.state === 'REJECTED' ? r.rejectionComment ?? '' : ''}</td>
                          <td style={{ ...tableTdStyle, whiteSpace: 'nowrap', textAlign: 'right' }}>
                            {/* Read-only: the Report Review page shows the report without Approve / Send back unless the viewer is the project's PM. */}
                            <Link
                              to={`${REPORT_REVIEW_PATH}?report=${r.id}${type === 'weekly' ? '&type=weekly' : ''}`}
                              className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm, textDecoration: 'none', display: 'inline-block' }}
                              aria-label={`View ${label}`}
                            >View</Link>{' '}
                            <button
                              type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled={busy}
                              aria-label={`Download ${label} as PDF`} onClick={() => void download('pdf', 'report', [r.id])}
                            >PDF</button>{' '}
                            <button
                              type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled={busy}
                              aria-label={`Download ${label} as Excel`} onClick={() => void download('xlsx', 'report', [r.id])}
                            >Excel</button>
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </div>
          )}
          </>)}
        </div>
      </div>
    </div>
  );
}

function Select({ id, label, value, options, onChange }: {
  id: string; label: string; value: number | null; options: { id: number; name: string }[] | undefined; onChange: (v: string) => void;
}) {
  return (
    <div>
      <label htmlFor={id} style={fieldLabelStyle}>{label}</label>
      <select id={id} value={value ?? ''} style={selectStyle} onChange={e => onChange(e.target.value)}>
        <option value="">All</option>
        {(options ?? []).map(o => <option key={o.id} value={o.id}>{o.name}</option>)}
      </select>
    </div>
  );
}
