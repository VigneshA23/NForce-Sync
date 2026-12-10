import { useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { AlertTriangle, ClipboardCheck, Search, X } from 'lucide-react';
import { DateRangeSelector, type QuickRangeMode } from '../../components/DateRangeSelector';
import { EmptyState } from '../../components/EmptyState';
import { FilterDropdown } from '../../components/FilterDropdown';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { extractError } from '../../lib/extractError';
import { fmtInactivity } from '../../lib/eodFormat';
import {
  formatDateRange, formatDateShort, formatIstDateTime, hoursSince, todayISO as localTodayISO, yesterdayISO as localYesterdayISO,
} from '../../lib/date';
import { btnNeutral, btnPrimary, fieldStyle, statusPillStyle, tabBarStyle, tabCountStyle, tabStyle } from '../../lib/uiStyles';
import { MAX_REPORT_SEARCH_LENGTH, httpStatusOf } from '../../api/statusReport';
import { REVIEW_QUEUE_LIMIT, useReviewQueue, type ReviewRowDto, type ReviewState } from '../../api/statusReportReview';
import { ReportDetail, type ReportType } from './ReportDetail';
import { REVIEW_STATE_LABEL, STATE_COLOR, dmy, noticeStyle } from './statusReportUi';

type Tab = 'pending' | 'escalated' | 'approved' | 'rejected' | 'all';

const TAB_STATE: Record<Exclude<Tab, 'all'>, ReviewState> = { pending: 'SUBMITTED', escalated: 'SUBMITTED', approved: 'APPROVED', rejected: 'SENT_BACK' };
/** A pending report the Team Lead did not decide in time (the PM may decide it too). */
const isEscalated = (r: ReviewRowDto) => r.state === 'SUBMITTED' && r.escalated === true;
const STATE_OPTIONS: ReviewState[] = ['SUBMITTED', 'APPROVED', 'SENT_BACK'];
const SEARCH_DELAY_MS = 300;

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
/** "November 2026" from "2026-11-23", without going through Date (no timezone shift). */
const monthOf = (iso: string) => `${MONTHS[Number(iso.slice(5, 7)) - 1] ?? iso.slice(5, 7)} ${iso.slice(0, 4)}`;

/**
 * The one approvals screen for status reports, used by the Team Lead ("Status Report Approvals") and by the Project Manager, Admin and
 * Super Admin ("Report Review"), so all four read and behave the same way, like the EOD Approvals pages: Pending / Approved / Rejected
 * tabs with counts (plus an Escalated tab on the daily and the weekly queue: pending reports the Team Lead let wait, shown with the Team Lead's name), cards showing project, report date, POC, submitted time (IST) and hours waited, an "Escalated to PM" label once the
 * PM may decide too, filters for search, project, date range and (on All reports) state, and an "All reports" tab that lists every
 * submitted report by project, then month, then date (newest first). The server scopes the rows and decides who may decide: the Team
 * Lead (approver) and, once escalated, the PM get Approve / Reject; Admin and Super Admin read only. Drafts never reach this screen.
 * `?report=ID` opens that report; a link from a notification starts on All reports so the report is found in any state.
 */
export function ApprovalsView({ title, subtitle, type = 'daily', headerExtra }: {
  title: string; subtitle: string; type?: ReportType; headerExtra?: React.ReactNode;
}) {
  const [params, setParams] = useSearchParams();
  const parsed = Number(params.get('report'));
  const selected = Number.isInteger(parsed) && parsed > 0 ? parsed : null;
  const weekly = type === 'weekly';

  const [tab, setTab] = useState<Tab>(selected === null ? 'pending' : 'all');
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  const [projects, setProjects] = useState<Set<string>>(new Set());
  const [states, setStates] = useState<Set<string>>(new Set());
  const [range, setRange] = useState<{ from: string; to: string } | null>(null);
  useEffect(() => {
    const t = setTimeout(() => setQ(text.trim()), SEARCH_DELAY_MS);
    return () => clearTimeout(t);
  }, [text]);

  // One request serves every tab: the server filters by the search words and the date range, the tabs and the project / state boxes
  // narrow what it sent, so the three counts always add up to what the person can see with the same filters.
  const queue = useReviewQueue({ state: '', projectId: null, q, type, from: range?.from ?? null, to: range?.to ?? null });

  const rows = useMemo(() => queue.data ?? [], [queue.data]);
  const projectNames = useMemo(() => Array.from(new Set(rows.map(r => r.projectName))).sort((a, b) => a.localeCompare(b)), [rows]);
  const inScope = useMemo(() => rows.filter(r => projects.size === 0 || projects.has(r.projectName)), [rows, projects]);
  const countOf = (s: ReviewState) => inScope.filter(r => r.state === s).length;

  if (queue.isError && httpStatusOf(queue.error) === 403) return <NotAuthorized />;

  const todayISO = localTodayISO();
  const yesterdayISO = localYesterdayISO();
  const dateMode: QuickRangeMode = !range ? 'range'
    : range.from === todayISO && range.to === todayISO ? 'today'
      : range.from === yesterdayISO && range.to === yesterdayISO ? 'yesterday'
        : 'range';
  const dateLabel = !range ? 'All dates'
    : dateMode === 'today' ? `Today, ${formatDateShort(todayISO)}`
      : dateMode === 'yesterday' ? `Yesterday, ${formatDateShort(range.from)}`
        : formatDateRange(range);

  const visible = tab === 'all'
    ? inScope.filter(r => states.size === 0 || states.has(r.state))
    : tab === 'escalated'
      ? inScope.filter(isEscalated)
      : inScope.filter(r => r.state === TAB_STATE[tab]);
  const openRow = selected === null ? undefined : rows.find(r => r.id === selected);
  const open = (id: number) => setParams(weekly ? { report: String(id), type: 'weekly' } : { report: String(id) });
  const capped = rows.length >= REVIEW_QUEUE_LIMIT;
  const filtered = q !== '' || text.trim() !== '' || projects.size > 0 || states.size > 0 || range !== null;
  const clearAll = () => { setText(''); setQ(''); setProjects(new Set()); setStates(new Set()); setRange(null); };
  const toggle = (set: Set<string>, setSet: (s: Set<string>) => void) => (v: string) => {
    const next = new Set(set);
    if (next.has(v)) next.delete(v); else next.add(v);
    setSet(next);
  };

  return (
    <div>
      <PageHeader title={title} subtitle={subtitle} icon={ClipboardCheck} />
      {headerExtra}

      <div role="tablist" style={{ ...tabBarStyle, margin: '18px 0 16px' }}>
        {([
          ['pending', 'Pending', countOf('SUBMITTED')],
          ['escalated', 'Escalated', inScope.filter(isEscalated).length],
          ['approved', 'Approved', countOf('APPROVED')],
          ['rejected', 'Rejected', countOf('SENT_BACK')],
          ['all', 'All reports', inScope.length],
        ] as [Tab, string, number][]).map(([key, label, count]) => (
          <button key={key} type="button" onClick={() => setTab(key)} className="nf-tab" role="tab" aria-selected={tab === key} style={tabStyle(tab === key)}>
            {label}
            <span style={tabCountStyle(tab === key)}>{count}</span>
          </button>
        ))}
      </div>

      {rows.length > 0 && !rows.some(r => r.canDecide) && (
        // Nothing here is this person's to decide (an Admin or Super Admin, or a Project Manager before a report escalates): say so once.
        <div role="note" style={{ ...noticeStyle('var(--info)'), marginBottom: 14 }}>
          View only: you can read these reports, but you are not the approver of any of them. The Team Lead decides a {weekly ? 'weekly' : 'daily'} report, and the Project Manager decides it once it is escalated.
        </div>
      )}

      {capped && (
        <div role="note" style={{ ...noticeStyle('var(--warn)'), marginBottom: 14 }}>
          Showing the first {REVIEW_QUEUE_LIMIT} reports; counts and the project list may be incomplete.
        </div>
      )}

      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center', marginBottom: 14 }}>
        <label style={{ position: 'relative', flex: '1 1 200px', maxWidth: 320 }}>
          <span className="sr-only">Search reports</span>
          <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 10, top: 11, color: 'var(--txt-dim)' }} />
          <input
            type="search" value={text} maxLength={MAX_REPORT_SEARCH_LENGTH} placeholder="Search project or POC…" onChange={e => setText(e.target.value)}
            style={{ ...fieldStyle, width: '100%', paddingLeft: 30, boxSizing: 'border-box' }}
          />
        </label>
        <FilterDropdown label="Project" options={projectNames} selected={projects} onToggle={toggle(projects, setProjects)} onClear={() => setProjects(new Set())} />
        {tab === 'all' && (
          <FilterDropdown
            label="State" options={STATE_OPTIONS} selected={states} onToggle={toggle(states, setStates)} onClear={() => setStates(new Set())}
            getLabel={v => REVIEW_STATE_LABEL[v as ReviewState]}
          />
        )}
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <DateRangeSelector
            mode={dateMode} range={range ?? { from: todayISO, to: todayISO }} todayISO={todayISO} label={dateLabel}
            onSelectQuick={kind => { const d = kind === 'today' ? todayISO : yesterdayISO; setRange({ from: d, to: d }); }}
            onApplyRange={(from, to) => setRange({ from, to })}
            isRefreshing={queue.isFetching && !queue.isLoading}
          />
          {range && (
            <button type="button" onClick={() => setRange(null)} aria-label="Clear date filter" className="nf-btn nf-btn--neutral" style={btnNeutral}>
              <X size={13} aria-hidden="true" /> Clear
            </button>
          )}
        </div>
        {filtered && (
          <button type="button" onClick={clearAll} className="nf-btn nf-btn--neutral" style={btnNeutral}>
            <X size={13} aria-hidden="true" /> Clear filters
          </button>
        )}
      </div>

      <div style={{ display: 'flex', gap: 18, flexWrap: 'wrap', alignItems: 'flex-start' }}>
        <div style={{ flex: '1 1 380px', minWidth: 0 }}>
          <Body queue={queue} visible={visible} tab={tab} selected={selected} onOpen={open} weekly={weekly} filtered={filtered} onClear={clearAll} />
        </div>
        <div style={{ flex: '2 1 520px', minWidth: 0 }}>
          {selected === null
            ? <EmptyState title="Select a report" hint="Open one from the list to read it." />
            : <ReportDetail key={selected} id={selected} canDecide={openRow?.canDecide ?? false} type={type} escalated={openRow?.escalated ?? false} versions={openRow?.versionCount ?? 1} />}
        </div>
      </div>
    </div>
  );
}

