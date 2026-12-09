import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { ClipboardList, Copy } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { useAuth } from '../../lib/auth';
import { extractError } from '../../lib/extractError';
import { formatIstDateTime } from '../../lib/date';
import { useUnsavedChangesGuard } from '../../lib/useUnsavedChangesGuard';
import { btnNeutral, btnPrimary, btnSecondary, statusPillStyle } from '../../lib/uiStyles';
import {
  BOARD_KEY, checkRules, copyReport, createReport, httpStatusOf, downloadReportExcel, readRefusal, submitReport, updateReport, withdrawReport, useReport, useReportContext, useStatusReportBoard,
  type ReportDto, type RuleIssueDto,
} from '../../api/statusReport';
import { parseDate, parseSprint, validate } from '../../lib/statusReport/dailyValidator';
import { DailyReportFields } from './DailyReportFields';
import { ReportPreview } from './ReportPreview';
import { bodyFromValues, emptyValues, fieldId, fingerprint, valuesFromBody, type FormValues } from './reportForm';
import { STAGE_COLOR, STAGE_LABEL, stageOf } from './statusReportUi';

type Banner = { kind: 'error' | 'ok'; text: string; link?: { to: string; label: string }; action?: { label: string; run: () => void } } | null;

const BACK = '/status-report';

/** Moves keyboard focus to the field a validator path points at (or to the first control of its section). */
function focusPath(path: string): void {
  const el = document.getElementById(fieldId(path));
  if (!el) return;
  const target = el.matches('input,select,textarea,button') ? el : el.querySelector<HTMLElement>('input,select,textarea,button:not([disabled])');
  (target ?? el).focus();
  el.scrollIntoView?.({ block: 'center' });
}

function Card({ title, message, action }: { title: string; message: string; action?: React.ReactNode }) {
  return (
    <div style={{ marginTop: 18 }}>
      <EmptyState title={title} hint={message} action={action} />
      <Link to={BACK} style={{ display: 'inline-block', marginTop: 14, fontSize: 12.5, fontWeight: 600, color: 'var(--brand-bright)', textDecoration: 'none' }}>← Back to Status Report</Link>
    </div>
  );
}

/**
 * The Daily Report form: /status-report/new (a new report) and /status-report/:id (open one). Whether the person may edit is the
 * server's answer (editable / readOnlyReason); every save and submit is checked by the server again, which stays the authority.
 * All report text is shown as plain text.
 */
export default function DailyReportPage() {
  const { id } = useParams();
  const [search] = useSearchParams();
  const { user } = useAuth();
  const reportId = id !== undefined && /^\d+$/.test(id) ? Number(id) : null;
  const isNew = id === undefined;
  const board = useStatusReportBoard();
  const report = useReport(reportId);
  const [nonce, setNonce] = useState(0);
  const [carry, setCarry] = useState<string | null>(null);

  if (!isNew && reportId === null) return <Card title="Report not found" message="That address is not a report." />;

  if (isNew) {
    if (board.isLoading) return <Loading />;
    if (board.isError) {
      if (httpStatusOf(board.error) === 403) return <Card title="You cannot file a report" message="You are not the Status Report POC of any project." />;
      return <Card title="Couldn't load your projects" message={extractError(board.error)} action={<RetryButton onClick={() => board.refetch()} />} />;
    }
    const projects = board.data?.projects.filter(p => p.canFile) ?? [];
    const wanted = Number(search.get('projectId'));
    const chosen = projects.find(p => p.projectId === wanted) ?? (projects.length === 1 ? projects[0] : undefined);
    // The Date field starts empty: the reporter picks the day. Only an explicit ?date= link (e.g. from the calendar) pre-fills it.
    const date = search.get('date') ?? '';
    return (
      <ReportEditor
        key={`new:${nonce}`} reportId={null} report={null} projects={projects} canClone={false}
        initial={emptyValues(user?.name ?? '', chosen?.projectId ?? null, date)} onReload={async () => undefined} carriedNotice={null}
      />
    );
  }

  if (report.isLoading) return <Loading />;
  if (report.isError || !report.data) {
    const status = httpStatusOf(report.error);
    if (status === 403) return <Card title="You cannot see this report" message="This report is not available to you." />;
    if (status === 404) return <Card title="Report not found" message="This report does not exist or was removed." />;
    return <Card title="Couldn't load the report" message={extractError(report.error)} action={<RetryButton onClick={() => report.refetch()} />} />;
  }
  const r = report.data;
  const projects = board.data?.projects.filter(p => p.canFile) ?? [];
  return (
    <ReportEditor
      key={`${r.id}:${nonce}`} reportId={r.id} report={r} projects={projects} canClone={projects.some(p => p.projectId === r.projectId)}
      initial={valuesFromBody(r.body, r.projectId)} carriedNotice={carry}
      onReload={async (message) => { setCarry(message); await report.refetch(); setNonce(n => n + 1); }}
    />
  );
}

