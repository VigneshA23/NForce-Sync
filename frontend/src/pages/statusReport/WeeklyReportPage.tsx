import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { CalendarRange } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { useAuth } from '../../lib/auth';
import { extractError } from '../../lib/extractError';
import { useUnsavedChangesGuard } from '../../lib/useUnsavedChangesGuard';
import { btnNeutral, btnPrimary, btnSecondary, statusPillStyle } from '../../lib/uiStyles';
import { httpStatusOf, readRefusal, useReportContext, type RuleIssueDto } from '../../api/statusReport';
import {
  checkWeeklyRules, createWeeklyReport, generateWeeklyReport, submitWeeklyReport, updateWeeklyReport, withdrawWeeklyReport, useWeeklyBoard, useWeeklyReport, weeklyReportPath,
  type WeeklyReportDto,
} from '../../api/statusReportWeekly';
import { parseDate } from '../../lib/statusReport/dailyValidator';
import { isMonday, mondayOf, validateWeekly } from '../../lib/statusReport/weeklyValidator';
import { addDays, dmy } from '../../lib/statusReport/weekDates';
import { weekSprints } from '../../lib/statusReport/weekSprints';
import { DailyReportFields } from './DailyReportFields';
import { WeekRulesPanel, WeeklyPickStep } from './WeeklyPickStep';
import { ReportPreview } from './ReportPreview';
import { bodyFromValues, emptyValues, fieldId, fingerprint, valuesFromBody, type FormValues } from './reportForm';
import { STATE_COLOR, STATE_LABEL } from './statusReportUi';

type Banner = { kind: 'error' | 'ok'; text: string; link?: { to: string; label: string }; action?: { label: string; run: () => void } } | null;

/** Back to the Status Report page, on its Weekly tab. */
const BACK = '/status-report?tab=weekly';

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
 * The Weekly Report: /status-report/weekly/new (a new report: first "Choose the week", then the form built from the week's approved daily
 * reports) and /status-report/weekly/:id (open one, straight on the form). The sibling of the
 * Daily Report form, on the same fields: a week starts on its Monday, only the summary is required, and the server's week rules
 * (not open yet, not owed, one report per week) are shown as "Week rules". Whether the person may edit is the server's
 * answer (editable / readOnlyReason); every save and submit is checked by the server again. All report text is shown as plain text.
 */
