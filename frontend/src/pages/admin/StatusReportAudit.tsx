import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  AlertTriangle, CheckCircle2, ChevronDown, ChevronUp, ChevronsUpDown, CircleSlash, ListChecks, MoreHorizontal, RefreshCw, ShieldAlert,
  Undo2, UserCog, UserPlus, X, Send, FilePlus, Copy,
} from 'lucide-react';
import { Card, KpiCard } from '../../components/KpiCard';
import { Avatar, avatarColor } from '../../components/BlockerThread';
import { DatePicker } from '../../components/DatePicker';
import { Pagination } from '../../components/Pagination';
import { GlobalLoader } from '../../components/GlobalLoader';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import {
  getStatusAuditSummary, listStatusAudit,
  type StatusAuditAction, type StatusAuditEntry, type StatusAuditFilters, type StatusAuditType,
} from '../../api/adminStatusReportAudit';
import { formatAuditDate } from '../../lib/auditLog';
import { reportDateOf } from '../../lib/statusReportAudit';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnNeutral, btnPrimary, btnSecondary, btnSm, fieldStyle, selectStyle, statusPillStyle } from '../../lib/uiStyles';

const PAGE_SIZE = 8;

/** What each action is called and coloured (the Audit Log's palette). */
const ACTIONS: { key: StatusAuditAction; label: string; color: string; filter: boolean }[] = [
  { key: 'POC_ASSIGNED', label: 'POC assigned', color: '#4C8DD6', filter: true },
  { key: 'CREATE',       label: 'Create report', color: '#6C7BE0', filter: true },
  { key: 'CLONE',        label: 'Clone report',  color: '#3FB6C9', filter: true },
  { key: 'SUBMIT',       label: 'Submit',      color: '#E0A93B', filter: true },
  { key: 'RESUBMIT',     label: 'Resubmit',     color: '#E0A93B', filter: true },
  { key: 'APPROVE',      label: 'Approve',      color: '#2FB67C', filter: true },
  { key: 'REJECT',       label: 'Reject',       color: '#E4373D', filter: true },
  { key: 'ESCALATE',     label: 'Escalate',     color: '#E89024', filter: true },
  { key: 'WITHDRAW',     label: 'Withdraw',     color: '#8A94A6', filter: true },
  { key: 'CLARIFICATION', label: 'Clarification', color: '#C9A227', filter: true },
  { key: 'OTHER',        label: 'Other',        color: '#9B6DFF', filter: true },
];
const ACTION_BY_KEY = new Map(ACTIONS.map(a => [a.key, a]));

type DateRangePreset = '' | '7' | '30' | '90' | 'custom';

interface DraftFilters {
  type: string;
  project: string;
  action: string;
  actorName: string;
  rangePreset: DateRangePreset;
  customFrom: string; // yyyy-MM-dd
  customTo: string;   // yyyy-MM-dd
}

const EMPTY_DRAFT: DraftFilters = { type: '', project: '', action: '', actorName: '', rangePreset: '', customFrom: '', customTo: '' };

/** A draft filter set as the query the server understands (a preset becomes a concrete from-instant). */
function resolveFilters(d: DraftFilters): StatusAuditFilters {
  let from: string | undefined;
  let to: string | undefined;
  if (d.rangePreset === 'custom') {
    from = d.customFrom ? `${d.customFrom}T00:00:00Z` : undefined;
    to = d.customTo ? `${d.customTo}T23:59:59Z` : undefined;
  } else if (d.rangePreset) {
    const since = new Date();
    since.setDate(since.getDate() - Number(d.rangePreset));
    from = since.toISOString();
  }
  return {
    type: (d.type || undefined) as StatusAuditType | undefined,
    project: d.project ? Number(d.project) : undefined,
    action: (d.action || undefined) as StatusAuditAction | undefined,
    actorName: d.actorName.trim() || undefined,
    from, to,
  };
}

