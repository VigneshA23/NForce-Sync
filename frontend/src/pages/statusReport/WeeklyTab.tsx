import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Plus, Search } from 'lucide-react';
import { EmptyState } from '../../components/EmptyState';
import { NotAuthorized } from '../NotAuthorized';
import { MAX_REPORT_SEARCH_LENGTH, httpStatusOf } from '../../api/statusReport';
import {
  newWeeklyReportPath, useWeeklyBoard, useWeeklyList, weeklyReportPath,
  type WeekDto, type WeeklyBoardDto, type WeeklyStripDto,
} from '../../api/statusReportWeekly';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnPrimary, fieldStyle, selectStyle, statusPillStyle, viewAllLinkStyle } from '../../lib/uiStyles';
import { WEEKLY_COUNTER_ORDER, STATE_COLOR, STATE_LABEL, WEEK_COLORS, WEEK_LABEL, WEEK_ORDER, WEEK_SHORT } from './statusReportUi';

/** The search box waits for a pause in typing before asking the server. */
const SEARCH_DELAY_MS = 300;

/** "23-11-2026" from "2026-11-23", without going through Date (no timezone shift). */
const dmy = (iso: string | null | undefined) => (iso && /^\d{4}-\d{2}-\d{2}$/.test(iso) ? `${iso.slice(8, 10)}-${iso.slice(5, 7)}-${iso.slice(0, 4)}` : '—');

/** The week as "23-11-2026 to 27-11-2026". */
const range = (start: string | null, end: string | null) => (start && end ? `${dmy(start)} to ${dmy(end)}` : '—');

/** The Weekly tab of the Status Report page: the week calendar, what is still to file, and the weekly reports. */
export function WeeklyTab() {
  const board = useWeeklyBoard();
  if (board.isLoading) {
    return (
      <div role="status" aria-label="Loading weekly reports">
        <div className="nf-skeleton" style={{ height: 64, borderRadius: 10, marginBottom: 10 }} />
        <div className="nf-skeleton" style={{ height: 110, borderRadius: 10, marginBottom: 10 }} />
        <div className="nf-skeleton" style={{ height: 160, borderRadius: 10 }} />
      </div>
    );
  }
  if (board.isError || !board.data) {
    if (httpStatusOf(board.error) === 403) return <EmptyState title="You cannot file weekly reports" hint="You are not the Status Report POC of any project." />;
    return (
      <EmptyState
        title="Couldn't load your weekly reports" hint={extractError(board.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => board.refetch()}>Retry</button>}
      />
    );
  }
  return <Weekly data={board.data} />;
}

/** The header button of the page: starts a weekly report for the only project, or lets the form pick. */
export function NewWeeklyButton({ board }: { board: WeeklyBoardDto | undefined }) {
  if (!board) return null;
  const only = board.projects.length === 1 ? board.projects[0].projectId : undefined;
  return (
    <Link to={newWeeklyReportPath(only)} className="nf-btn nf-btn--primary" style={{ ...btnPrimary, textDecoration: 'none', display: 'inline-flex', alignItems: 'center', gap: 6 }}>
      <Plus size={14} aria-hidden="true" /> New weekly report
    </Link>
  );
}

function Weekly({ data }: { data: WeeklyBoardDto }) {
  const [projectId, setProjectId] = useState<number | null>(null);
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  useEffect(() => {
    const t = setTimeout(() => setQ(text.trim()), SEARCH_DELAY_MS);
    return () => clearTimeout(t);
  }, [text]);

  const list = useWeeklyList(projectId, q);
  if (list.isError && httpStatusOf(list.error) === 403) return <NotAuthorized />;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <div role="group" aria-label="Your weekly reports by state" style={{ display: 'flex', gap: 12, flexWrap: 'wrap' }}>
        {WEEKLY_COUNTER_ORDER.map(s => (
          <div key={s} data-counter={s} style={{ flex: '1 1 150px', background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '12px 16px' }}>
            <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{STATE_LABEL[s]}</div>
            <div style={{ fontSize: 24, fontWeight: 700, color: STATE_COLOR[s], fontVariantNumeric: 'tabular-nums' }}>{data.counts[s] ?? 0}</div>
          </div>
        ))}
      </div>

      {data.projects.length === 0
        ? <EmptyState title="No projects to file for" hint="Projects you file weekly reports for will appear here." />
        : <WeekCalendarCard projects={data.projects} />}

      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
        <label style={{ position: 'relative', flex: '1 1 240px', maxWidth: 360 }}>
          <span className="sr-only">Search weekly reports</span>
          <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 10, top: 11, color: 'var(--txt-dim)' }} />
          <input
            type="search" value={text} maxLength={MAX_REPORT_SEARCH_LENGTH} placeholder="Search weekly reports"
            onChange={e => setText(e.target.value)} style={{ ...fieldStyle, width: '100%', paddingLeft: 30, boxSizing: 'border-box' }}
          />
        </label>
        {data.projects.length > 1 && (
          <label>
            <span className="sr-only">Project</span>
            <select value={projectId ?? ''} onChange={e => setProjectId(e.target.value === '' ? null : Number(e.target.value))} style={selectStyle}>
              <option value="">All projects</option>
              {data.projects.map(p => <option key={p.projectId} value={p.projectId}>{p.projectName}</option>)}
            </select>
          </label>
        )}
      </div>

      <WeeklyReports list={list} searching={q !== ''} />
    </div>
  );
}

