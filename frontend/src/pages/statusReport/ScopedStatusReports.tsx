import { useMemo, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ChevronDown, ChevronRight, FileText } from 'lucide-react';
import { DatePicker } from '../../components/DatePicker';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { ReportRangePresets, RangeDayCount } from '../../components/ReportRangePresets';
import { NotAuthorized } from '../NotAuthorized';
import { MissingStatusReports } from './MissingStatusReports';
import { useScopedReports, type ScopedReportFilters, type ScopedReportRow, type ScopedRole, type ScopedStateFilter } from '../../api/scopedStatusReports';
import { downloadReportExcel, httpStatusOf } from '../../api/statusReport';
import { initialReportRange } from '../../lib/reportDefaultRange';
import { useReportPreset } from '../../lib/useReportPreset';
import { groupByProjectMonth } from '../../lib/groupReports';
import { REPORT_REVIEW_PATH, STATUS_REPORT_APPROVALS_PATH, TEAM_STATUS_REPORTS_PATH } from '../../lib/nav';
import { extractError } from '../../lib/extractError';
import { formatDay, formatIst, monthLabel, REPORT_STATE_COLOR, REPORT_STATE_LABEL } from '../../lib/statusReportFormat';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnNeutral, btnPrimary, btnSm, fieldLabelStyle, fieldStyle, selectStyle, statusPillStyle, tabBarStyle, tabStyle } from '../../lib/uiStyles';

const STATE_OPTIONS: { value: ScopedStateFilter; label: string }[] = [
  { value: '', label: 'All' }, { value: 'PENDING', label: 'Pending' }, { value: 'ESCALATED', label: 'Escalated' },
  { value: 'APPROVED', label: 'Approved' }, { value: 'REJECTED', label: 'Rejected' },
];

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

/** The read-only preview (with its Excel download); the approval screen is the same page without `view=1`. */
const viewPath = (id: number) => `${REPORT_REVIEW_PATH}?report=${id}&view=1`;
/** SYNC-935: the PM's decision screen for one report (the same page without `view=1`), offered on a row only when the server says the PM may decide it. */
const pmReviewPath = (id: number) => `${REPORT_REVIEW_PATH}?report=${id}`;
/** SYNC-885: a Team Lead who leads but manages no project has no Report Review page (nav.ts), so /report-review sent them to the Dashboard. Their own
 *  list opens the read-only view under /team/status-reports and the decision on Status Report Approvals, both allowed exactly when this list is. */
const tlViewPath = (id: number) => `${TEAM_STATUS_REPORTS_PATH}/${id}`;
const tlReviewPath = (id: number) => `${STATUS_REPORT_APPROVALS_PATH}?report=${id}`;

/** Team Lead: the Daily status reports of the projects they lead, as one flat table. */
export function TeamLeadStatusReports() {
  return <ScopedStatusReports role="tl" />;
}

/** Project Manager: the Daily status reports of the projects they manage, by project, then month, then date. */
export function PmStatusReports() {
  return <ScopedStatusReports role="pm" />;
}

const TABS = [{ key: 'daily', label: 'Daily status reports' }, { key: 'missing', label: 'Missing status reports' }] as const;

function ScopedStatusReports({ role }: { role: ScopedRole }) {
  // ?tab=missing deep-links to the Missing tab (the reminder notice and the dashboards can link there)
  const [params, setParams] = useSearchParams();
  const tab = params.get('tab') === 'missing' ? 'missing' : 'daily';
  return (
    <div>
      <PageHeader
        title="Status Reports" icon={FileText}
        subtitle={role === 'tl'
          ? 'Daily project status reports of the projects you lead. Drafts are never shown.'
          : 'Every submitted daily report of the projects you manage. Drafts are never shown.'}
      />
      <div role="tablist" aria-label="Status reports" style={{ ...tabBarStyle, marginTop: 18 }}>
        {TABS.map(t => (
          <button
            key={t.key} type="button" role="tab" id={`sr-tab-${t.key}`} aria-selected={tab === t.key} aria-controls="sr-panel"
            className="nf-tab" style={tabStyle(tab === t.key)} onClick={() => setParams(t.key === 'daily' ? {} : { tab: t.key })}
          >{t.label}</button>
        ))}
      </div>
      <div id="sr-panel" role="tabpanel" aria-labelledby={`sr-tab-${tab}`} style={{ marginTop: 18 }}>
        {tab === 'missing' ? <MissingStatusReports role={role} /> : <DailyReports role={role} />}
      </div>
    </div>
  );
}

