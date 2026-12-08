import { useState } from 'react';
import { Link } from 'react-router-dom';
import { History } from 'lucide-react';
import { DatePicker } from '../../components/DatePicker';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { ReportRangePresets, RangeDayCount } from '../../components/ReportRangePresets';
import { NotAuthorized } from '../NotAuthorized';
import { useMyStatusHistory, type HistoryFilters, type HistoryState } from '../../api/myStatusHistory';
import { httpStatusOf } from '../../api/statusReport';
import { initialReportRange } from '../../lib/reportDefaultRange';
import { useReportPreset } from '../../lib/useReportPreset';
import { extractError } from '../../lib/extractError';
import { formatDay, formatIst, REPORT_STATE_COLOR, REPORT_STATE_LABEL } from '../../lib/statusReportFormat';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnNeutral, btnPrimary, btnSm, fieldLabelStyle, fieldStyle, selectStyle, statusPillStyle } from '../../lib/uiStyles';

const STATES: { value: HistoryState | ''; label: string }[] = [
  { value: '', label: 'All' }, { value: 'DRAFT', label: 'Draft' }, { value: 'PENDING', label: 'Pending' },
  { value: 'ESCALATED', label: 'Escalated' }, { value: 'APPROVED', label: 'Approved' }, { value: 'REJECTED', label: 'Rejected' },
];

const linkReset: React.CSSProperties = { textDecoration: 'none', display: 'inline-block' };

/**
 * Daily Project Status History (POC): every Daily report the person filed on the projects where they are the POC. Draft opens for editing,
 * Rejected shows Edit and resubmit, everything else opens read-only (with the Excel download) on the same report page, where the server decides
 * what is editable. The server scopes the list (own reports only; 403 for someone who is POC of nothing).
 */
export default function StatusHistoryPage() {
  const [filters, setFilters] = useState<HistoryFilters>(() => ({ project: null, state: '', ...initialReportRange() }));
  const { preset, onPresetSelect, noteRangeEdit } = useReportPreset(({ from, to }) => setFilters(f => ({ ...f, from, to })));
  const hasRange = filters.from !== '' && filters.to !== '';
  const query = useMyStatusHistory(filters, hasRange);

  if (query.isError && httpStatusOf(query.error) === 403) return <NotAuthorized />;
  const data = query.data;
  const rows = hasRange ? data?.rows ?? [] : [];

  function change(next: HistoryFilters) {
    noteRangeEdit(filters, next);
    setFilters(next);
  }
  const set = <K extends keyof HistoryFilters>(k: K, v: HistoryFilters[K]) => change({ ...filters, [k]: v });
  const filtered = filters.project !== null || filters.state !== '';

  return (
    <div>
      <PageHeader title="Daily Project Status History" icon={History} subtitle="Every daily report you have filed, newest first." />
      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
        <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 16px' }}>
          <ReportRangePresets active={preset} onSelect={onPresetSelect} />
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
            <div>
              <label htmlFor="sh-from" style={fieldLabelStyle}>From *</label>
              <DatePicker id="sh-from" inputStyle={fieldStyle} value={filters.from} max={filters.to || undefined} quickNav clearable onChange={v => set('from', v)} />
            </div>
            <div>
              <span style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 8 }}>
                <label htmlFor="sh-to" style={fieldLabelStyle}>To *</label>
                <RangeDayCount from={filters.from} to={filters.to} />
              </span>
              <DatePicker id="sh-to" inputStyle={fieldStyle} value={filters.to} min={filters.from || undefined} quickNav clearable onChange={v => set('to', v)} />
            </div>
            <div>
              <label htmlFor="sh-project" style={fieldLabelStyle}>Project</label>
              <select id="sh-project" value={filters.project ?? ''} style={selectStyle} onChange={e => set('project', e.target.value === '' ? null : Number(e.target.value))}>
                <option value="">All projects</option>
                {(data?.projects ?? []).map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
              </select>
            </div>
            <div>
              <label htmlFor="sh-state" style={fieldLabelStyle}>State</label>
              <select id="sh-state" value={filters.state} style={selectStyle} onChange={e => set('state', e.target.value as HistoryState | '')}>
                {STATES.map(s => <option key={s.value} value={s.value}>{s.label}{s.value && data?.counts[s.value as HistoryState] !== undefined ? ` (${data.counts[s.value as HistoryState]})` : ''}</option>)}
              </select>
            </div>
          </div>
          {filtered && (
            <div style={{ marginTop: 10 }}>
              <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} onClick={() => change({ ...filters, project: null, state: '' })}>Clear filters</button>
            </div>
          )}
        </div>

        {data?.truncated && <div role="note" style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Only the newest reports are shown. Narrow the date range to see the rest.</div>}

        {!hasRange ? (
          <EmptyState title="Pick a date range" hint="Choose both From and To, or one of the presets above." />
        ) : query.isLoading ? (
          <div role="status" aria-label="Loading your reports">
            <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 8 }} />
            <div className="nf-skeleton" style={{ height: 48, borderRadius: 10 }} />
          </div>
        ) : query.isError ? (
          <EmptyState
            title="Couldn't load your reports" hint={extractError(query.error)}
            action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => query.refetch()}>Retry</button>}
          />
        ) : rows.length === 0 ? (
          <EmptyState title="No reports" hint={filtered ? 'None of your reports match these filters.' : 'You have not filed a daily report in this date range.'} />
        ) : (
          <div style={tableCardStyle}>
            <div style={{ overflowX: 'auto' }}>
              <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
                <caption className="sr-only">Your daily status reports</caption>
                <thead>
                  <tr>
                    <th scope="col" style={tableThStyle}>Report date</th>
                    <th scope="col" style={tableThStyle}>Project</th>
                    <th scope="col" style={tableThStyle}>State</th>
                    <th scope="col" style={tableThStyle}>Reviewer</th>
                    <th scope="col" style={tableThStyle}>Decision time (IST)</th>
                    <th scope="col" style={tableThStyle}>Rejection comment</th>
                    <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map(r => {
                    const label = `${r.projectName} ${formatDay(r.reportDate)}`;
                    const to = `/status-report/${r.id}`;
                    return (
                      <tr key={r.id}>
                        <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600, whiteSpace: 'nowrap' }}>{formatDay(r.reportDate)}</td>
                        <td style={tableTdStyle}>{r.projectName}</td>
                        <td style={tableTdStyle}><span style={statusPillStyle(REPORT_STATE_COLOR[r.state])}>{REPORT_STATE_LABEL[r.state]}</span></td>
                        <td style={tableTdStyle}>{r.reviewer ?? ''}</td>
                        <td style={{ ...tableTdStyle, whiteSpace: 'nowrap' }}>{formatIst(r.decidedAt)}</td>
                        <td style={{ ...tableTdStyle, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{r.rejectionComment ?? ''}</td>
                        <td style={{ ...tableTdStyle, whiteSpace: 'nowrap', textAlign: 'right' }}>
                          {r.state === 'DRAFT' && (
                            <Link to={to} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm, ...linkReset }} aria-label={`Edit ${label}`}>Edit</Link>
                          )}
                          {r.state === 'REJECTED' && (
                            <>
                              <Link to={to} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm, ...linkReset }} aria-label={`View ${label}`}>View</Link>{' '}
                              <Link to={to} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm, ...linkReset }} aria-label={`Edit and resubmit ${label}`}>Edit and resubmit</Link>
                            </>
                          )}
                          {r.state !== 'DRAFT' && r.state !== 'REJECTED' && (
                            <Link to={to} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm, ...linkReset }} aria-label={`View ${label}`}>View</Link>
                          )}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