function Body({ queue, visible, tab, selected, onOpen, filtered, weekly, onClear }: {
  queue: ReturnType<typeof useReviewQueue>; visible: ReviewRowDto[]; tab: Tab; selected: number | null; onOpen: (id: number) => void; filtered: boolean; weekly: boolean; onClear: () => void;
}) {
  if (queue.isLoading) {
    return (
      <div role="status" aria-label="Loading reports">
        <div className="nf-skeleton" style={{ height: 84, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 84, borderRadius: 10 }} />
      </div>
    );
  }
  if (queue.isError || !queue.data) {
    return (
      <EmptyState
        title="Couldn't load the reports" hint={extractError(queue.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => queue.refetch()}>Retry</button>}
      />
    );
  }
  if (visible.length === 0) {
    if (filtered) {
      return (
        <EmptyState
          title="No reports match" hint="Clear the filters to view all reports."
          action={<button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} onClick={onClear}><X size={13} aria-hidden="true" /> Clear filters</button>}
        />
      );
    }
    if (tab === 'pending') return <EmptyState title="You're all caught up" hint={`No ${weekly ? 'weekly' : 'daily'} reports are waiting for your approval.`} />;
    if (tab === 'escalated') return <EmptyState title="No escalated reports" hint="Reports the Team Lead did not decide in time will appear here." />;
    if (tab === 'approved') return <EmptyState title="Nothing approved yet" hint="Reports you approve will appear here." />;
    if (tab === 'rejected') return <EmptyState title="Nothing rejected yet" hint="Reports you reject will appear here with the reason given." />;
    return <EmptyState title="No reports yet" hint={`Submitted ${weekly ? 'weekly' : 'daily'} reports of your projects will appear here.`} />;
  }
  return tab === 'all' ? <AllReports rows={visible} selected={selected} onOpen={onOpen} /> : <Cards rows={visible} tab={tab} selected={selected} onOpen={onOpen} />;
}