/** Where a week's cell leads: its report, or a new report for it; nowhere when nothing can be filed (holiday, excused). There is no age limit. */
function weekTarget(strip: WeeklyStripDto, w: WeekDto): string | null {
  if (w.reportId !== null && !w.orphaned) return weeklyReportPath(w.reportId);
  if (w.status === 'due' || w.status === 'late' || w.status === 'not_open' || w.status === 'previous_poc') {
    return newWeeklyReportPath(strip.projectId, w.weekStart);
  }
  return null;
}

/** The weeks of the projects the person files for: one project at a time (a selector when there are several). */
function WeekCalendarCard({ projects }: { projects: WeeklyStripDto[] }) {
  const [projectId, setProjectId] = useState<number>(projects[0].projectId);
  const strip = projects.find(p => p.projectId === projectId) ?? projects[0];
  return (
    <section aria-label={`Weekly calendar of ${strip.projectName}`} style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 16px' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12, flexWrap: 'wrap', marginBottom: 14 }}>
        <div>
          <h2 style={{ margin: 0, fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>Weekly calendar</h2>
          <p style={{ margin: '4px 0 0', fontSize: 12.5, lineHeight: 1.5, color: 'var(--txt-mut)', maxWidth: 560 }}>
            One report per week, covering Monday to Friday. You can submit it from the week's last working day, and it is due by the end of the
            following Monday. Click a week to open or start its report.
          </p>
        </div>
        {projects.length > 1 ? (
          <label style={{ display: 'inline-flex', alignItems: 'center', gap: 8, fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
            Calendar project
            <select value={strip.projectId} onChange={e => setProjectId(Number(e.target.value))} style={selectStyle}>
              {projects.map(p => <option key={p.projectId} value={p.projectId}>{p.projectName}</option>)}
            </select>
          </label>
        ) : (
          <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{strip.projectName}</span>
        )}
      </div>

      {strip.weeks.length === 0 ? (
        <div style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>Weekly reporting for this project starts with the week of {dmy(strip.firstOwedWeek)}.</div>
      ) : (
        <ol aria-label="Weeks" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(190px, 1fr))', gap: 10 }}>
          {strip.weeks.map(w => <WeekCell key={w.weekStart} strip={strip} week={w} />)}
        </ol>
      )}

      <div style={{ marginTop: 14 }}><WeekLegend /></div>

      {strip.missing.length > 0 && (
        <div role="note" style={{ marginTop: 14, fontSize: 13, color: 'var(--txt)' }}>
          <div style={{ fontWeight: 600, marginBottom: 4 }}>Still to file</div>
          <ul style={{ margin: 0, paddingLeft: 18 }}>
            {strip.missing.map(m => {
              const w = strip.weeks.find(x => x.weekStart === m.weekStart);
              const to = w ? weekTarget(strip, w) : newWeeklyReportPath(strip.projectId, m.weekStart);
              const label = `Week of ${dmy(m.weekStart)} (${WEEK_SHORT[m.status]})`;
              return <li key={m.weekStart}>{to ? <Link to={to} style={{ color: 'var(--brand-bright)', fontWeight: 600 }}>{label}</Link> : label}</li>;
            })}
          </ul>
          <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)' }}>
            You can file any of these weeks, however long ago it was.
          </div>
        </div>
      )}
    </section>
  );
}

/** The one-line "what to do" under a week's status, in plain words. */
function weekHint(w: WeekDto, clickable: boolean): string {
  if (!clickable) return 'Nothing to file';
  switch (w.status) {
    case 'not_open': return w.opensOn ? `Submit from ${dmy(w.opensOn)}` : 'Not open yet';
    case 'due': return 'Click to build the report';
    case 'late': return 'Click to file it now';
    case 'draft': return 'Click to continue';
    case 'sent_back': return 'Click to fix and resubmit';
    case 'previous_poc': return 'Click to file again';
    default: return 'Click to view';
  }
}

function WeekCell({ strip, week: w }: { strip: WeeklyStripDto; week: WeekDto }) {
  const c = WEEK_COLORS[w.status];
  const target = weekTarget(strip, w);
  const label = `Week of ${dmy(w.weekStart)} to ${dmy(w.weekEnd)}: ${WEEK_LABEL[w.status]}`;
  const style: React.CSSProperties = {
    display: 'block', padding: '12px 14px', borderRadius: 10, background: c.background, color: c.color,
    border: `1px solid ${c.border === 'transparent' ? 'var(--line2)' : c.border}`, textDecoration: 'none', fontSize: 12.5, lineHeight: 1.4,
  };
  const inner = (
    <>
      <div style={{ fontSize: 11, opacity: 0.8, textTransform: 'uppercase', letterSpacing: 0.4 }}>Week</div>
      <div style={{ fontWeight: 700, fontVariantNumeric: 'tabular-nums', fontSize: 13.5 }}>{dmy(w.weekStart)}</div>
      <div style={{ opacity: 0.85, fontVariantNumeric: 'tabular-nums' }}>to {dmy(w.weekEnd)}</div>
      <div style={{ marginTop: 6, fontWeight: 700 }}>{WEEK_SHORT[w.status]}</div>
      <div style={{ marginTop: 2, fontSize: 11.5, opacity: 0.85 }}>{weekHint(w, target !== null)}</div>
    </>
  );
  return (
    <li data-week={w.weekStart} data-status={w.status}>
      {target
        ? <Link to={target} aria-label={label} title={w.note ?? WEEK_LABEL[w.status]} style={style}>{inner}</Link>
        : <div role="img" aria-label={label} title={w.note ?? WEEK_LABEL[w.status]} style={style}>{inner}</div>}
    </li>
  );
}

function WeekLegend() {
  return (
    <ul aria-label="What the colours mean" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexWrap: 'wrap', gap: '6px 14px' }}>
      {WEEK_ORDER.map(s => (
        <li key={s} style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
          <span aria-hidden="true" style={{ width: 12, height: 12, borderRadius: 3, background: WEEK_COLORS[s].background, border: `1px solid ${WEEK_COLORS[s].border === 'transparent' ? 'var(--line2)' : WEEK_COLORS[s].border}` }} />
          {WEEK_LABEL[s]}
        </li>
      ))}
    </ul>
  );
}

