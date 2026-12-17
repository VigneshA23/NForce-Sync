import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Download, History, Layers } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { EmptyState } from '../../components/EmptyState';
import { Modal } from '../../components/Modal';
import { useAuth } from '../../lib/auth';
import { extractError } from '../../lib/extractError';
import { formatIstDateTime } from '../../lib/date';
import { btnPrimary, btnSecondary, statusPillStyle, textareaStyle } from '../../lib/uiStyles';
import { downloadReportExcel, httpStatusOf, readRefusal, useReport, type ReportDto } from '../../api/statusReport';
import {
  MAX_SEND_BACK_COMMENT, MIN_REJECT_COMMENT, approveReport, sendBackReport, useReportHistory, useReportVersion, useReportVersions,
  type HistoryItemDto, type VersionItemDto,
} from '../../api/statusReportReview';
import { useWeeklyReport } from '../../api/statusReportWeekly';
import { ReportPreview } from './ReportPreview';
import { valuesFromBody } from './reportForm';
import { REVIEW_STATE_LABEL, STATE_COLOR, dmy, formatDayInZone, noticeStyle } from './statusReportUi';

export type ReportType = 'daily' | 'weekly';

type Dialog = 'approve' | 'reject' | null;
type Banner = { kind: 'error' | 'ok'; text: string } | null;

/** The words a history line shows (the server's SEND_BACK is what people know as a rejection). */
const HISTORY_LABEL: Record<string, string> = {
  SUBMIT: 'Submitted for approval', ESCALATE: 'Escalated to the Project Manager', APPROVE: 'Approved', SEND_BACK: 'Rejected', TAKEOVER: 'Taken over by the new POC',
};

/** SYNC-914/915: the escalation note speaks to the reader: the Project Manager it moved to, the Team Lead who let it wait, or (anyone else) neutrally. */
export function escalationNote(role: string | undefined): string {
  if (role === 'pm') return 'This report was not reviewed by the Team Lead within the expected time, so it has been escalated to you. You can approve or reject it.';
  if (role === 'employee') return 'This report was not reviewed within the expected time, so it has been escalated to the Project Manager. You can still approve or reject it.';
  return 'Escalated to PM: the Team Lead did not decide in time, so the Project Manager may decide it too.';
}

/**
 * One report as a reviewer reads it: the header, the reviewer's comment, Approve / Reject (only for who may decide), an Excel download,
 * the History of the report, and the preview exactly as filed. Shared by the Team Lead's "Status Report Approvals" page and the
 * Report Review page, so a report is read and decided the same way in both. The server decides who may do what (a 403 is shown, not hidden).
 */