export default function WeeklyReportPage() {
  const { id } = useParams();
  const [search] = useSearchParams();
  const { user } = useAuth();
  const reportId = id !== undefined && /^\d+$/.test(id) ? Number(id) : null;
  const isNew = id === undefined;
  const board = useWeeklyBoard();
  const report = useWeeklyReport(reportId);
  const [nonce, setNonce] = useState(0);
  const [carry, setCarry] = useState<string | null>(null);

  if (!isNew && reportId === null) return <Card title="Report not found" message="That address is not a report." />;

  if (isNew) {
    if (board.isLoading) return <Loading />;
    if (board.isError) {
      if (httpStatusOf(board.error) === 403) return <Card title="You cannot file a weekly report" message="You are not the Status Report POC of any project." />;
      return <Card title="Couldn't load your projects" message={extractError(board.error)} action={<RetryButton onClick={() => board.refetch()} />} />;
    }
    const projects = board.data?.projects.filter(p => p.canFile) ?? [];
    const wanted = Number(search.get('projectId'));
    const chosen = projects.find(p => p.projectId === wanted) ?? (projects.length === 1 ? projects[0] : undefined);
    const week = search.get('week') ?? '';   // the person picks the week on the first step unless a link carried it
    return (
      <ReportEditor
        key={`new:${nonce}`} reportId={null} report={null} projects={projects}
        initial={emptyValues(user?.name ?? '', chosen?.projectId ?? null, week)} onReload={async () => undefined} carriedNotice={null}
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
      key={`${r.id}:${nonce}`} reportId={r.id} report={r} projects={projects}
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
function readOnlyText(r: WeeklyReportDto): string {
  switch (r.readOnlyReason) {
    case 'SUPERSEDED': return "This report was replaced by a newer report for the same week after the project's POC changed. It is kept for reference and is read-only.";
    case 'NOT_OWNER': return `This report was filed by ${r.ownerName}. Only they can change it, so it is read-only for you.`;
    case 'NOT_POC': return 'You are no longer allowed to file for this project, so this report is read-only.';
    case 'LOCKED': return r.state === 'APPROVED'
      ? 'This report is approved and can no longer be changed.'
      : 'This report is waiting for approval and cannot be changed.';
    default: return 'This report is read-only.';
  }
}

interface EditorProps {
  reportId: number | null;
  report: WeeklyReportDto | null;
  initial: FormValues;
  projects: { projectId: number; projectName: string; nextRequired?: string | null }[];
  carriedNotice: string | null;
  /** The saved report changed under us (409): fetch it again and start the form from it. The message is shown afterwards. */
  onReload: (message: string) => Promise<void>;
}

function ReportEditor({ reportId, report, initial, projects, carriedNotice, onReload }: EditorProps) {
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
  const [generateOpen, setGenerateOpen] = useState(false);
  // A new report starts on "Choose the week"; a saved one opens on the form.
  const [stage, setStage] = useState<'pick' | 'form'>(reportId === null ? 'pick' : 'form');
  const [pickedDay, setPickedDay] = useState(initial.date);
  const [generatedNote, setGeneratedNote] = useState<string | null>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const firstRender = useRef(true);

  const canEdit = (report === null || report.editable) && forbidden === null;
  // Prepared by, Reviewed by (the Team Lead, as on a Daily report) and the sprints come from the server for the chosen project and week;
  // the person never types them. A week across two sprints shows both ("8, 9"); a missing next sprint is a note for the PM to add it.
  const context = useReportContext(typed.projectId ? Number(typed.projectId) : null, canEdit).data;
  const sprintsOfWeek = useMemo(() => weekSprints(context && String(context.projectId) === typed.projectId ? context.sprints : undefined, typed.date), [context, typed.projectId, typed.date]);
  const values = useMemo<FormValues>(() => {
    if (!(canEdit && context && String(context.projectId) === typed.projectId)) return typed;
    return { ...typed, preparedBy: context.preparedBy ?? '', reviewedBy: context.reviewedBy ?? '', sprint: sprintsOfWeek.sprint, sprintStart: sprintsOfWeek.start, sprintEnd: sprintsOfWeek.end };
  }, [typed, context, canEdit, sprintsOfWeek]);
  const dirty = canEdit && fingerprint(values) !== baseline;
  const { dialog: leaveDialog } = useUnsavedChangesGuard(dirty && stage === 'form');

  const projectName = report?.projectName ?? projects.find(p => String(p.projectId) === values.projectId)?.projectName ?? '';

  // ---- the validator (a copy of the server's): the "N to fix" panel and the field messages
  const issues = useMemo(() => validateWeekly(bodyFromValues(values)), [values]);
  const localByPath = useMemo(() => {
    const m: Record<string, string> = {};
    for (const i of issues) if (!(i.path in m)) m[i.path] = i.message;
    return m;
  }, [issues]);
  const errorFor = (path: string): string | undefined => {
    if (serverIssues[path]) return serverIssues[path];
    const seen = touched.has(path) || (path.startsWith('plan[') && touched.has('plan'));
    return showAll || seen ? localByPath[path] : undefined;
  };
  const onTouch = (path: string) => setTouched(prev => (prev.has(path) ? prev : new Set(prev).add(path)));
  const onEdit = (path: string) => {
    if (serverIssues[path]) setServerIssues(prev => Object.fromEntries(Object.entries(prev).filter(([k]) => k !== path)));
    if (path === 'details.date' || path === 'details.project') setRefusedRules(null);
    setBanner(b => (b?.kind === 'ok' ? null : b));
  };

  // ---- the server's week rules (not owed, not open, already filed) for the chosen project and week, shortly after they change.
  // ADVISORY only: Save and Submit never wait for it and the server checks every save and submit again. A response that arrives after
  // its effect was replaced (the week changed, or this report was just saved and so excludes itself now) is dropped, so a stale answer
  // (for example "already exists" seen while the draft it names is this very report) can never show.
  const ruleKey = `${values.projectId}|${values.date}`;
  useEffect(() => {
    if (!canEdit || !values.projectId || parseDate(values.date) === null || !isMonday(values.date)) return;
    const key = `${values.projectId}|${values.date}`;
    let stale = false;
    const t = setTimeout(() => {
      checkWeeklyRules({ projectId: Number(values.projectId), date: values.date }, savedId)
        .then(r => { if (!stale) setChecked({ key, issues: r.issues }); })
        .catch(err => { if (!stale && httpStatusOf(err) === 403) setForbidden(readRefusal(err).message || 'You are not allowed to file for this project.'); });
    }, 400);
    return () => { stale = true; clearTimeout(t); };
  }, [ruleKey, canEdit, savedId]);   // eslint-disable-line react-hooks/exhaustive-deps
  const advisory = checked?.key === ruleKey ? checked.issues : [];
  const rules = refusedRules ?? advisory;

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
      setBanner({ kind: 'error', text: 'This report breaks a week rule. See "Week rules" below.' });
      return;
    }
    if (r.status === 409) {
      setBanner({
        kind: 'error', text: r.message || 'The report could not be saved.',
        link: r.existingReportId ? { to: weeklyReportPath(r.existingReportId), label: 'Open that report' } : undefined,
      });
      if (r.reason === 'SUPERSEDED' || r.reason === 'BAD_STATE') {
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
      const res = savedId === null ? await createWeeklyReport(body) : await updateWeeklyReport(savedId, { ...bodyFromValues(values, version), expectedVersion: version });
      setSavedId(res.id);
      setVersion(res.version);
      setBaseline(fingerprint(values));
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      if (goToIt && savedId === null) navigate(weeklyReportPath(res.id), { replace: true, state: { notice: 'Draft saved.' } });
      else setBanner({ kind: 'ok', text: 'Draft saved.' });
      return res.id;
    } catch (err) {
      applyError(err);
      return null;
    } finally {
      setBusy(false);
    }
  }

  // ---- Generate: the week's approved daily reports merged into this report (the POC then edits it and submits)
  const canGenerate = values.projectId !== '' && parseDate(values.date) !== null && isMonday(values.date);
  const hasTyped = fingerprint(values) !== fingerprint(emptyValues('', values.projectId === '' ? null : Number(values.projectId), values.date));

  /** The first step: any day of the week was picked; the report is for that week's Monday. */
  function pickDay(iso: string) {
    setPickedDay(iso);
    setRefusedRules(null);
    setBanner(b => (b?.kind === 'ok' ? null : b));
    setValues(prev => ({ ...prev, date: mondayOf(iso) ?? '' }));
  }

  function askToGenerate() {
    if (!canGenerate) return;
    if (hasTyped) setGenerateOpen(true);
    else void generate();
  }

  async function generate() {
    setGenerateOpen(false);
    setBusy(true);
    setBanner(null);
    setRefusedRules(null);
    try {
      const res = await generateWeeklyReport(bodyFromValues(values), savedId);
      setValues(prev => valuesFromBody(res.body, Number(prev.projectId)));
      setServerIssues({});
      setTouched(new Set());
      setShowAll(false);
      setGeneratedNote(`Filled in from ${res.days.length} approved daily ${res.days.length === 1 ? 'report' : 'reports'} (${res.days.map(dmy).join(', ')}). Check every value and edit what you need.`);
      setStage('form');
    } catch (err) {
      const r = readRefusal(err);
      if (r.status === 409 && r.reason === 'RULES') {
        setRefusedRules(r.rules);
        setBanner({ kind: 'error', text: 'This week cannot be generated yet. See "Week rules" below.' });
      } else {
        applyError(err);
      }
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

  async function submit() {
    setConfirmOpen(false);
    const needsSave = savedId === null || dirty;
    const id = needsSave ? await save(false) : savedId;
    if (id === null) return;
    setBusy(true);
    try {
      await submitWeeklyReport(id);
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      // Same as the daily form: an already-open report keeps its address, so reload it to show the submitted report as the server has it.
      if (reportId === null) navigate(weeklyReportPath(id), { replace: true, state: { notice: 'Submitted for approval.' } });
      else await onReload('Submitted for approval.');
    } catch (err) {
      applyError(err);
    } finally {
      setBusy(false);
    }
  }

  /** Takes a submitted, undecided weekly report back to Draft; the page then reloads it as an editable draft. */
  async function withdraw() {
    setWithdrawOpen(false);
    if (savedId === null) return;
    setBusy(true);
    try {
      await withdrawWeeklyReport(savedId);
      void qc.invalidateQueries({ queryKey: ['status-report'] });
      await onReload('Report withdrawn. It is a draft again: edit it and submit it when it is ready.');
    } catch (err) {
      applyError(err);
    } finally {
      setBusy(false);
    }
  }

  const title = savedId === null ? 'New weekly report' : (report?.title || `Report ${savedId}`);
  const disabled = !canEdit || busy;
  const reviewComment = report?.reviewComment?.trim() ? report.reviewComment : null;
  const weekLabel = values.date && isMonday(values.date) ? `Week of ${dmy(values.date)} to ${dmy(addDays(values.date, 4))}` : null;

  const forbiddenEl = forbidden && (
    <div role="alert" style={noticeStyle('var(--risk)')}>
      <strong>You cannot change this report.</strong> {forbidden} The form is disabled.
    </div>
  );
  const bannerEl = banner && (
    <div role={banner.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(banner.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>
      {banner.text}{banner.link ? ' ' : ''}
      {banner.link && <Link to={banner.link.to} style={{ color: 'var(--brand-bright)', fontWeight: 600 }}>{banner.link.label}</Link>}
      {banner.action && (
        <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, marginLeft: 10 }} onClick={banner.action.run}>{banner.action.label}</button>
      )}
    </div>
  );

  if (stage === 'pick') {
    return (
      <div>
        <PageHeader
          title="New weekly report" subtitle="Weekly status report · Choose the week" icon={CalendarRange}
          actions={<Link to={BACK} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, textDecoration: 'none', display: 'inline-flex', alignItems: 'center' }}>Back</Link>}
        />
        <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
          {forbiddenEl}
          {bannerEl}
          <WeekRulesPanel rules={rules} />
          <WeeklyPickStep
            projects={projects} projectId={values.projectId} pickedDay={pickedDay} monday={isMonday(values.date) ? values.date : ''}
            busy={busy} canBuild={canEdit && canGenerate && advisory.length === 0}
            onProject={id => { setRefusedRules(null); setValues(prev => ({ ...prev, projectId: id })); }}
            onPickDay={pickDay} onBuild={() => void generate()}
          />
        </div>
        {leaveDialog}
      </div>
    );
  }

  return (
    <div>
      <PageHeader
        title={title}
        subtitle={weekLabel ? `Weekly status report · ${weekLabel}` : 'Weekly status report'}
        icon={CalendarRange}
        meta={report ? (
          <span style={{ display: 'inline-flex', gap: 10, alignItems: 'center', flexWrap: 'wrap' }}>
            <span style={statusPillStyle(STATE_COLOR[report.state])}>{STATE_LABEL[report.state]}</span>
            {report.late && <span style={statusPillStyle('var(--warn)')}>Late</span>}
            <span>Filed by {report.ownedByMe ? 'you' : report.ownerName}</span>
          </span>
        ) : undefined}
        actions={(
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <Link to={BACK} className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, textDecoration: 'none', display: 'inline-flex', alignItems: 'center' }}>Back</Link>
          </div>
        )}
      />

      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
        {forbiddenEl}
        {report && !report.editable && (
          <div role="note" style={noticeStyle('var(--info)')}>{readOnlyText(report)}</div>
        )}
        {report?.late && (
          <div role="note" style={noticeStyle('var(--warn)')}>
            This report is late: a week&apos;s report is due by the end of the following Monday. Late reports are still accepted.
          </div>
        )}
        {reviewComment && report && (
          <div role="note" style={noticeStyle('var(--warn)')}>
            <div style={{ fontWeight: 600, marginBottom: 4 }}>{report.state === 'SENT_BACK' ? 'Sent back with this comment' : "Reviewer's comment"}</div>
            <div style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{reviewComment}</div>
          </div>
        )}
        {bannerEl}

        <WeekRulesPanel rules={rules} />

        {view === 'preview' || (!canEdit && forbidden === null) ? (
          <div>
            {view === 'preview' && <h2 ref={headingRef} tabIndex={-1} style={{ margin: '0 0 12px', fontSize: 16, color: 'var(--txt)' }}>Review before submitting</h2>}
            <ReportPreview values={values} projectName={projectName} variant="weekly" />
          </div>
        ) : (
          <div>
            <h2 ref={headingRef} tabIndex={-1} className="sr-only">Edit the report</h2>
            {canEdit && canGenerate && (
              <div style={{ display: 'flex', gap: 12, alignItems: 'center', flexWrap: 'wrap', marginBottom: 14 }}>
                <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={askToGenerate}>
                  {busy ? 'Building…' : 'Rebuild from the approved daily reports'}
                </button>
                {generatedNote && <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{generatedNote}</span>}
              </div>
            )}
            <DailyReportFields
              values={values} onChange={setValues} errorFor={errorFor} onTouch={onTouch} onEdit={onEdit} disabled={disabled}
              projects={projects} projectLocked={savedId !== null} projectName={projectName} variant="weekly"
              weekSprintNote={canEdit ? { lines: sprintsOfWeek.lines, warning: sprintsOfWeek.warning } : undefined}
            />
          </div>
        )}

        {canEdit && (
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => void save(true)}>Save draft</button>
            {view === 'edit'
              ? <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={busy} onClick={() => setView('preview')}>Review &amp; preview</button>
              : <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} disabled={busy} onClick={() => setView('edit')}>Back to edit</button>}
            <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={busy} onClick={askToSubmit}>Submit for approval</button>
          </div>
        )}

        {!canEdit && savedId !== null && report?.canWithdraw && (
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={() => setWithdrawOpen(true)}>Withdraw report</button>
          </div>
        )}

        {canEdit && (
          <p style={{ margin: 0, fontSize: 12, color: 'var(--txt-mut)' }}>
            A week can be submitted from its last working day. The POC can file any owed week, however long ago it was.
          </p>
        )}
      </div>

      <ConfirmModal
        open={generateOpen} onClose={() => setGenerateOpen(false)} onConfirm={() => void generate()}
        title="Replace what you have typed?" confirmLabel="Rebuild" confirmTone="primary" initialFocus="cancel"
        message="Replace what you have typed with the information from the week's approved daily reports?"
      />
      <ConfirmModal
        open={confirmOpen} onClose={() => setConfirmOpen(false)} onConfirm={() => void submit()}
        title="Submit this weekly report?" confirmLabel="Submit" confirmTone="primary" initialFocus="cancel"
        message="Once submitted, the report is locked while it waits for approval. You can change it again only if it is sent back."
      />
      <ConfirmModal
        open={withdrawOpen} onClose={() => setWithdrawOpen(false)} onConfirm={() => void withdraw()}
        title="Withdraw this weekly report?" confirmLabel="Withdraw" confirmTone="primary" initialFocus="cancel"
        message="The report goes back to a draft and leaves the approver's queue. You can edit it and submit it again."
      />
      {leaveDialog}
    </div>
  );
}

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