function ActionPill({ action }: { action: StatusAuditAction }) {
  const a = ACTION_BY_KEY.get(action) ?? ACTION_BY_KEY.get('OTHER')!;
  return <span style={statusPillStyle(a.color)}>{a.label}</span>;
}

function ActorCell({ entry }: { entry: StatusAuditEntry }) {
  const name = entry.actorName ?? 'System';
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
      <Avatar name={name} bg={avatarColor(name)} size={26} />
      <div style={{ minWidth: 0 }}>
        <div style={{ fontSize: 12.5, color: 'var(--txt)', fontWeight: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{name}</div>
        {entry.actorRole && <div style={{ fontSize: 10.5, color: 'var(--txt-dim)' }}>{entry.actorRole}</div>}
      </div>
    </div>
  );
}

function DetailField({ label, value }: { label: string; value: React.ReactNode }) {
  return (
    <div>
      <div style={{ fontSize: 10.5, color: 'var(--txt-dim)', marginBottom: 2 }}>{label}</div>
      <div style={{ fontSize: 12.5, color: 'var(--txt)', overflowWrap: 'anywhere' }}>{value}</div>
    </div>
  );
}

function DetailDrawer({ entry, onClose }: { entry: StatusAuditEntry; onClose: () => void }) {
  const a = ACTION_BY_KEY.get(entry.action) ?? ACTION_BY_KEY.get('OTHER')!;
  const actorName = entry.actorName ?? 'System';
  return (
    <div style={{ position: 'sticky', top: 72 }}>
      <Card style={{ padding: 0, display: 'flex', flexDirection: 'column', maxHeight: 'calc(100vh - 88px)', overflow: 'hidden', width: 320 }}>
        <div style={{ padding: '14px 18px', borderBottom: '1px solid var(--line)', flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={statusPillStyle(a.color)}>{a.label}</span>
          <button onClick={onClose} aria-label="Close detail" style={{ background: 'none', border: 'none', color: 'var(--txt-dim)', cursor: 'pointer', display: 'flex', padding: 2 }}>
            <X size={16} aria-hidden="true" />
          </button>
        </div>
        <div style={{ padding: '14px 18px 18px', overflowY: 'auto', flex: 1, minHeight: 0 }}>
          <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)', marginBottom: 2 }}>{entry.projectName}</div>
          <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginBottom: 14 }}>{formatAuditDate(entry.at)}</div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 16, padding: '10px 12px', background: 'var(--shell)', border: '1px solid var(--line)', borderRadius: 8 }}>
            <Avatar name={actorName} bg={avatarColor(actorName)} size={30} />
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{actorName}</div>
              {entry.actorRole && <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>{entry.actorRole}</div>}
            </div>
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '10px 12px' }}>
            <DetailField label="Project" value={entry.projectName ?? '—'} />
            <DetailField label={entry.reportType === 'EOD' ? 'EOD date' : 'Report date'} value={reportDateOf(entry)} />
            <DetailField label="Record" value={entry.reportType === 'EOD' ? 'EOD entry' : entry.reportType === 'WEEKLY' ? 'Weekly status report' : entry.reportType === 'DAILY' ? 'Daily status report' : '—'} />
            <DetailField label="Report ID" value={entry.reportType === 'EOD' ? '—' : entry.reportId ?? '—'} />
            <DetailField label="Action" value={a.label} />
            <DetailField label="Recorded as" value={entry.rawAction} />
          </div>
          <div style={{ marginTop: 10 }}><DetailField label="Details" value={entry.details || '—'} /></div>
        </div>
        <div style={{ padding: '10px 18px', borderTop: '1px solid var(--line)', flexShrink: 0, fontSize: 10.5, color: 'var(--txt-dim)' }}>
          This record is read-only and cannot be edited or deleted.
        </div>
      </Card>
    </div>
  );
}

/**
 * Admin / Super Admin: every Status Report action in one read-only trail (POC assignment, submit, resubmit, approve, reject, escalation),
 * with the actor, the project, the report date and the exact time. Laid out like the Audit Log page on purpose.
 */