export function ReportDetail({ id, canDecide, type, escalated = false, versions = 1, onDecided, readOnly = false }: {
  id: number; canDecide: boolean; type: ReportType; escalated?: boolean; versions?: number; onDecided?: () => void;
  /** The plain preview (the View link of the Status Reports pages): no Approve / Reject and no "you cannot decide" note. */
  readOnly?: boolean;
}) {
  const qc = useQueryClient();
  const { user } = useAuth();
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
  const [historyOpen, setHistoryOpen] = useState(false);
  const [excelError, setExcelError] = useState<string | null>(null);
  const history = useReportHistory(id, historyOpen);
  // Earlier versions (kept when the report was rejected): the list is asked for when opened, one version when it is picked.
  const [versionsOpen, setVersionsOpen] = useState(false);
  const [openVersion, setOpenVersion] = useState<number | null>(null);
  const earlier = useReportVersions(id, versionsOpen);
  const picked = useReportVersion(id, openVersion);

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
    } else if (e.status === 422 && where === 'reject') {
      setDialogError(e.message || 'The comment was not accepted.');
    } else {
      const text = e.message || extractError(err);
      if (where === 'reject') setDialogError(text);
      else { closeDialog(); setBanner({ kind: 'error', text }); }
    }
  }

  async function approve() {
    setBusy(true);
    try {
      await approveReport(r.id, r.version);
      closeDialog();
      setBanner({ kind: 'ok', text: 'Approved.' });
      await refresh();
      onDecided?.();
    } catch (err) {
      refused(err, 'approve');
    } finally {
      setBusy(false);
    }
  }

  async function reject() {
    const text = comment.trim();
    if (text === '') { setDialogError('Say what needs to change: a comment is required to reject a report.'); return; }
    if (text.length < MIN_REJECT_COMMENT) { setDialogError(`The comment must be at least ${MIN_REJECT_COMMENT} characters.`); return; }
    if (text.length > MAX_SEND_BACK_COMMENT) { setDialogError(`The comment is too long (max ${MAX_SEND_BACK_COMMENT} characters).`); return; }
    setBusy(true);
    try {
      await sendBackReport(r.id, r.version, text);
      closeDialog();
      setBanner({ kind: 'ok', text: 'Rejected.' });
      await refresh();
      onDecided?.();
    } catch (err) {
      refused(err, 'reject');
    } finally {
      setBusy(false);
    }
  }

  async function excel() {
    setExcelError(null);
    try { await downloadReportExcel(r.id); } catch (err) { setExcelError(extractError(err)); }
  }

  const waiting = r.state === 'SUBMITTED' && !r.superseded;
  const comment1 = r.reviewComment?.trim() ? r.reviewComment : null;
  const decidedBy = r.decidedByName ?? 'a reviewer';
  const trimmedLength = comment.trim().length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '14px 18px' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
          <h2 style={{ margin: 0, fontSize: 16, fontWeight: 600, color: 'var(--txt)', overflowWrap: 'anywhere' }}>{r.title}</h2>
          <span style={statusPillStyle(STATE_COLOR[r.state])}>{REVIEW_STATE_LABEL[r.state]}</span>
        </div>
        <div style={{ marginTop: 6, fontSize: 12.5, color: 'var(--txt-mut)' }}>
          {r.projectName}{weekText} · Filed by {r.ownerName}{r.submittedAt ? ` · submitted ${formatDayInZone(r.submittedAt, r.businessZone)}` : ''}
        </div>
        {r.state === 'APPROVED' && <div style={{ marginTop: 6, fontSize: 13, color: 'var(--ok)' }}>Approved by {decidedBy}{r.decidedAt ? ` on ${formatDayInZone(r.decidedAt, r.businessZone)}` : ''}.</div>}
        {r.state === 'SENT_BACK' && <div style={{ marginTop: 6, fontSize: 13, color: 'var(--risk)' }}>Rejected by {decidedBy}{r.decidedAt ? ` on ${formatDayInZone(r.decidedAt, r.businessZone)}` : ''}.</div>}
        <div style={{ marginTop: 10, display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          {!weekly && (
            <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, display: 'inline-flex', alignItems: 'center', gap: 6 }} onClick={() => void excel()}>
              <Download size={14} aria-hidden="true" /> Download Excel
            </button>
          )}
          <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, display: 'inline-flex', alignItems: 'center', gap: 6 }} onClick={() => setHistoryOpen(true)}>
            <History size={14} aria-hidden="true" /> History
          </button>
          {versions > 1 && (
            <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, display: 'inline-flex', alignItems: 'center', gap: 6 }} onClick={() => setVersionsOpen(true)}>
              <Layers size={14} aria-hidden="true" /> Versions ({versions})
            </button>
          )}
        </div>
        {excelError && <div role="alert" style={{ marginTop: 8, fontSize: 12.5, color: 'var(--risk)' }}>{excelError}</div>}
      </div>

      {comment1 && (
        <div role="note" style={noticeStyle(r.state === 'SENT_BACK' ? 'var(--risk)' : 'var(--warn)')}>
          <div style={{ fontWeight: 600, marginBottom: 4 }}>{r.state === 'SENT_BACK' ? 'Rejected with this comment' : "Reviewer's comment"}</div>
          <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{comment1}</div>
        </div>
      )}
      {waiting && escalated && (
        <div role="note" style={noticeStyle('var(--warn)')}>{escalationNote(user?.role)}</div>
      )}
      {r.superseded && <div role="note" style={noticeStyle('var(--info)')}>This report was replaced by a newer report for the same {weekly ? 'week' : 'day'} and cannot be decided.</div>}
      {banner && <div role={banner.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(banner.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>{banner.text}</div>}

      {!readOnly && waiting && !forbidden && (canDecide ? (
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
          <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={busy} onClick={() => { setBanner(null); setDialog('approve'); }}>Approve</button>
          <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => { setBanner(null); setDialog('reject'); }}>Reject</button>
        </div>
      ) : (
        <div role="note" style={noticeStyle('var(--info)')}>
          You can read this report but not decide it. The Team Lead decides a {weekly ? 'weekly' : 'daily'} report, and the Project Manager decides it once it is escalated.
        </div>
      ))}

      <ReportPreview values={valuesFromBody(r.body, r.projectId)} projectName={r.projectName} variant={type} />

      <ConfirmModal
        open={dialog === 'approve'} onClose={closeDialog} onConfirm={() => void approve()} isPending={busy}
        title="Approve this report?" confirmLabel="Approve" confirmTone="primary" initialFocus="cancel"
        message="The report will be marked approved and its filer will be told. It becomes the official record for that day and cannot be changed."
      />
      <ConfirmModal
        open={dialog === 'reject'} onClose={closeDialog} onConfirm={() => void reject()} isPending={busy}
        title="Reject this report?" confirmLabel="Confirm Reject" confirmTone="primary" initialFocus="cancel"
        message={(
          <div>
            <p style={{ margin: '0 0 10px' }}>The filer will see your comment and can change the report and submit it again.</p>
            <label htmlFor="reject-comment" style={{ display: 'block', marginBottom: 6, fontSize: 12, fontWeight: 600, color: 'var(--txt)' }}>
              Reason for the filer (required, at least {MIN_REJECT_COMMENT} characters)
            </label>
            <textarea
              id="reject-comment" value={comment} rows={4} className="nf-field" style={textareaStyle} placeholder="Explain why this report is being rejected…"
              aria-invalid={dialogError ? true : undefined} aria-describedby={dialogError ? 'reject-error' : 'reject-count'}
              onChange={e => { setComment(e.target.value); setDialogError(null); }}
            />
            <div id="reject-count" style={{ marginTop: 4, fontSize: 12, color: trimmedLength > MAX_SEND_BACK_COMMENT ? 'var(--risk)' : 'var(--txt-mut)' }}>
              {trimmedLength} / {MAX_SEND_BACK_COMMENT}
            </div>
            {dialogError && <div id="reject-error" role="alert" style={{ marginTop: 6, fontSize: 12.5, color: 'var(--risk)' }}>{dialogError}</div>}
          </div>
        )}
      />

      <Modal open={historyOpen} title="History" onClose={() => setHistoryOpen(false)} width={520}>
        <HistoryList history={history} />
      </Modal>

      <Modal open={versionsOpen && openVersion === null} title="Earlier versions" onClose={() => setVersionsOpen(false)} width={560}>
        <VersionsList versions={earlier} current={versions} onOpen={setOpenVersion} />
      </Modal>
      <Modal open={openVersion !== null} title={`Version ${openVersion ?? ''} (Superseded)`} onClose={() => setOpenVersion(null)} width={980}>
        <VersionView version={picked} type={type} />
      </Modal>
    </div>
  );
}

