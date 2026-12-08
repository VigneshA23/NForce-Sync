import { useEffect, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { ClipboardCheck, Search } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { extractError } from '../../lib/extractError';
import { btnNeutral, btnPrimary, btnSecondary, chipStyle, fieldStyle, selectStyle, statusPillStyle, tabCountStyle, textareaStyle } from '../../lib/uiStyles';
import { MAX_REPORT_SEARCH_LENGTH, downloadReportExcel, httpStatusOf, readRefusal, useReport, type ReportDto } from '../../api/statusReport';
import {
  MAX_SEND_BACK_COMMENT, REVIEW_QUEUE_LIMIT, approveReport, sendBackReport, useReviewQueue, type ReviewRowDto, type ReviewState,
} from '../../api/statusReportReview';
import { useWeeklyReport } from '../../api/statusReportWeekly';
import { ReportPreview } from './ReportPreview';
import { valuesFromBody } from './reportForm';
import { STATE_COLOR, STATE_LABEL, formatDayInZone } from './statusReportUi';

const FILTERS: { key: ReviewState | ''; label: string }[] = [
  { key: 'SUBMITTED', label: 'Waiting for approval' },
  { key: 'APPROVED', label: 'Approved' },
  { key: 'SENT_BACK', label: 'Sent back' },
  { key: '', label: 'All' },
];

const SEARCH_DELAY_MS = 300;

type ReportType = 'daily' | 'weekly';

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});


/**
 * "Report Review" (native): the queue of submitted, approved and sent-back daily reports of the projects the person reviews, and the
 * report that is open. The server decides who may see and who may decide (a 403 shows not-authorized, a Team Lead gets no buttons).
 * /report-review?report=ID opens that report. Everything the server sends is shown as plain text.
 */
/**
 * /report-review?report=ID&view=1 is the read-only preview (the View link of the Team Lead and PM Status Reports pages): the report, who
 * decided it and why, and its Excel download, with no Approve or Send back. Without view=1 this is the approval screen.
 */
export default function ReportReviewPage() {
  const [params] = useSearchParams();
  const parsed = Number(params.get('report'));
  const id = Number.isInteger(parsed) && parsed > 0 ? parsed : null;
  if (params.get('view') === '1' && id !== null) return <ReportView id={id} type={params.get('type') === 'weekly' ? 'weekly' : 'daily'} />;
  return <ReviewScreen />;
}

function ReportView({ id, type }: { id: number; type: ReportType }) {
  const navigate = useNavigate();
  return (
    <div>
      <PageHeader title="Status report" subtitle="Read-only view of the report." icon={ClipboardCheck} />
      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14, maxWidth: 980 }}>
        <div>
          <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} onClick={() => navigate(-1)}>Back</button>
        </div>
        <Detail key={`${type}:${id}`} id={id} canDecide={false} type={type} readOnly />
      </div>
    </div>
  );
}

