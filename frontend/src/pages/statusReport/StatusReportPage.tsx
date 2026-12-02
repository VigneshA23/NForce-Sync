import { Fragment, useEffect, useState } from 'react';
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import { ClipboardList, Plus, Search } from 'lucide-react';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { ReportMonthCalendar } from './ReportMonthCalendar';
import { NewWeeklyButton, WeeklyTab } from './WeeklyTab';
import { useWeeklyBoard } from '../../api/statusReportWeekly';
import {
  MAX_REPORT_SEARCH_LENGTH, downloadReportExcel, httpStatusOf, useCopyReport, useStatusReportBoard, useStatusReportList,
  type BoardDto, type ProjectStripDto, type ReportRowDto,
} from '../../api/statusReport';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import {
  btnPrimary, btnSm, fieldStyle, selectStyle, statusPillStyle, tabBarStyle, tabCountStyle, tabStyle, viewAllLinkStyle,
} from '../../lib/uiStyles';
import {
  COUNTER_COLOR, COUNTER_LABEL, COUNTER_ORDER, DAY_COLORS, DAY_LABEL, DAY_ORDER, STAGE_COLOR, STAGE_LABEL,
  newReportPath, reportPath, stageOf,
} from './statusReportUi';

type TabKey = 'daily' | 'weekly' | 'release' | 'qbr';
const TABS: { key: TabKey; label: string; soon: boolean }[] = [
  { key: 'daily', label: 'Daily', soon: false },
  { key: 'weekly', label: 'Weekly', soon: false },
  { key: 'release', label: 'Release', soon: true },
  { key: 'qbr', label: 'QBR', soon: true },
];

/** The search box waits for a pause in typing before asking the server. */
const SEARCH_DELAY_MS = 300;

/**
 * "Status Report" (native, Daily first). Everything the server sends is shown as plain text (React text nodes, never markup).
 * The server is the authority: a 403 on the board or the list means "not a filing POC" and shows the ordinary not-authorized page.
 * "View" and "New daily report" lead to a placeholder page until the editor exists.
 */
export default function StatusReportPage() {
  const board = useStatusReportBoard();
  // A notice about your own report links to /status-report?report=ID: open that report (only a plain positive whole number counts).
  const [params] = useSearchParams();
  // ?tab=weekly opens the Weekly tab (the weekly form's "Back" link uses it); anything else is Daily.
  const [tab, setTab] = useState<TabKey>(params.get('tab') === 'weekly' ? 'weekly' : 'daily');
  // The weekly board is only asked for while the Weekly tab is open (it feeds the header button and the tab's own content).
  const weeklyBoard = useWeeklyBoard(tab === 'weekly');
  const linked = params.get('report');
  if (linked !== null && /^[1-9]\d{0,17}$/.test(linked)) return <Navigate to={reportPath(Number(linked))} replace />;

  if (board.isError && httpStatusOf(board.error) === 403) return <NotAuthorized />;

  const only = board.data?.projects.length === 1 ? board.data.projects[0].projectId : undefined;

  return (
    <div>
      <PageHeader
        title="Status Report"
        subtitle="File and follow your project's status reports."
        icon={ClipboardList}
        actions={tab === 'weekly' ? <NewWeeklyButton board={weeklyBoard.data} /> : board.data ? (
          <Link to={newReportPath(only)} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, textDecoration: 'none', display: 'inline-flex', alignItems: 'center', gap: 6 }}>
            <Plus size={14} aria-hidden="true" /> New daily report
          </Link>
        ) : undefined}
      />
      <div role="tablist" aria-label="Report type" style={{ ...tabBarStyle, marginTop: 18 }}>
        {TABS.map(t => (
          <button
            key={t.key}
            type="button"
            role="tab"
            id={`sr-tab-${t.key}`}
            aria-selected={tab === t.key}
            aria-controls="sr-panel"
            className="nf-tab"
            style={tabStyle(tab === t.key)}
            onClick={() => setTab(t.key)}
          >
            {t.label}
            {t.soon && <span style={tabCountStyle(false)}>Soon</span>}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="sr-panel" aria-labelledby={`sr-tab-${tab}`} style={{ marginTop: 18 }}>
        {tab === 'daily'
          ? <DailyTab board={board} />
          : tab === 'weekly'
            ? <WeeklyTab />
            : <EmptyState title={`${TABS.find(t => t.key === tab)!.label} reports are coming soon`} hint="Only Daily and Weekly reports can be filed for now." />}
      </div>
    </div>
  );
}

function DailyTab({ board }: { board: ReturnType<typeof useStatusReportBoard> }) {
  if (board.isLoading) {
    return (
      <div role="status" aria-label="Loading status reports">
        <div className="nf-skeleton" style={{ height: 64, borderRadius: 10, marginBottom: 10 }} />
        <div className="nf-skeleton" style={{ height: 110, borderRadius: 10, marginBottom: 10 }} />
        <div className="nf-skeleton" style={{ height: 160, borderRadius: 10 }} />
      </div>
    );
  }
  if (board.isError || !board.data) {
    return (
      <EmptyState
        title="Couldn't load your status reports"
        hint={extractError(board.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => board.refetch()}>Retry</button>}
      />
    );
  }
  return <Daily data={board.data} />;
}

function Daily({ data }: { data: BoardDto }) {
  const [projectId, setProjectId] = useState<number | null>(null);
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  useEffect(() => {
    const t = setTimeout(() => setQ(text.trim()), SEARCH_DELAY_MS);
    return () => clearTimeout(t);
  }, [text]);

  const list = useStatusReportList(projectId, q);
  if (list.isError && httpStatusOf(list.error) === 403) return <NotAuthorized />;
  const fileable = new Set(data.projects.filter(p => p.canFile).map(p => p.projectId));

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <Counters counts={data.counts} />
      {!data.workingDay && (
        <div role="note" style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>Today is not a working day, so nothing is due.</div>
      )}
      {data.projects.length === 0
        ? <EmptyState title="No projects to file for" hint="Projects you file status reports for will appear here." />
        : <CalendarCard projects={data.projects} today={data.today} />}
      <Legend />

      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
        <label style={{ position: 'relative', flex: '1 1 240px', maxWidth: 360 }}>
          <span className="sr-only">Search reports</span>
          <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 10, top: 11, color: 'var(--txt-dim)' }} />
          <input
            type="search"
            value={text}
            maxLength={MAX_REPORT_SEARCH_LENGTH}
            placeholder="Search reports"
            onChange={e => setText(e.target.value)}
            style={{ ...fieldStyle, width: '100%', paddingLeft: 30, boxSizing: 'border-box' }}
          />
        </label>
        {data.projects.length > 1 && (
          <label>
            <span className="sr-only">Project</span>
            <select
              value={projectId ?? ''}
              onChange={e => setProjectId(e.target.value === '' ? null : Number(e.target.value))}
              style={selectStyle}
            >
              <option value="">All projects</option>
              {data.projects.map(p => <option key={p.projectId} value={p.projectId}>{p.projectName}</option>)}
            </select>
          </label>
        )}
      </div>

      <Reports list={list} fileable={fileable} searching={q !== ''} />
    </div>
  );
}