function Loading() {
  return (
    <div role="status" aria-label="Loading the report" style={{ marginTop: 18 }}>
      <div className="nf-skeleton" style={{ height: 64, borderRadius: 10, marginBottom: 10 }} />
      <div className="nf-skeleton" style={{ height: 160, borderRadius: 10 }} />
    </div>
  );
}

function RetryButton({ onClick }: { onClick: () => void }) {
  return <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={onClick}>Retry</button>;
}

/** Why a saved report cannot be edited, in words. */
function readOnlyText(r: ReportDto): string {
  switch (r.readOnlyReason) {
    case 'SUPERSEDED': return "This report was replaced by a newer report for the same day after the project's POC changed. It is kept for reference and is read-only.";
    case 'NOT_OWNER': return `This report was filed by ${r.ownerName}. Only they can change it, so it is read-only for you.`;
    case 'NOT_POC': return 'You are no longer the Status Report POC of this project, so this report is read-only.';
    case 'LOCKED': return r.state === 'APPROVED'
      ? 'This report is approved and can no longer be changed.'
      : 'This report is waiting for approval and cannot be changed.';
    default: return 'This report is read-only.';
  }
}

interface EditorProps {
  reportId: number | null;
  report: ReportDto | null;
  initial: FormValues;
  projects: { projectId: number; projectName: string; nextRequired?: string | null }[];
  /** The caller is the project's POC, so this report can be cloned into a new draft. */
  canClone: boolean;
  carriedNotice: string | null;
  /** The saved report changed under us (409): fetch it again and start the form from it. The message is shown afterwards. */
  onReload: (message: string) => Promise<void>;
}