function ReviewScreen() {
  const [params, setParams] = useSearchParams();
  const parsed = Number(params.get('report'));
  const selected = Number.isInteger(parsed) && parsed > 0 ? parsed : null;

  // A report opened from a link (a notification) may be in any state, so the list then starts on All rather than on the waiting ones.
  const [state, setState] = useState<ReviewState | ''>(selected === null ? 'SUBMITTED' : '');
  // Which queue: a notification about a weekly report links to /report-review?report=ID&type=weekly. Daily is the default.
  const type: ReportType = params.get('type') === 'weekly' ? 'weekly' : 'daily';
  const [projectId, setProjectId] = useState<number | null>(null);
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  useEffect(() => {
    const t = setTimeout(() => setQ(text.trim()), SEARCH_DELAY_MS);
    return () => clearTimeout(t);
  }, [text]);

  // everything the person may see (project choices, the counts, and whether each report may be decided) and the filtered list
  const base = useReviewQueue({ state: '', projectId: null, q: '', type });
  const list = useReviewQueue({ state, projectId, q, type });

  if ((base.isError && httpStatusOf(base.error) === 403) || (list.isError && httpStatusOf(list.error) === 403)) return <NotAuthorized />;

  const all = base.data ?? [];
  // The server answers a bare list cut off at REVIEW_QUEUE_LIMIT and sends no flag, so a full list is the only sign it may be cut off
  // (a queue of exactly that many rows shows the note too, which is the safe side). The counts and project choices come from this list.
  const capped = all.length >= REVIEW_QUEUE_LIMIT;
  const projects = Array.from(new Map(all.map(r => [r.projectId, r.projectName])).entries()).map(([id, name]) => ({ id, name }));
  const count = (s: ReviewState | '') => (s === '' ? all.length : all.filter(r => r.state === s).length);
  const canDecide = selected !== null && all.some(r => r.id === selected && r.canDecide);
  const open = (id: number) => setParams(type === 'weekly' ? { report: String(id), type: 'weekly' } : { report: String(id) });
  // switching the queue clears the open report: an id belongs to one type
  const switchType = (next: ReportType) => { if (next !== type) { setParams(next === 'weekly' ? { type: 'weekly' } : {}); setProjectId(null); } };

  return (
    <div>
      <PageHeader title="Report Review" subtitle={`Approve a ${type} report or send it back with a comment.`} icon={ClipboardCheck} />
      <div role="group" aria-label="Report type" style={{ display: 'flex', gap: 8, marginTop: 18 }}>
        {(['daily', 'weekly'] as const).map(t => (
          <button key={t} type="button" className="nf-chip" style={chipStyle(type === t)} aria-pressed={type === t} onClick={() => switchType(t)}>
            {t === 'daily' ? 'Daily' : 'Weekly'}
          </button>
        ))}
      </div>

      {all.length > 0 && !all.some(r => r.canDecide) && (
        // Admin, Super Admin and Team Lead read every report in their queue but decide none (only a project's PM does): say so once, up front.
        <div role="note" style={{ ...noticeStyle('var(--info)'), marginTop: 18 }}>
          Read-only access: you can view these reports, but only each project&apos;s Project Manager can approve them or send them back.
        </div>
      )}

      {capped && (
        <div role="note" style={{ ...noticeStyle('var(--warn)'), marginTop: 18 }}>
          Showing the first {REVIEW_QUEUE_LIMIT} reports; counts and the project list may be incomplete.
        </div>
      )}

      <div style={{ display: 'flex', gap: 18, flexWrap: 'wrap', alignItems: 'flex-start', marginTop: 18 }}>
        <div style={{ flex: '1 1 340px', minWidth: 0, display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div role="group" aria-label="Show reports" style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            {FILTERS.map(f => (
              <button key={f.key || 'all'} type="button" className="nf-chip" style={chipStyle(state === f.key)} aria-pressed={state === f.key} onClick={() => setState(f.key)}>
                {f.label} <span style={tabCountStyle(state === f.key)}>{count(f.key)}</span>
              </button>
            ))}
          </div>
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <label style={{ position: 'relative', flex: '1 1 180px' }}>
              <span className="sr-only">Search reports</span>
              <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 10, top: 11, color: 'var(--txt-dim)' }} />
              <input
                type="search" value={text} maxLength={MAX_REPORT_SEARCH_LENGTH} placeholder="Search reports" onChange={e => setText(e.target.value)}
                style={{ ...fieldStyle, width: '100%', paddingLeft: 30, boxSizing: 'border-box' }}
              />
            </label>
            {projects.length > 1 && (
              <label>
                <span className="sr-only">Project</span>
                <select value={projectId ?? ''} onChange={e => setProjectId(e.target.value === '' ? null : Number(e.target.value))} style={selectStyle}>
                  <option value="">All projects</option>
                  {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
                </select>
              </label>
            )}
          </div>
          <Queue list={list} selected={selected} onOpen={open} searching={q !== '' || projectId !== null} type={type} />
        </div>

        <div style={{ flex: '2 1 520px', minWidth: 0 }}>
          {selected === null
            ? <EmptyState title="Select a report" hint="Open one from the list to read it." />
            : <Detail key={`${type}:${selected}`} id={selected} canDecide={canDecide} type={type} />}
        </div>
      </div>
    </div>
  );
}

/** "23-11-2026" from "2026-11-23", without going through Date (no timezone shift). */
const dmy = (iso: string) => (/^\d{4}-\d{2}-\d{2}$/.test(iso) ? `${iso.slice(8, 10)}-${iso.slice(5, 7)}-${iso.slice(0, 4)}` : iso);

function Queue({ list, selected, onOpen, searching, type }: { list: ReturnType<typeof useReviewQueue>; selected: number | null; onOpen: (id: number) => void; searching: boolean; type: ReportType }) {
  if (list.isLoading) {
    return (
      <div role="status" aria-label="Loading reports">
        <div className="nf-skeleton" style={{ height: 58, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 58, borderRadius: 10 }} />
      </div>
    );
  }
  if (list.isError || !list.data) {
    return (
      <EmptyState
        title="Couldn't load the reports" hint={extractError(list.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => list.refetch()}>Retry</button>}
      />
    );
  }
  if (list.data.length === 0) {
    return searching
      ? <EmptyState title="No reports match" hint="Try different filters or words." />
      : <EmptyState title="Nothing here" hint="No reports in this view." />;
  }
  return (
    <ul aria-label="Reports" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 8 }}>
      {list.data.map((r: ReviewRowDto) => (
        <li key={r.id}>
          <button
            type="button" onClick={() => onOpen(r.id)} aria-current={selected === r.id ? 'true' : undefined}
            style={{
              width: '100%', textAlign: 'left', cursor: 'pointer', fontFamily: 'inherit', color: 'var(--txt)',
              background: selected === r.id ? 'color-mix(in srgb, var(--brand) 10%, var(--panel))' : 'var(--panel)',
              border: `1px solid ${selected === r.id ? 'var(--brand-bright)' : 'var(--line)'}`, borderRadius: 10, padding: '10px 12px',
            }}
          >
            <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, alignItems: 'flex-start' }}>
              <span style={{ fontSize: 13, fontWeight: 600, overflowWrap: 'anywhere' }}>{r.title}</span>
              <span style={statusPillStyle(STATE_COLOR[r.state])}>{STATE_LABEL[r.state]}</span>
            </div>
            <div style={{ marginTop: 4, fontSize: 12, color: 'var(--txt-mut)' }}>
              {r.projectName} · {r.ownerName}
              {type === 'weekly' && r.periodStart && r.periodDate ? ` · week ${dmy(r.periodStart)} to ${dmy(r.periodDate)}` : r.periodDate ? ` · ${dmy(r.periodDate)}` : ''}
            </div>
          </button>
        </li>
      ))}
    </ul>
  );
}