function Counters({ counts }: { counts: BoardDto['counts'] }) {
  return (
    <div role="group" aria-label="Your reports by state" style={{ display: 'flex', gap: 12, flexWrap: 'wrap' }}>
      {COUNTER_ORDER.map(s => (
        <div
          key={s}
          data-counter={s}
          style={{ flex: '1 1 150px', background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '12px 16px' }}
        >
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{COUNTER_LABEL[s]}</div>
          <div style={{ fontSize: 24, fontWeight: 700, color: COUNTER_COLOR[s], fontVariantNumeric: 'tabular-nums' }}>{counts[s] ?? 0}</div>
        </div>
      ))}
    </div>
  );
}

/**
 * The day calendar of the projects the person files for: one project at a time (a selector when there are several), as a month
 * calendar like My Dashboard's. A POC of one project sees no selector.
 */
function CalendarCard({ projects, today }: { projects: ProjectStripDto[]; today: string }) {
  const [projectId, setProjectId] = useState<number>(projects[0].projectId);
  const strip = projects.find(p => p.projectId === projectId) ?? projects[0];
  return (
    <section aria-label={`Calendar of ${strip.projectName}`} style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 16px' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap', marginBottom: 14 }}>
        {projects.length > 1 ? (
          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 8, fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
            Calendar project
            <select value={strip.projectId} onChange={e => setProjectId(Number(e.target.value))} style={selectStyle}>
              {projects.map(p => <option key={p.projectId} value={p.projectId}>{p.projectName}</option>)}
            </select>
          </label>
        ) : (
          <h2 style={{ margin: 0, fontSize: 14, fontWeight: 600, color: 'var(--txt)' }}>{strip.projectName}</h2>
        )}
        {strip.nextRequired && (
          <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>Next report needed for {strip.nextRequired}</span>
        )}
      </div>
      {strip.days.length === 0
        ? <div style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>Reporting for this project has not started yet.</div>
        : <ReportMonthCalendar key={strip.projectId} strip={strip} today={today} />}
    </section>
  );
}


function Legend() {
  return (
    <ul aria-label="What the colours mean" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexWrap: 'wrap', gap: '6px 14px' }}>
      {DAY_ORDER.map(s => (
        <li key={s} style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
          <span aria-hidden="true" style={{ width: 12, height: 12, borderRadius: 3, background: DAY_COLORS[s].background, border: `1px solid ${DAY_COLORS[s].border === 'transparent' ? 'var(--line2)' : DAY_COLORS[s].border}` }} />
          {DAY_LABEL[s]}
        </li>
      ))}
    </ul>
  );
}