function DailyReports({ role }: { role: ScopedRole }) {
  const [filters, setFilters] = useState<ScopedReportFilters>(() => ({ project: null, poc: null, state: '', ...initialReportRange() }));
  const { preset, onPresetSelect, noteRangeEdit } = useReportPreset(({ from, to }) => setFilters(f => ({ ...f, from, to })));
  const [notice, setNotice] = useState<{ kind: 'error' | 'ok'; text: string } | null>(null);
  const [downloading, setDownloading] = useState<number | null>(null);

  // Both ends are required: nothing is asked for until both dates are picked.
  const hasRange = filters.from !== '' && filters.to !== '';
  const query = useScopedReports(role, filters, hasRange);

  if (query.isError && httpStatusOf(query.error) === 403) return <NotAuthorized />;
  const data = query.data;
  const rows = hasRange ? data?.rows ?? [] : [];

  function change(next: ScopedReportFilters) {
    noteRangeEdit(filters, next);
    setFilters(next);
  }
  const set = <K extends keyof ScopedReportFilters>(k: K, v: ScopedReportFilters[K]) => change({ ...filters, [k]: v });
  const num = (v: string) => (v === '' ? null : Number(v));

  async function excel(r: ScopedReportRow) {
    setDownloading(r.id);
    setNotice(null);
    try {
      await downloadReportExcel(r.id);
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error && err.message ? err.message : 'Could not download the Excel file.' });
    } finally {
      setDownloading(null);
    }
  }

  const filtered = filters.project !== null || filters.poc !== null || filters.state !== '';

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 16px' }}>
        <ReportRangePresets active={preset} onSelect={onPresetSelect} />
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(190px, 1fr))', gap: 12 }}>
          <div>
            <label htmlFor="sr-from" style={fieldLabelStyle}>From *</label>
            <DatePicker id="sr-from" inputStyle={fieldStyle} value={filters.from} max={filters.to || undefined} quickNav clearable onChange={v => set('from', v)} />
          </div>
          <div>
            <span style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 8 }}>
              <label htmlFor="sr-to" style={fieldLabelStyle}>To *</label>
              <RangeDayCount from={filters.from} to={filters.to} />
            </span>
            <DatePicker id="sr-to" inputStyle={fieldStyle} value={filters.to} min={filters.from || undefined} quickNav clearable onChange={v => set('to', v)} />
          </div>
          <Select id="sr-project" label="Project" value={filters.project} options={data?.options.projects} onChange={v => set('project', num(v))} />
          <Select id="sr-poc" label="POC" value={filters.poc} options={data?.options.pocs} onChange={v => set('poc', num(v))} />
          <div>
            <label htmlFor="sr-state" style={fieldLabelStyle}>State</label>
            <select id="sr-state" value={filters.state} style={selectStyle} onChange={e => set('state', e.target.value as ScopedStateFilter)}>
              {STATE_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select>
          </div>
        </div>
        {filtered && (
          <div style={{ marginTop: 10 }}>
            <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={() => change({ ...filters, project: null, poc: null, state: '' })}>
              Clear filters
            </button>
          </div>
        )}
      </div>

      {notice && <div role={notice.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(notice.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>{notice.text}</div>}
      {data?.truncated && <div role="note" style={noticeStyle('var(--warn)')}>Only the newest reports are shown. Narrow the date range to see the rest.</div>}

      {!hasRange ? (
        <EmptyState title="Pick a date range" hint="Choose both From and To, or one of the presets above." />
      ) : query.isLoading ? (
        <div role="status" aria-label="Loading reports">
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 8 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 8 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10 }} />
        </div>
      ) : query.isError ? (
        <EmptyState
          title="Couldn't load the reports" hint={extractError(query.error)}
          action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => query.refetch()}>Retry</button>}
        />
      ) : rows.length === 0 ? (
        <EmptyState title="No reports" hint={filtered ? 'No submitted report matches these filters.' : 'No report has been submitted in this date range.'} />
      ) : role === 'pm' ? (
        <PmGroups rows={rows} downloading={downloading} onExcel={r => void excel(r)} />
      ) : (
        <TlTable rows={rows} />
      )}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------------- Team Lead */