type Dialog = 'approve' | 'sendBack' | null;
type Banner = { kind: 'error' | 'ok'; text: string } | null;

function Detail({ id, canDecide, type, readOnly = false }: { id: number; canDecide: boolean; type: ReportType; readOnly?: boolean }) {
  const qc = useQueryClient();
  // one of the two is asked for, by the open report's type; both answers have the same shape for what is shown here
  const dailyReport = useReport(type === 'daily' ? id : null);
  const weeklyReport = useWeeklyReport(type === 'weekly' ? id : null);
  const report = type === 'weekly' ? weeklyReport : dailyReport;
  const [dialog, setDialog] = useState<Dialog>(null);
  const [comment, setComment] = useState('');
  const [dialogError, setDialogError] = useState<string | null>(null);
  const [banner, setBanner] = useState<Banner>(null);
  const [forbidden, setForbidden] = useState(false);
  const [busy, setBusy] = useState(false);
  const [downloading, setDownloading] = useState(false);

  if (report.isLoading) {
    return (
      <div role="status" aria-label="Loading the report">
        <div className="nf-skeleton" style={{ height: 64, borderRadius: 10, marginBottom: 10 }} />
        <div className="nf-skeleton" style={{ height: 160, borderRadius: 10 }} />
      </div>
    );
  }
  if (report.isError || !report.data) {
    const status = httpStatusOf(report.error);
    if (status === 403) return <EmptyState title="You cannot see this report" hint="This report is not available to you." />;
    if (status === 404) return <EmptyState title="Report not found" hint="This report does not exist or was removed." />;
    return (
      <EmptyState
        title="Couldn't load the report" hint={extractError(report.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => report.refetch()}>Retry</button>}
      />
    );
  }
  const r: ReportDto = report.data;
  const weekly = type === 'weekly';
  const wk = r as unknown as { weekStart?: string | null; weekEnd?: string | null };
  const weekText = weekly && wk.weekStart && wk.weekEnd ? ` · week ${dmy(wk.weekStart)} to ${dmy(wk.weekEnd)}` : '';

  const refresh = () => qc.invalidateQueries({ queryKey: ['status-report'] });

  function closeDialog() {
    setDialog(null);
    setComment('');
    setDialogError(null);
  }

  /** What the server answered when it refused a decision. */
  function refused(err: unknown, where: Dialog) {
    const e = readRefusal(err);
    if (e.status === 403) {
      closeDialog();
      setForbidden(true);
      setBanner({ kind: 'error', text: `You cannot decide this report. ${e.message}`.trim() });
    } else if (e.status === 409) {
      closeDialog();
      setBanner({ kind: 'error', text: `${e.message || 'This report changed.'} The latest version is shown below.` });
      void refresh();
    } else if (e.status === 422 && where === 'sendBack') {
      setDialogError(e.message || 'The comment was not accepted.');
    } else {
      const text = e.message || extractError(err);
      if (where === 'sendBack') setDialogError(text);
      else { closeDialog(); setBanner({ kind: 'error', text }); }
    }
  }

  async function downloadExcel() {
    setDownloading(true);
    try {
      await downloadReportExcel(id);
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error && err.message ? err.message : 'Could not download the Excel file.' });
    } finally {
      setDownloading(false);
    }
  }

  async function approve() {
    setBusy(true);
    try {
      await approveReport(r.id, r.version);
      closeDialog();
      setBanner({ kind: 'ok', text: 'Report approved.' });
      await refresh();
    } catch (err) {
      refused(err, 'approve');
    } finally {
      setBusy(false);
    }
  }

  async function sendBack() {
    const text = comment.trim();
    if (text === '') { setDialogError('Say what needs to change: a comment is required to send a report back.'); return; }
    if (text.length > MAX_SEND_BACK_COMMENT) { setDialogError(`The comment is too long (max ${MAX_SEND_BACK_COMMENT} characters).`); return; }
    setBusy(true);
    try {
      await sendBackReport(r.id, r.version, text);
      closeDialog();
      setBanner({ kind: 'ok', text: 'Report sent back.' });
      await refresh();
    } catch (err) {
      refused(err, 'sendBack');
    } finally {
      setBusy(false);
    }
  }

  const waiting = r.state === 'SUBMITTED' && !r.superseded;
  const comment1 = r.reviewComment?.trim() ? r.reviewComment : null;
  const decidedBy = r.decidedByName ?? 'a reviewer';

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 18px' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
          <h2 style={{ margin: 0, fontSize: 16, fontWeight: 600, color: 'var(--txt)', overflowWrap: 'anywhere' }}>{r.title}</h2>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 10 }}>
            <span style={statusPillStyle(STATE_COLOR[r.state])}>{STATE_LABEL[r.state]}</span>
            {!weekly && (
              <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={downloading} onClick={() => void downloadExcel()}>Download Excel</button>
            )}
          </span>
        </div>
        <div style={{ marginTop: 6, fontSize: 12.5, color: 'var(--txt-mut)' }}>
          {r.projectName}{weekText} · Filed by {r.ownerName}{r.submittedAt ? ` · submitted ${formatDayInZone(r.submittedAt, r.businessZone)}` : ''}
        </div>
        {r.state === 'APPROVED' && <div style={{ marginTop: 6, fontSize: 13, color: 'var(--ok)' }}>Approved by {decidedBy}{r.decidedAt ? ` on ${formatDayInZone(r.decidedAt, r.businessZone)}` : ''}.</div>}
        {r.state === 'SENT_BACK' && <div style={{ marginTop: 6, fontSize: 13, color: 'var(--warn)' }}>Sent back by {decidedBy}{r.decidedAt ? ` on ${formatDayInZone(r.decidedAt, r.businessZone)}` : ''}.</div>}
      </div>

      {comment1 && (
        <div role="note" style={noticeStyle('var(--warn)')}>
          <div style={{ fontWeight: 600, marginBottom: 4 }}>{r.state === 'SENT_BACK' ? 'Sent back with this comment' : "Reviewer's comment"}</div>
          <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{comment1}</div>
        </div>
      )}
      {r.superseded && <div role="note" style={noticeStyle('var(--info)')}>This report was replaced by a newer report for the same {weekly ? 'week' : 'day'} and cannot be decided.</div>}
      {banner && <div role={banner.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(banner.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>{banner.text}</div>}

      {!readOnly && waiting && !forbidden && (canDecide ? (
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
          <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={busy} onClick={() => { setBanner(null); setDialog('approve'); }}>Approve</button>
          <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => { setBanner(null); setDialog('sendBack'); }}>Send back</button>
        </div>
      ) : (
        <div role="note" style={noticeStyle('var(--info)')}>
          Read-only: you can read this report, but only the project&apos;s Project Manager can approve it or send it back.
        </div>
      ))}

      <ReportPreview values={valuesFromBody(r.body, r.projectId)} projectName={r.projectName} variant={type} />

      <ConfirmModal
        open={dialog === 'approve'} onClose={closeDialog} onConfirm={() => void approve()} isPending={busy}
        title="Approve this report?" confirmLabel="Approve" confirmTone="primary" initialFocus="cancel"
        message="The report will be marked approved and its filer will be told. This cannot be undone."
      />
      <ConfirmModal
        open={dialog === 'sendBack'} onClose={closeDialog} onConfirm={() => void sendBack()} isPending={busy}
        title="Send this report back?" confirmLabel="Send back" confirmTone="primary" initialFocus="cancel"
        message={(
          <div>
            <p style={{ margin: '0 0 10px' }}>The filer will see your comment and can change the report and submit it again.</p>
            <label htmlFor="send-back-comment" style={{ display: 'block', marginBottom: 6, fontSize: 12, fontWeight: 600, color: 'var(--txt)' }}>
              Comment for the filer (required)
            </label>
            <textarea
              id="send-back-comment" value={comment} rows={4} className="nf-field" style={textareaStyle}
              aria-invalid={dialogError ? true : undefined} aria-describedby={dialogError ? 'send-back-error' : 'send-back-count'}
              onChange={e => { setComment(e.target.value); setDialogError(null); }}
            />
            <div id="send-back-count" style={{ marginTop: 4, fontSize: 12, color: comment.trim().length > MAX_SEND_BACK_COMMENT ? 'var(--risk)' : 'var(--txt-mut)' }}>
              {comment.trim().length} / {MAX_SEND_BACK_COMMENT}
            </div>
            {dialogError && <div id="send-back-error" role="alert" style={{ marginTop: 6, fontSize: 12.5, color: 'var(--risk)' }}>{dialogError}</div>}
          </div>
        )}
      />
    </div>
  );
}