/** "26-11-2026" for a daily report; "23-11-2026 to 27-11-2026" for a weekly one (its Monday to its Friday). */
const periodText = (r: ReviewRowDto) => (r.reportType === 'WEEKLY' && r.periodStart && r.periodDate
  ? `${dmy(r.periodStart)} to ${dmy(r.periodDate)}` : r.periodDate ? dmy(r.periodDate) : '—');

const cardStyle = (active: boolean): React.CSSProperties => ({
  width: '100%', textAlign: 'left', cursor: 'pointer', fontFamily: 'inherit', color: 'var(--txt)',
  background: active ? 'color-mix(in srgb, var(--brand) 10%, var(--panel))' : 'var(--panel)',
  border: `1px solid ${active ? 'var(--brand-bright)' : 'var(--line)'}`, borderRadius: 10, padding: '12px 14px',
});

function Cards({ rows, tab, selected, onOpen }: { rows: ReviewRowDto[]; tab: Tab; selected: number | null; onOpen: (id: number) => void }) {
  return (
    <ul aria-label="Reports" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 8 }}>
      {rows.map(r => {
        const waited = r.state === 'SUBMITTED' ? hoursSince(r.submittedAt) : null;
        return (
          <li key={r.id}>
            <button type="button" onClick={() => onOpen(r.id)} aria-current={selected === r.id ? 'true' : undefined} style={cardStyle(selected === r.id)}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, alignItems: 'flex-start' }}>
                <span style={{ fontSize: 13.5, fontWeight: 600, overflowWrap: 'anywhere' }}>{r.projectName}</span>
                <span style={{ display: 'inline-flex', gap: 6, alignItems: 'center', flexShrink: 0 }}>
                  {(r.versionCount ?? 1) > 1 && <span style={statusPillStyle('var(--info)')}>Version {r.versionCount}</span>}
                  <span style={statusPillStyle(STATE_COLOR[r.state])}>{REVIEW_STATE_LABEL[r.state]}</span>
                </span>
              </div>
              <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)' }}>
                {r.reportType === 'WEEKLY' ? 'Week' : 'Report date'} {periodText(r)} · POC {r.ownerName}
              </div>
              {r.submittedAt && (
                <div style={{ marginTop: 2, fontSize: 12, color: 'var(--txt-mut)' }}>
                  Submitted {formatIstDateTime(r.submittedAt)}{waited !== null ? ` · Waiting ${fmtInactivity(waited)}` : ''}
                </div>
              )}
              {tab !== 'pending' && r.decidedByName && (
                <div style={{ marginTop: 2, fontSize: 12, color: 'var(--txt-mut)' }}>
                  {r.state === 'APPROVED' ? 'Approved' : 'Rejected'} by {r.decidedByName}{r.decidedAt ? ` · ${formatIstDateTime(r.decidedAt)}` : ''}
                </div>
              )}
              {r.state === 'SUBMITTED' && r.escalated && (
                <div style={{ marginTop: 6, display: 'inline-flex', alignItems: 'center', gap: 4, fontSize: 12, fontWeight: 600, color: 'var(--warn)' }}>
                  <AlertTriangle size={13} aria-hidden="true" /> Escalated to PM{r.approverName ? ` · Team Lead ${r.approverName}` : ''}
                </div>
              )}
            </button>
          </li>
        );
      })}
    </ul>
  );
}