export default function StatusReportAudit() {
  const [page, setPage] = useState(0);
  const [sort, setSort] = useState<'asc' | 'desc'>('desc');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [draft, setDraft] = useState<DraftFilters>(EMPTY_DRAFT);
  const [applied, setApplied] = useState<DraftFilters>(EMPTY_DRAFT);

  const resolved = useMemo(() => resolveFilters(applied), [applied]);

  const { data, isPending, isError, refetch } = useQuery({
    queryKey: ['admin', 'status-report-audit', resolved, page, sort],
    queryFn: () => listStatusAudit({ ...resolved, page, size: PAGE_SIZE, sort }),
    placeholderData: prev => prev,
  });
  const { data: summary } = useQuery({
    queryKey: ['admin', 'status-report-audit-summary', resolved],
    queryFn: () => getStatusAuditSummary(resolved),
  });

  const selectedEntry = data?.content.find(e => e.id === selectedId) ?? null;

  const applyFilters = () => { setApplied(draft); setPage(0); };
  const clearFilters = () => { setDraft(EMPTY_DRAFT); setApplied(EMPTY_DRAFT); setPage(0); };

  const kpis: { key: string; label: string; value: number; accent: string; icon: React.ReactNode }[] = summary ? [
    { key: 'total',     label: 'Total Logs',   value: summary.total,       accent: 'var(--txt)', icon: <ListChecks size={17} aria-hidden="true" /> },
    { key: 'poc',       label: 'POC assigned', value: summary.pocAssigned, accent: '#4C8DD6',    icon: <UserPlus size={17} aria-hidden="true" /> },
    { key: 'created',   label: 'Created',      value: summary.created,     accent: '#6C7BE0',    icon: <FilePlus size={17} aria-hidden="true" /> },
    { key: 'cloned',    label: 'Cloned',       value: summary.cloned,      accent: '#3FB6C9',    icon: <Copy size={17} aria-hidden="true" /> },
    { key: 'submitted', label: 'Submitted',    value: summary.submitted,   accent: '#E0A93B',    icon: <Send size={17} aria-hidden="true" /> },
    { key: 'withdrawn', label: 'Withdrawn',    value: summary.withdrawn,   accent: '#8A94A6',    icon: <Undo2 size={17} aria-hidden="true" /> },
    { key: 'approved',  label: 'Approved',     value: summary.approved,    accent: '#2FB67C',    icon: <CheckCircle2 size={17} aria-hidden="true" /> },
    { key: 'rejected',  label: 'Rejected',     value: summary.rejected,    accent: '#E4373D',    icon: <CircleSlash size={17} aria-hidden="true" /> },
    { key: 'escalated', label: 'Escalated',    value: summary.escalated,   accent: '#E89024',    icon: <ShieldAlert size={17} aria-hidden="true" /> },
    { key: 'other',     label: 'Other',        value: summary.other,       accent: '#9B6DFF',    icon: <MoreHorizontal size={17} aria-hidden="true" /> },
  ] : [];

  return (
    <div style={{ display: 'grid', gridTemplateColumns: selectedEntry ? '1fr 320px' : '1fr', gap: 16, alignItems: 'start' }}>
      <div style={{ minWidth: 0 }}>
        <PageHeader
          title="Status Report Audit"
          subtitle="Every status-report and EOD action — POC assignment, submit, resubmit, approve, reject, clarification and escalation — so decisions are traceable."
        />

        {summary && (
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(8, 1fr)', gap: 10, marginBottom: 16 }}>
            {kpis.map(k => <KpiCard key={k.key} icon={k.icon} label={k.label} value={k.value} accent={k.accent} />)}
          </div>
        )}

        {isPending && <GlobalLoader fullScreen={false} compact label="Loading status report audit..." />}

        <div style={{
          display: 'flex', gap: 10, flexWrap: 'wrap', marginBottom: 16, alignItems: 'flex-end',
          padding: '14px 16px', background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10,
        }}>
          <div>
            <label style={labelStyle} htmlFor="sra-type">Type</label>
            <select id="sra-type" value={draft.type} onChange={e => setDraft(d => ({ ...d, type: e.target.value }))} style={filterSelectStyle}>
              <option value="">All</option>
              <option value="STATUS_REPORT">Status Reports</option>
              <option value="EOD">EOD</option>
            </select>
          </div>
          <div>
            <label style={labelStyle} htmlFor="sra-project">Project</label>
            <select id="sra-project" value={draft.project} onChange={e => setDraft(d => ({ ...d, project: e.target.value }))} style={filterSelectStyle}>
              <option value="">All Projects</option>
              {(data?.projects ?? []).map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
            </select>
          </div>
          <div>
            <label style={labelStyle} htmlFor="sra-action">Action</label>
            <select id="sra-action" value={draft.action} onChange={e => setDraft(d => ({ ...d, action: e.target.value }))} style={filterSelectStyle}>
              <option value="">All Actions</option>
              {ACTIONS.filter(a => a.filter).map(a => <option key={a.key} value={a.key}>{a.label}</option>)}
            </select>
          </div>
          <div>
            <label style={labelStyle} htmlFor="sra-actor">Actor Name</label>
            <input
              id="sra-actor" type="text" placeholder="Enter user name" value={draft.actorName}
              onChange={e => setDraft(d => ({ ...d, actorName: e.target.value }))} style={{ ...filterInputStyle, minWidth: 160 }}
            />
          </div>
          <div>
            <label style={labelStyle} htmlFor="sra-range">Date Range</label>
            <select id="sra-range" value={draft.rangePreset} onChange={e => setDraft(d => ({ ...d, rangePreset: e.target.value as DateRangePreset }))} style={filterSelectStyle}>
              <option value="">All time</option>
              <option value="7">Last 7 days</option>
              <option value="30">Last 30 days</option>
              <option value="90">Last 90 days</option>
              <option value="custom">Custom range</option>
            </select>
          </div>
          {draft.rangePreset === 'custom' && (
            <>
              <div>
                <label style={labelStyle}>From</label>
                <DatePicker value={draft.customFrom} onChange={v => setDraft(d => ({ ...d, customFrom: v }))} clearable inputStyle={filterInputStyle} />
              </div>
              <div>
                <label style={labelStyle}>To</label>
                <DatePicker value={draft.customTo} onChange={v => setDraft(d => ({ ...d, customTo: v }))} clearable inputStyle={filterInputStyle} />
              </div>
            </>
          )}
          <button onClick={clearFilters} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, height: 42 }}>Clear Filters</button>
          <button onClick={applyFilters} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, height: 42 }}>Apply Filters</button>
        </div>

        <div style={tableCardStyle}>
          {isPending && (
            <div style={{ padding: '20px 16px', display: 'flex', flexDirection: 'column', gap: 12 }}>
              {[...Array(8)].map((_, i) => <div key={i} className="skeleton" style={{ height: 44, borderRadius: 6 }} />)}
            </div>
          )}

          {isError && (
            <div style={{ padding: '40px 20px', textAlign: 'center' }}>
              <div style={{ fontSize: 13, color: 'var(--risk)', marginBottom: 12 }}>Failed to load the status report audit.</div>
              <button onClick={() => void refetch()} className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, ...btnSm }}>
                <RefreshCw size={13} aria-hidden="true" /> Retry
              </button>
            </div>
          )}

          {data && (
            <div style={{ overflowX: 'auto' }}>
              <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse', minWidth: 900 }}>
                <thead>
                  <tr style={{ background: 'var(--raised)', borderBottom: '1px solid var(--line)' }}>
                    <th style={tableThStyle}>
                      <button
                        onClick={() => { setSort(s => (s === 'desc' ? 'asc' : 'desc')); setPage(0); }}
                        style={{ display: 'inline-flex', alignItems: 'center', gap: 4, background: 'none', border: 'none', padding: 0, color: 'inherit', font: 'inherit', cursor: 'pointer', textTransform: 'inherit', letterSpacing: 'inherit' }}
                      >
                        Timestamp <ChevronsUpDown size={11} aria-hidden="true" />
                      </button>
                    </th>
                    <th style={tableThStyle}>Actor</th>
                    <th style={tableThStyle}>Action</th>
                    <th style={tableThStyle}>Project</th>
                    <th style={tableThStyle}>Report Date</th>
                    <th style={tableThStyle}>Details</th>
                    <th style={tableThStyle}></th>
                  </tr>
                </thead>
                <tbody>
                  {data.content.length === 0 ? (
                    <tr>
                      <td colSpan={7} style={{ padding: 16 }}>
                        <EmptyState icon={ListChecks} title="No status report activity matches your filters." hint="Try clearing the filters." />
                      </td>
                    </tr>
                  ) : data.content.map(entry => {
                    const selected = entry.id === selectedId;
                    return (
                      <tr
                        key={entry.id}
                        onClick={() => setSelectedId(id => (id === entry.id ? null : entry.id))}
                        style={{ borderBottom: '1px solid var(--line)', cursor: 'pointer', background: selected ? 'color-mix(in srgb, var(--brand) 8%, transparent)' : undefined }}
                      >
                        <td style={tdStyle}><span style={{ fontSize: 11, color: 'var(--txt-dim)', whiteSpace: 'nowrap' }}>{formatAuditDate(entry.at)}</span></td>
                        <td style={tdStyle}><ActorCell entry={entry} /></td>
                        <td style={tdStyle}><ActionPill action={entry.action} /></td>
                        <td style={tdStyle}>
                          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12.5, color: 'var(--txt)' }}>
                            {entry.action === 'ESCALATE' ? <AlertTriangle size={13} aria-hidden="true" style={{ color: 'var(--txt-dim)', flexShrink: 0 }} />
                              : <UserCog size={13} aria-hidden="true" style={{ color: 'var(--txt-dim)', flexShrink: 0 }} />}
                            {entry.projectName ?? '—'}
                          </span>
                        </td>
                        <td style={tdStyle}><span style={{ fontSize: 11.5, color: 'var(--txt-dim)', whiteSpace: 'nowrap' }}>{reportDateOf(entry)}</span></td>
                        <td style={{ ...tdStyle, maxWidth: 260 }}>
                          <span style={{ fontSize: 12, color: 'var(--txt-mut)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', display: 'block' }} title={entry.details ?? ''}>
                            {entry.details || '—'}
                          </span>
                        </td>
                        <td style={{ ...tdStyle, textAlign: 'right' }}>
                          {selected ? <ChevronUp size={14} aria-hidden="true" style={{ color: 'var(--txt-dim)' }} /> : <ChevronDown size={14} aria-hidden="true" style={{ color: 'var(--txt-dim)' }} />}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}

          {data && data.totalPages > 1 && (
            <Pagination
              page={data.number + 1} totalPages={data.totalPages} totalItems={data.totalElements} pageSize={data.size}
              onPageChange={p => setPage(p - 1)} itemLabel="logs" style={{ padding: '12px 16px' }}
            />
          )}
        </div>
      </div>

      {selectedEntry && <DetailDrawer entry={selectedEntry} onClose={() => setSelectedId(null)} />}
    </div>
  );
}

const labelStyle: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 550, color: 'var(--txt-dim)', marginBottom: 4, letterSpacing: '0.04em' };
const filterSelectStyle: React.CSSProperties = { ...selectStyle, width: 'auto', minWidth: 150 };
const filterInputStyle: React.CSSProperties = { ...fieldStyle, width: 'auto' };
const tdStyle: React.CSSProperties = { ...tableTdStyle, verticalAlign: 'top' };