function ReportEditor({ reportId, report, initial, projects, canClone, carriedNotice, onReload }: EditorProps) {
  const navigate = useNavigate();
  const location = useLocation();
  const qc = useQueryClient();

  const [typed, setValues] = useState<FormValues>(initial);
  const [baseline, setBaseline] = useState(() => fingerprint(initial));
  const [savedId, setSavedId] = useState<number | null>(reportId);
  const [version, setVersion] = useState(report?.version ?? 0);
  const [view, setView] = useState<'edit' | 'preview'>('edit');
  const [touched, setTouched] = useState<Set<string>>(() => new Set());
  const [showAll, setShowAll] = useState(false);
  const [serverIssues, setServerIssues] = useState<Record<string, string>>({});
  const [refusedRules, setRefusedRules] = useState<RuleIssueDto[] | null>(null);
  const [checked, setChecked] = useState<{ key: string; issues: RuleIssueDto[] } | null>(null);
  const [banner, setBanner] = useState<Banner>(() => {
    const notice = carriedNotice ?? (location.state as { notice?: string } | null)?.notice;
    return notice ? { kind: 'ok', text: notice } : null;
  });
  const [forbidden, setForbidden] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [withdrawOpen, setWithdrawOpen] = useState(false);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const firstRender = useRef(true);

  const canEdit = (report === null || report.editable) && forbidden === null;
  // Prepared by and Reviewed by (and the sprint plan) come from the server for the chosen project; the person never types them.
  const context = useReportContext(typed.projectId ? Number(typed.projectId) : null, canEdit).data;
  const values = useMemo<FormValues>(
    () => {
      if (!(canEdit && context && String(context.projectId) === typed.projectId)) return typed;
      // The sprint dates are the Project Manager's: whatever sprint number is on the form, they follow the plan (empty when it is not planned),
      // whether the number was just typed, the plan loaded afterwards, the project changed, or a saved draft was opened.
      const n = parseSprint(typed.sprint);
      const planned = n === null ? undefined : context.sprints.find(s => s.number === n);
      return { ...typed, preparedBy: context.preparedBy ?? '', reviewedBy: context.reviewedBy ?? '',
        sprintStart: planned ? planned.startDate : '', sprintEnd: planned ? planned.endDate : '' };
    },
    [typed, context, canEdit]);
  const dirty = canEdit && fingerprint(values) !== baseline;
  const { dialog: leaveDialog } = useUnsavedChangesGuard(dirty);
  const [downloading, setDownloading] = useState(false);
  async function downloadExcel(): Promise<void> {
    if (savedId === null) return;
    setDownloading(true);
    try {
      await downloadReportExcel(savedId);
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error && err.message ? err.message : 'Could not download the Excel file.' });
    } finally {
      setDownloading(false);
    }
  }

  const projectName = report?.projectName ?? projects.find(p => String(p.projectId) === values.projectId)?.projectName ?? '';

  // ---- the validator (a copy of the server's): the "N to fix" panel and the field messages
  // A sprint number the Project Manager has not planned (once the project has a plan) stops the submit; a draft still saves.
  const unplannedSprint = useMemo(() => {
    const plan = context?.sprints;
    const n = parseSprint(values.sprint);
    if (!canEdit || !plan) return null;
    // No sprint plan at all: the Project Manager has to set one up before any daily report can be submitted (a draft still saves).
    if (plan.length === 0) return 'Sprint details have not been configured for this project. Please contact your Project Manager to configure the sprint details before submitting your daily status report.';
    if (n === null || plan.some(s => s.number === n)) return null;
    return `Sprint ${n} has not been added to the sprint plan for this project. Please request your Project Manager to add it.`;
  }, [context, values.sprint, canEdit]);
  const issues = useMemo(() => {
    const found = validate(bodyFromValues(values));
    return unplannedSprint ? [{ path: 'details.sprint', message: unplannedSprint }, ...found.filter(i => i.path !== 'details.sprint')] : found;
  }, [values, unplannedSprint]);
  const localByPath = useMemo(() => {
    const m: Record<string, string> = {};
    for (const i of issues) if (!(i.path in m)) m[i.path] = i.message;
    return m;
  }, [issues]);
  const errorFor = (path: string): string | undefined => {
    if (serverIssues[path]) return serverIssues[path];
    if (path === 'details.sprint' && unplannedSprint) return unplannedSprint;   // shown the moment it is typed
    const seen = touched.has(path) || (path.startsWith('plan[') && touched.has('plan'));
    return showAll || seen ? localByPath[path] : undefined;
  };
  const onTouch = (path: string) => setTouched(prev => (prev.has(path) ? prev : new Set(prev).add(path)));
  const onEdit = (path: string) => {
    if (serverIssues[path]) setServerIssues(prev => Object.fromEntries(Object.entries(prev).filter(([k]) => k !== path)));
    if (path === 'details.date' || path === 'details.project' || path === 'details.sprint') setRefusedRules(null);
    setBanner(b => (b?.kind === 'ok' ? null : b));
  };

  // ---- the server's day rules (future, weekend, holiday, already filed) for the chosen project and date, shortly after they change
  // the server's rules for the chosen project, date and sprint (a sprint number the PM has not planned is refused at submit)
  const sprintTyped = values.sprint.trim();
  const ruleKey = `${values.projectId}|${values.date}|${sprintTyped}`;
  useEffect(() => {
    if (!canEdit || !values.projectId || (parseDate(values.date) === null && sprintTyped === '')) return;
    const key = `${values.projectId}|${values.date}|${sprintTyped}`;
    const t = setTimeout(() => {
      checkRules({ projectId: Number(values.projectId), date: values.date, sprint: values.sprint }, savedId)
        .then(r => setChecked({ key, issues: r.issues }))
        .catch(err => { if (httpStatusOf(err) === 403) setForbidden(readRefusal(err).message || 'You are not allowed to file for this project.'); });
    }, 400);
    return () => clearTimeout(t);
  }, [ruleKey, canEdit, savedId]);   // eslint-disable-line react-hooks/exhaustive-deps
  const rules = refusedRules ?? (checked?.key === ruleKey ? checked.issues : []);

  useEffect(() => {
    if (firstRender.current) { firstRender.current = false; return; }
    headingRef.current?.focus();
  }, [view]);

  // ---- what the server answered when it refused something
  function applyError(err: unknown): void {
    const r = readRefusal(err);
    if (r.status === 403) { setForbidden(r.message || 'You are not allowed to change this report.'); return; }
    if (r.status === 409 && r.reason === 'STALE_VERSION') {
      // Keep what the person typed: it stays on screen until they choose to load the server's version (which replaces it).
      setBanner({
        kind: 'error',
        text: `${r.message} Your changes are still here and have not been saved. Reloading the server version replaces them.`,
        action: { label: 'Reload server version', run: () => void onReload('The latest version was loaded from the server.') },
      });
      return;
    }
    if (r.status === 409 && r.reason === 'RULES') {
      setRefusedRules(r.rules);
      setBanner({ kind: 'error', text: 'This report breaks a day rule. See "Date rules" below.' });
      return;
    }
    if (r.status === 409) {
      setBanner({
        kind: 'error', text: r.message || 'The report could not be saved.',
        link: r.existingReportId ? { to: `${BACK}/${r.existingReportId}`, label: 'Open that report' } : undefined,
      });
      if (r.reason === 'SUPERSEDED' || r.reason === 'BAD_STATE') {
        // Same rule as a stale version: the typed text is kept until the person chooses to load what the server has.
        setBanner({
          kind: 'error', text: `${r.message} Your changes are still here and have not been saved.`,
          action: { label: 'Reload server version', run: () => void onReload('The latest version was loaded from the server.') },
        });
      }
      return;
    }
    if (r.status === 422 && r.reason === 'VALIDATION') {
      const byPath: Record<string, string> = {};
      for (const i of r.issues) if (!(i.path in byPath)) byPath[i.path] = i.message;
      setServerIssues(byPath);
      setShowAll(true);
      setBanner({ kind: 'error', text: `The server found ${r.issues.length} ${r.issues.length === 1 ? 'problem' : 'problems'} in this report. Fix the marked fields.` });
      setView('edit');
      return;
    }
    setBanner({ kind: 'error', text: r.message || extractError(err) });
  }

  /** Saves the draft (a new one is created). Returns the report's id, or null when the server refused. */
  async function save(goToIt: boolean): Promise<number | null> {
    setBusy(true);
    setBanner(null);
    setServerIssues({});
    setRefusedRules(null);
    try {
      const body = bodyFromValues(values);
      const res = savedId === null ? await createReport(body) : await updateReport(savedId, { ...bodyFromValues(values, version), expectedVersion: version });
      setSavedId(res.id);
      setVersion(res.version);
      setBaseline(fingerprint(values));
      void qc.invalidateQueries({ queryKey: ['status-report', 'list'] });
      void qc.invalidateQueries({ queryKey: BOARD_KEY });
      if (goToIt && savedId === null) navigate(`${BACK}/${res.id}`, { replace: true, state: { notice: 'Draft saved.' } });
      else setBanner({ kind: 'ok', text: 'Draft saved.' });
      return res.id;
    } catch (err) {
      applyError(err);
      return null;
    } finally {
      setBusy(false);
    }
  }

  function askToSubmit() {
    setShowAll(true);
    if (issues.length > 0) {
      setView('edit');
      setBanner({ kind: 'error', text: `${issues.length === 1 ? '1 field needs' : `${issues.length} fields need`} your attention before this report can be submitted. Please complete the fields marked in red below.` });
      const first = issues[0];
      setTimeout(() => focusPath(first.path), 0);
      return;
    }
    setConfirmOpen(true);
  }

  async function cloneThisReport() {
    if (reportId === null) return;
    setBusy(true);
    try {
      const res = await copyReport(reportId);
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      navigate(`${BACK}/${res.id}`);
    } catch (err) {
      applyError(err);
    } finally {
      setBusy(false);
    }
  }

  async function submit() {
    setConfirmOpen(false);
    const needsSave = savedId === null || dirty;
    const id = needsSave ? await save(false) : savedId;
    if (id === null) return;
    setBusy(true);
    try {
      await submitReport(id);
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      // A report that was already open stays on the same address, so the form would keep the body it loaded (with the Team Lead it had
      // then). Reload it from the server so the submitted report shows who it was actually routed to; a new report changes address and mounts fresh.
      if (reportId === null) navigate(`${BACK}/${id}`, { replace: true, state: { notice: 'Submitted for approval.' } });
      else await onReload('Submitted for approval.');
    } catch (err) {
      applyError(err);
    } finally {
      setBusy(false);
    }
  }

  /** Takes a submitted, undecided report back to Draft; the page then reloads it as an editable draft. */
  async function withdraw() {
    setWithdrawOpen(false);
    if (savedId === null) return;
    setBusy(true);
    try {
      await withdrawReport(savedId);
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      await onReload('Report withdrawn. It is a draft again: edit it and submit it when it is ready.');
    } catch (err) {
      applyError(err);
    } finally {
      setBusy(false);
    }
  }

  const title = savedId === null ? 'New daily report' : (report?.title || `Report ${savedId}`);
  const disabled = !canEdit || busy;
  const reviewComment = report?.reviewComment?.trim() ? report.reviewComment : null;

  return (
    <div>
      <PageHeader
        title={title}
        subtitle="Daily status report"
        icon={ClipboardList}
        meta={report ? (
          <span style={{ display: 'inline-flex', gap: 10, alignItems: 'center', flexWrap: 'wrap' }}>
            <span style={statusPillStyle(STAGE_COLOR[stageOf(report)])}>{STAGE_LABEL[stageOf(report)]}</span>
            <span>Filed by {report.ownedByMe ? 'you' : report.ownerName}</span>
          </span>
        ) : undefined}
        actions={(
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            {canClone && reportId !== null && (
              <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, display: 'inline-flex', alignItems: 'center', gap: 6 }} disabled={busy || dirty} title={dirty ? 'Save your changes first' : 'Copy this report, then pick the new date'} onClick={() => void cloneThisReport()}>
                <Copy size={14} aria-hidden="true" /> Clone
              </button>
            )}
            <Link to={BACK} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, textDecoration: 'none', display: 'inline-flex', alignItems: 'center' }}>Back</Link>
          </div>
        )}
      />

      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
        {forbidden && (
          <div role="alert" style={noticeStyle('var(--risk)')}>
            <strong>You cannot change this report.</strong> {forbidden} The form is disabled.
          </div>
        )}
        {report && !report.editable && (
          <div role="note" style={noticeStyle('var(--info)')}>{readOnlyText(report)}</div>
        )}
        {reviewComment && report && (
          <div role="note" style={noticeStyle('var(--warn)')}>
            <div style={{ fontWeight: 600, marginBottom: 4 }}>{report.state === 'SENT_BACK' ? 'Rejected with this comment' : "Reviewer's comment"}</div>
            {(report.decidedByName || report.decidedAt) && (
              <div style={{ fontSize: 12, marginBottom: 6, opacity: 0.85 }}>
                {report.state === 'SENT_BACK' ? 'Rejected' : 'Decided'}
                {report.decidedByName ? ` by ${report.decidedByName}` : ''}
                {report.decidedAt ? ` on ${formatIstDateTime(report.decidedAt)}` : ''}
              </div>
            )}
            <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{reviewComment}</div>
          </div>
        )}
        {banner && (
          <div role={banner.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(banner.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>
            {banner.text}{banner.link ? ' ' : ''}
            {banner.link && <Link to={banner.link.to} style={{ color: 'var(--brand-bright)', fontWeight: 600 }}>{banner.link.label}</Link>}
            {banner.action && (
              <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, marginLeft: 10 }} onClick={banner.action.run}>{banner.action.label}</button>
            )}
          </div>
        )}

        {rules.length > 0 && (
          <section aria-label="Date rules" style={{ background: 'var(--panel)', border: '1px solid var(--warn)', borderRadius: 12, padding: '14px 18px' }}>
            <h2 style={{ margin: 0, fontSize: 14, fontWeight: 600, color: 'var(--warn)' }}>Date rules</h2>
            <ul style={{ margin: '8px 0 0', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
              {rules.map((r, n) => (
                <li key={`${r.code}:${n}`}>
                  {r.message}{' '}
                  {r.existingReportId ? <Link to={`${BACK}/${r.existingReportId}`} style={{ color: 'var(--brand-bright)', fontWeight: 600 }}>Open that report</Link> : null}
                </li>
              ))}
            </ul>
          </section>
        )}

        {view === 'preview' || (!canEdit && forbidden === null) ? (
          <div>
            {view === 'preview' && <h2 ref={headingRef} tabIndex={-1} style={{ margin: '0 0 12px', fontSize: 16, color: 'var(--txt)' }}>Review before submitting</h2>}
            <ReportPreview values={values} projectName={projectName} />
          </div>
        ) : (
          <div>
            <h2 ref={headingRef} tabIndex={-1} className="sr-only">Edit the report</h2>
            <DailyReportFields
              values={values} onChange={setValues} errorFor={errorFor} onTouch={onTouch} onEdit={onEdit} disabled={disabled}
              projects={projects} projectLocked={savedId !== null} projectName={projectName} sprintPlan={context ? context.sprints : undefined}
            />
          </div>
        )}

        {canEdit && (
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => void save(true)}>Save draft</button>
            {view === 'edit'
              ? <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={busy} onClick={() => setView('preview')}>Review &amp; preview</button>
              : <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={busy} onClick={() => setView('edit')}>Back to edit</button>}
            <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={busy} onClick={askToSubmit}>{report?.state === 'SENT_BACK' ? 'Resubmit for approval' : 'Submit for approval'}</button>
            {savedId !== null && (
              <button
                type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={busy || downloading || dirty}
                title={dirty ? 'Save the draft first: the Excel file is made from the saved report.' : undefined} onClick={() => void downloadExcel()}
              >Download Excel</button>
            )}
          </div>
        )}

        {!canEdit && forbidden === null && savedId !== null && (
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            {report?.canWithdraw && (
              <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => setWithdrawOpen(true)}>Withdraw report</button>
            )}
            <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={downloading} onClick={() => void downloadExcel()}>Download Excel</button>
          </div>
        )}
      </div>

      <ConfirmModal
        open={confirmOpen} onClose={() => setConfirmOpen(false)} onConfirm={() => void submit()}
        title="Submit this report?" confirmLabel="Submit" confirmTone="primary" initialFocus="cancel"
        message="Once submitted, the report is locked while it waits for approval. You can change it again only if it is sent back."
      />
      <ConfirmModal
        open={withdrawOpen} onClose={() => setWithdrawOpen(false)} onConfirm={() => void withdraw()}
        title="Withdraw this report?" confirmLabel="Withdraw" confirmTone="primary" initialFocus="cancel"
        message="The report goes back to a draft and leaves the approver's queue. You can edit it and submit it again; the approval starts again from the new submit."
      />
      {leaveDialog}
    </div>
  );
}

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