/** Project, then month, then date, newest first (the server already sends the days newest first; this keeps that order inside each group). */
function AllReports({ rows, selected, onOpen }: { rows: ReviewRowDto[]; selected: number | null; onOpen: (id: number) => void }) {
  const byProject = new Map<string, ReviewRowDto[]>();
  for (const r of rows) byProject.set(r.projectName, [...(byProject.get(r.projectName) ?? []), r]);
  const projects = Array.from(byProject.entries()).sort(([a], [b]) => a.localeCompare(b));
  return (
    <div aria-label="All reports" style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      {projects.map(([name, list]) => {
        const byMonth = new Map<string, ReviewRowDto[]>();
        for (const r of [...list].sort((a, b) => (b.periodDate ?? '').localeCompare(a.periodDate ?? '') || b.id - a.id)) {
          const key = r.periodDate ? monthOf(r.periodDate) : 'No date';
          byMonth.set(key, [...(byMonth.get(key) ?? []), r]);
        }
        return (
          <section key={name} aria-label={name}>
            <h3 style={{ margin: '0 0 8px', fontSize: 14, fontWeight: 700, color: 'var(--txt)' }}>{name}</h3>
            {Array.from(byMonth.entries()).map(([month, monthRows]) => (
              <div key={month} style={{ marginBottom: 10 }}>
                <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt-mut)', margin: '0 0 6px' }}>{month}</div>
                <ul aria-label={`${name} ${month}`} style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 6 }}>
                  {monthRows.map(r => (
                    <li key={r.id}>
                      <button type="button" onClick={() => onOpen(r.id)} aria-current={selected === r.id ? 'true' : undefined} style={{ ...cardStyle(selected === r.id), padding: '8px 12px' }}>
                        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, alignItems: 'center' }}>
                          <span style={{ fontSize: 13, fontWeight: 600 }}>{periodText(r)}</span>
                          <span style={statusPillStyle(STATE_COLOR[r.state])}>{REVIEW_STATE_LABEL[r.state]}</span>
                        </div>
                        <div style={{ marginTop: 2, fontSize: 12, color: 'var(--txt-mut)' }}>
                          POC {r.ownerName}
                          {(r.versionCount ?? 1) > 1 ? ` · Version ${r.versionCount}` : ''}
                          {r.decidedByName ? ` · ${r.state === 'APPROVED' ? 'Approved' : 'Rejected'} by ${r.decidedByName}` : ''}
                          {r.state === 'SUBMITTED' ? (r.escalated ? ' · Escalated to PM' : ' · Awaiting decision') : ''}
                        </div>
                      </button>
                    </li>
                  ))}
                </ul>
              </div>
            ))}
          </section>
        );
      })}
    </div>
  );
}
