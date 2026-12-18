import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Plus, Search } from 'lucide-react';
import { EmptyState } from '../../components/EmptyState';
import { NotAuthorized } from '../NotAuthorized';
import { MAX_REPORT_SEARCH_LENGTH, httpStatusOf } from '../../api/statusReport';
import {
  newWeeklyReportPath, useWeeklyBoard, useWeeklyList, weeklyReportPath,
  type WeeklyBoardDto,
} from '../../api/statusReportWeekly';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnPrimary, fieldStyle, selectStyle, statusPillStyle, viewAllLinkStyle } from '../../lib/uiStyles';
import { WEEKLY_COUNTER_ORDER, STATE_COLOR, STATE_LABEL } from './statusReportUi';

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
  const fileable = board.projects.filter(p => p.canFile);        // SYNC-922: an On Hold, Inactive or Completed project is view-only
  if (fileable.length === 0) return null;
  const only = fileable.length === 1 ? fileable[0].projectId : undefined;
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

      {data.projects.length === 0 && <EmptyState title="No projects to file for" hint="Projects you file weekly reports for will appear here." />}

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
      : <EmptyState title="No weekly reports yet" hint="Weeks you file will appear here, with their status." />;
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
                  <td style={tableTdStyle}>
                    {/* a draft or sent-back week left by a previous POC: the current POC has to file it again */}
                    <span style={statusPillStyle(STATE_COLOR[r.state])}>{!r.ownedByMe && (r.state === 'DRAFT' || r.state === 'SENT_BACK') ? 'Filed by previous POC' : STATE_LABEL[r.state]}</span>
                  </td>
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