function TlTable({ rows }: { rows: ScopedReportRow[] }) {
  return (
    <div style={tableCardStyle}>
      <div style={{ overflowX: 'auto' }}>
        <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <caption className="sr-only">Daily status reports</caption>
          <thead>
            <tr>
              <th scope="col" style={tableThStyle}>Report date</th>
              <th scope="col" style={tableThStyle}>Project</th>
              <th scope="col" style={tableThStyle}>POC</th>
              <th scope="col" style={tableThStyle}>State</th>
              <th scope="col" style={tableThStyle}>Submitted (IST)</th>
              <th scope="col" style={tableThStyle}>Decided by</th>
              <th scope="col" style={tableThStyle}>Decision time (IST)</th>
              <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
            </tr>
          </thead>
          <tbody>
            {rows.map(r => {
              const label = `${r.projectName} ${formatDay(r.reportDate)}`;
              return (
                <tr key={r.id}>
                  <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600, whiteSpace: 'nowrap' }}>{formatDay(r.reportDate)}</td>
                  <td style={tableTdStyle}>{r.projectName}</td>
                  <td style={tableTdStyle}>{r.pocName}</td>
                  <td style={tableTdStyle}>
                    <StatePill state={r.state} />
                    {r.state === 'REJECTED' && r.rejectionComment && (
                      <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', maxWidth: 280 }}>
                        {r.rejectionComment}
                      </div>
                    )}
                  </td>
                  <td style={{ ...tableTdStyle, whiteSpace: 'nowrap' }}>{formatIst(r.submittedAt)}</td>
                  <td style={tableTdStyle}>{decidedBy(r)}</td>
                  <td style={{ ...tableTdStyle, whiteSpace: 'nowrap' }}>{formatIst(r.decidedAt)}</td>
                  <td style={{ ...tableTdStyle, whiteSpace: 'nowrap', textAlign: 'right' }}>
                    <Link to={tlViewPath(r.id)} className="nf-btn nf-btn--neutral" style={linkBtn} aria-label={`View ${label}`}>View</Link>
                    {r.canDecide && (
                      <>{' '}<Link to={tlReviewPath(r.id)} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm, ...linkReset }} aria-label={`Review ${label}`}>Review</Link></>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------------- PM */

function PmGroups({ rows, downloading, onExcel }: { rows: ScopedReportRow[]; downloading: number | null; onExcel: (r: ScopedReportRow) => void }) {
  const groups = useMemo(() => groupByProjectMonth(rows), [rows]);
  // What the person has collapsed; everything starts open. A key is "p:<projectId>" or "m:<projectId>:<yyyy-MM>".
  const [closed, setClosed] = useState<Set<string>>(new Set());
  const toggle = (key: string) => setClosed(s => { const n = new Set(s); if (n.has(key)) n.delete(key); else n.add(key); return n; });
  const collapseAll = () => setClosed(new Set(groups.map(g => `p:${g.projectId}`)));
  const expandAll = () => setClosed(new Set());

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
      <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
        <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={expandAll}>Expand all</button>
        <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={collapseAll}>Collapse all</button>
      </div>
      {groups.map(g => {
        const pKey = `p:${g.projectId}`;
        const open = !closed.has(pKey);
        return (
          <section key={g.projectId} style={{ ...tableCardStyle, overflow: 'hidden' }} aria-label={`${g.projectName} reports`}>
            <button type="button" onClick={() => toggle(pKey)} aria-expanded={open} className="nf-btn" style={groupHeader}>
              {open ? <ChevronDown size={16} aria-hidden="true" /> : <ChevronRight size={16} aria-hidden="true" />}
              <span style={{ fontWeight: 700, color: 'var(--txt)' }}>{g.projectName}</span>
              <span style={{ color: 'var(--txt-dim)', fontSize: 12 }}>{g.count} {g.count === 1 ? 'report' : 'reports'}</span>
            </button>
            {open && g.months.map(m => {
              const mKey = `m:${g.projectId}:${m.key}`;
              const mOpen = !closed.has(mKey);
              return (
                <div key={m.key}>
                  <button type="button" onClick={() => toggle(mKey)} aria-expanded={mOpen} className="nf-btn" style={{ ...groupHeader, paddingLeft: 34, background: 'color-mix(in srgb, var(--txt-dim) 5%, var(--panel))' }}>
                    {mOpen ? <ChevronDown size={14} aria-hidden="true" /> : <ChevronRight size={14} aria-hidden="true" />}
                    <span style={{ fontWeight: 600, color: 'var(--txt-mut)' }}>{monthLabel(m.date)}</span>
                    <span style={{ color: 'var(--txt-dim)', fontSize: 12 }}>{m.rows.length}</span>
                  </button>
                  {mOpen && (
                    <div style={{ overflowX: 'auto' }}>
                      <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
                        <caption className="sr-only">{g.projectName}, {monthLabel(m.date)}</caption>
                        <thead>
                          <tr>
                            <th scope="col" style={tableThStyle}>Date</th>
                            <th scope="col" style={tableThStyle}>POC</th>
                            <th scope="col" style={tableThStyle}>State</th>
                            <th scope="col" style={tableThStyle}>Decided by</th>
                            <th scope="col" style={tableThStyle}>Decision time (IST)</th>
                            <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
                          </tr>
                        </thead>
                        <tbody>
                          {m.rows.map(r => {
                            const label = `${g.projectName} ${formatDay(r.reportDate)}`;
                            return (
                              <tr key={r.id}>
                                <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600, whiteSpace: 'nowrap' }}>{formatDay(r.reportDate)}</td>
                                <td style={tableTdStyle}>{r.pocName}</td>
                                <td style={tableTdStyle}>
                                  <StatePill state={r.state} />
                                  {r.state === 'REJECTED' && r.rejectionComment && (
                                    <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', maxWidth: 280 }}>{r.rejectionComment}</div>
                                  )}
                                </td>
                                <td style={tableTdStyle}>{decidedBy(r)}</td>
                                <td style={{ ...tableTdStyle, whiteSpace: 'nowrap' }}>{formatIst(r.decidedAt)}</td>
                                <td style={{ ...tableTdStyle, whiteSpace: 'nowrap', textAlign: 'right' }}>
                                  <Link to={viewPath(r.id)} className="nf-btn nf-btn--neutral" style={linkBtn} aria-label={`View ${label}`}>View</Link>{' '}
                                  {r.canDecide && (
                                    <><Link to={pmReviewPath(r.id)} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm, ...linkReset }} aria-label={`Review ${label}`}>Review</Link>{' '}</>
                                  )}
                                  <button
                                    type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} disabled={downloading === r.id}
                                    aria-label={`Download ${label} as Excel`} onClick={() => onExcel(r)}
                                  >Download Excel</button>
                                </td>
                              </tr>
                            );
                          })}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              );
            })}
          </section>
        );
      })}
    </div>
  );
}

/* ------------------------------------------------------------------------------------------------- shared bits */

const linkReset: React.CSSProperties = { textDecoration: 'none', display: 'inline-block' };
const linkBtn: React.CSSProperties = { ...btnNeutral, ...btnSm, ...linkReset };
const groupHeader: React.CSSProperties = {
  display: 'flex', alignItems: 'center', gap: 10, width: '100%', padding: '12px 16px', background: 'var(--panel)', border: 'none',
  borderBottom: '1px solid var(--line)', cursor: 'pointer', textAlign: 'left', fontSize: 13.5, color: 'var(--txt)',
};

/** TL, or PM after the report escalated: who decided, with the capacity they decided in. */
function decidedBy(r: ScopedReportRow): string {
  return r.decidedByName ? `${r.decidedByName}${r.decidedByRole ? ` (${r.decidedByRole})` : ''}` : '';
}

function StatePill({ state }: { state: string }) {
  return <span style={statusPillStyle(REPORT_STATE_COLOR[state] ?? 'var(--txt-mut)')}>{REPORT_STATE_LABEL[state] ?? state}</span>;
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