function WeeklyReports({ list, searching }: { list: ReturnType<typeof useWeeklyList>; searching: boolean }) {

  if (list.isLoading) {
    return (
      <div role="status" aria-label="Loading weekly reports">
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10 }} />
      </div>
    );
  }
  if (list.isError || !list.data) {
    return (
      <EmptyState
        title="Couldn't load the weekly reports" hint={extractError(list.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => list.refetch()}>Retry</button>}
      />
    );
  }
  if (list.data.length === 0) {
    return searching
      ? <EmptyState title="No weekly reports match your search" hint="Try different words." />
      : <EmptyState title="No weekly reports yet" hint="Weekly reports you file will appear here." />;
  }


  return (
    <div>
      <div style={tableCardStyle}>
        <div style={{ overflowX: 'auto' }}>
          <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr>
                <th scope="col" style={tableThStyle}>Report</th>
                <th scope="col" style={tableThStyle}>Project</th>
                <th scope="col" style={tableThStyle}>Filed by</th>
                <th scope="col" style={tableThStyle}>Week</th>
                <th scope="col" style={tableThStyle}>State</th>
                <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              {list.data.map(r => (
                <tr key={r.id}>
                  <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{r.title}</td>
                  <td style={tableTdStyle}>{r.projectName}</td>
                  <td style={tableTdStyle}>{r.ownedByMe ? 'You' : r.ownerName}</td>
                  <td style={{ ...tableTdStyle, whiteSpace: 'nowrap' }}>{range(r.weekStart, r.weekEnd)}</td>
                  <td style={tableTdStyle}><span style={statusPillStyle(STATE_COLOR[r.state])}>{STATE_LABEL[r.state]}</span></td>
                  <td style={{ ...tableTdStyle, textAlign: 'right', whiteSpace: 'nowrap' }}>
                    <Link to={weeklyReportPath(r.id)} aria-label={`View ${r.title}`} style={viewAllLinkStyle}>View</Link>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