function Reports({ list, fileable, searching }: { list: ReturnType<typeof useStatusReportList>; fileable: Set<number>; searching: boolean }) {
  const navigate = useNavigate();
  const copy = useCopyReport();
  const [downloadingId, setDownloadingId] = useState<number | null>(null);
  const [downloadError, setDownloadError] = useState<string | null>(null);
  async function download(id: number): Promise<void> {
    setDownloadError(null);
    setDownloadingId(id);
    try {
      await downloadReportExcel(id);
    } catch (err) {
      setDownloadError(err instanceof Error && err.message ? err.message : 'Could not download the Excel file.');
    } finally {
      setDownloadingId(null);
    }
  }

  if (list.isLoading) {
    return (
      <div role="status" aria-label="Loading reports">
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10 }} />
      </div>
    );
  }
  if (list.isError || !list.data) {
    return (
      <EmptyState
        title="Couldn't load the reports"
        hint={extractError(list.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => list.refetch()}>Retry</button>}
      />
    );
  }
  if (list.data.length === 0) {
    return searching
      ? <EmptyState title="No reports match your search" hint="Try different words." />
      : <EmptyState title="No reports yet" hint="Reports you file will appear here." />;
  }

  const startFromReport = (r: ReportRowDto) => copy.mutate(r.id, { onSuccess: res => navigate(reportPath(res.id)) });

  return (
    <div>
      {copy.isError && (
        <div role="alert" style={{ marginBottom: 10, fontSize: 13, color: 'var(--risk)' }}>{extractError(copy.error)}</div>
      )}
      {downloadError && (
        <div role="alert" style={{ marginBottom: 10, fontSize: 13, color: 'var(--risk)' }}>{downloadError}</div>
      )}
      <div style={tableCardStyle}>
        <div style={{ overflowX: 'auto' }}>
          <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr>
                <th scope="col" style={tableThStyle}>Report</th>
                <th scope="col" style={tableThStyle}>Project</th>
                <th scope="col" style={tableThStyle}>Filed by</th>
                <th scope="col" style={tableThStyle}>Day</th>
                <th scope="col" style={tableThStyle}>State</th>
                <th scope="col" style={tableThStyle}>Decided by</th>
                <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              {list.data.map(r => {
                const stage = stageOf(r);
                const rejected = stage === 'REJECTED';
                return (
                <Fragment key={r.id}>
                <tr>
                  <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{r.title}</td>
                  <td style={tableTdStyle}>{r.projectName}</td>
                  <td style={tableTdStyle}>{r.ownedByMe ? 'You' : r.ownerName}</td>
                  <td style={tableTdStyle}>{r.periodDate ?? '—'}</td>
                  <td style={tableTdStyle}>
                    <span style={statusPillStyle(STAGE_COLOR[stage])}>{STAGE_LABEL[stage]}</span>
                    {r.approverName && (stage === 'PENDING_TL' || stage === 'PENDING_PM' || stage === 'ESCALATED_PM') && (
                      <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)' }}>With {r.approverName}</div>
                    )}
                  </td>
                  <td style={tableTdStyle}>{r.decidedByName ?? '—'}</td>
                  <td style={{ ...tableTdStyle, textAlign: 'right', whiteSpace: 'nowrap' }}>
                    <Link to={reportPath(r.id)} aria-label={`View ${r.title}`} style={viewAllLinkStyle}>View</Link>
                    {rejected && r.editable && (
                      <Link to={reportPath(r.id)} aria-label={`Edit and resubmit ${r.title}`} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, ...btnSm, marginLeft: 8, textDecoration: 'none', display: 'inline-flex', alignItems: 'center' }}>
                        Edit and resubmit
                      </Link>
                    )}
                    <button
                      type="button"
                      className="nf-btn nf-btn--neutral"
                      style={{ ...btnSm, marginLeft: 8 }}
                      disabled={downloadingId === r.id}
                      aria-label={`Download Excel of ${r.title}`}
                      onClick={() => void download(r.id)}
                    >
                      Download Excel
                    </button>
                    {fileable.has(r.projectId) && (
                      <button
                        type="button"
                        className="nf-btn nf-btn--neutral"
                        style={{ ...btnSm, marginLeft: 8 }}
                        disabled={copy.isPending}
                        aria-label={`Use ${r.title} as new`}
                        onClick={() => startFromReport(r)}
                      >
                        Use as new
                      </button>
                    )}
                  </td>
                </tr>
                {rejected && r.reviewComment && (
                  <tr>
                    <td colSpan={7} style={{ ...tableTdStyle, paddingTop: 0 }}>
                      <div role="note" aria-label={`Rejection comment for ${r.title}`} style={{ borderLeft: '3px solid var(--risk)', paddingLeft: 12, fontSize: 13, lineHeight: 1.5 }}>
                        <div style={{ fontWeight: 600, color: 'var(--txt)' }}>Rejected{r.decidedByName ? ` by ${r.decidedByName}` : ''}</div>
                        <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', color: 'var(--txt)' }}>{r.reviewComment}</div>
                      </div>
                    </td>
                  </tr>
                )}
                </Fragment>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