/** The earlier versions, oldest first: each is the content as it was rejected, with who rejected it, when, and why. Picking one opens it. */
function VersionsList({ versions, current, onOpen }: { versions: ReturnType<typeof useReportVersions>; current: number; onOpen: (no: number) => void }) {
  if (versions.isLoading) return <div role="status" aria-label="Loading the versions" className="nf-skeleton" style={{ height: 80, borderRadius: 10 }} />;
  if (versions.isError || !versions.data) return <div role="alert" style={{ fontSize: 13, color: 'var(--risk)' }}>Couldn&apos;t load the versions. {extractError(versions.error)}</div>;
  if (versions.data.length === 0) return <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>This report has no earlier versions.</div>;
  return (
    <div>
      <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 10 }}>
        The report as shown is version {current}. Each earlier version is kept as it was when it was rejected.
      </div>
      <ol aria-label="Earlier versions" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 10 }}>
        {versions.data.map((v: VersionItemDto) => (
          <li key={v.no} style={{ borderLeft: '2px solid var(--line)', paddingLeft: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, alignItems: 'center' }}>
              <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>Version {v.no} · {v.label}</span>
              <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} aria-label={`Open version ${v.no}`} onClick={() => onOpen(v.no)}>Open</button>
            </div>
            <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
              Rejected{v.decidedByName ? ` by ${v.decidedByName}` : ''}{v.decidedAt ? ` · ${formatIstDateTime(v.decidedAt)}` : ''}
            </div>
            <div style={{ marginTop: 4, fontSize: 13, color: 'var(--txt)', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{v.comment}</div>
          </li>
        ))}
      </ol>
    </div>
  );
}

/** One earlier version, read-only: the rejection comment on top, then the report exactly as it was rejected. */
function VersionView({ version, type }: { version: ReturnType<typeof useReportVersion>; type: ReportType }) {
  if (version.isLoading) return <div role="status" aria-label="Loading the version" className="nf-skeleton" style={{ height: 160, borderRadius: 10 }} />;
  if (version.isError || !version.data) return <div role="alert" style={{ fontSize: 13, color: 'var(--risk)' }}>Couldn&apos;t load this version. {extractError(version.error)}</div>;
  const v = version.data;
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
      <div role="note" style={noticeStyle('var(--risk)')}>
        <div style={{ fontWeight: 600, marginBottom: 4 }}>
          Rejected{v.decidedByName ? ` by ${v.decidedByName}` : ''}{v.decidedAt ? ` on ${formatIstDateTime(v.decidedAt)}` : ''}
        </div>
        <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{v.comment}</div>
      </div>
      <ReportPreview values={valuesFromBody(v.body, v.projectId)} projectName={v.projectName} variant={type} />
    </div>
  );
}

function HistoryList({ history }: { history: ReturnType<typeof useReportHistory> }) {
  if (history.isLoading) return <div role="status" aria-label="Loading the history" className="nf-skeleton" style={{ height: 80, borderRadius: 10 }} />;
  if (history.isError || !history.data) return <div role="alert" style={{ fontSize: 13, color: 'var(--risk)' }}>Couldn&apos;t load the history. {extractError(history.error)}</div>;
  if (history.data.length === 0) return <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Nothing has happened to this report yet.</div>;
  return (
    <ol aria-label="Report history" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 10 }}>
      {history.data.map((e: HistoryItemDto, i: number) => (
        <li key={i} style={{ borderLeft: '2px solid var(--line)', paddingLeft: 12 }}>
          <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{HISTORY_LABEL[e.action] ?? e.action}</div>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{e.actorName}{e.at ? ` · ${formatIstDateTime(e.at)}` : ''}</div>
          {/* a rejection's detail is the reviewer's full comment; the other lines' detail is internal (title, approver), so it is not shown */}
          {e.action === 'SEND_BACK' && e.detail && <div style={{ marginTop: 4, fontSize: 13, color: 'var(--txt)', whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{e.detail}</div>}
        </li>
      ))}
    </ol>
  );
}
