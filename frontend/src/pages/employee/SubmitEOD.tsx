import { DateStepper } from '../../components/DateStepper';
import { PageBackdrop, pageBackdropWrapperStyle } from '../../components/PageBackdrop';
import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { useSearchParams, Link } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { Plus, Trash2, AlertTriangle, CheckCircle, Clock, XCircle, Paperclip, X, Loader2, MessageCircleQuestion } from 'lucide-react';
import { useClarificationStatus } from '../../api/eodClarification';
import { ClarificationChatPopup } from '../../components/ClarificationChatPopup';
import { useToast } from '../../lib/toast';
import { useAuth } from '../../lib/auth';
import { todayISO, formatDate } from '../../lib/date';
import { effectiveLoggedHoursFor, shortfallLabel } from '../../lib/eodHours';
import { listProjects } from '../../api/projects';
import { useMyEmployeeProjects } from '../../api/employeeProjects';
import { useEntryPieces } from '../../api/approvalPieces';
import { listTaskCategories } from '../../api/taskCategories';
import {
  saveDraft, submitEntry, listEntries, getDayDefaults, markHoliday, clearHoliday, isAutoHolidayEntry,
  uploadEodAttachment, deleteEodAttachment, getEodAttachmentDataUrl, useWorkDate,
} from '../../api/eod';
import { DatePicker } from '../../components/DatePicker';
import { Dropdown } from '../../components/Dropdown';
import { GlobalLoader } from '../../components/GlobalLoader';
import { HOLIDAY_MESSAGE } from './dailyLogParts';
import { ConfirmModal } from '../../components/ConfirmModal';
import { TimeAdjustmentSection } from '../../components/timeAdjustment/TimeAdjustmentSection';
import { useTimeAdjustment } from '../../components/timeAdjustment/useTimeAdjustment';
import { BlockerReasonField, TaskStatusField } from '../../components/taskStatus/TaskStatusFields';
import { TASK_STATUS_COLOR, blockerReasonMessage, statusMissingMessage } from '../../components/taskStatus/taskStatus';
import { minutesLabel } from '../../components/timeAdjustment/timeAdjustment';
import type { EodEntryDto, EodTaskDto, EodAttachmentDto } from '../../api/eod';
import {
  ALLOWED_ATTACHMENT_TYPES, MAX_ATTACHMENTS_PER_TASK,
  fmtAttachmentSize, validateAttachmentFile, previewEodAttachment,
} from '../../lib/eodAttachments';

// ── Constants ──────────────────────────────────────────────────────────────────

const WORK_LOCATIONS = ['Office', 'Remote', 'Client Site', 'Field'];

/** Category name, renamed from 'Leave / Holiday' in V35 — Holiday is a day type now. */
const LEAVE = 'Leave';

const GROUP_PIECE_STATUS_CFG: Record<string, { color: string; label: string; Icon: typeof CheckCircle }> = {
  APPROVED: { color: '#2FB67C', label: 'Approved', Icon: CheckCircle },
  REJECTED: { color: '#E4373D', label: 'Rejected', Icon: XCircle },
  PENDING:  { color: '#9BA1AC', label: 'Pending',  Icon: Clock },
};

/**
 * Cap on every free-text field on this form (description, blocker reason, next-day plan,
 * remarks). Mirrored by @Size(max = 300) on SaveEodRequest/SaveEodTaskRequest, so the API
 * rejects an over-long value even if it bypasses this input.
 */
const MAX_TEXT_LEN = 300;

const DAY_TYPES = [
  { value: 'WORKING_DAY',       label: 'Working day' },
  { value: 'FIRST_HALF_LEAVE',  label: 'First Half Leave' },
  { value: 'SECOND_HALF_LEAVE', label: 'Second Half Leave' },
  { value: 'LEAVE',             label: 'Leave' },
  { value: 'HOLIDAY',           label: 'Holiday' },
  { value: 'WEEKEND',           label: 'Weekend' },
];

/** Labels for the two half-day leave types, reused by both the "no tasks" gate and messages. */
const HALF_LEAVE_LABELS: Record<string, string> = {
  FIRST_HALF_LEAVE:  'First Half Leave',
  SECOND_HALF_LEAVE: 'Second Half Leave',
};


/**
 * Fallback only — used for the one render before `dayDefaults` (below) has loaded, or if that
 * call fails. The REAL value comes from GET /api/eod/day-defaults, which now also returns
 * business_rule_config.standard_hours_per_day (read live by the backend on every call). That
 * endpoint isn't gated SUPERADMIN like /api/admin/business-rules, so an ordinary employee can
 * read it — see EodService.getDayDefaults. Kept in sync with EodService's own FALLBACK_HOURS_PER_DAY.
 */
const FALLBACK_HOURS_PER_DAY = 8;

/**
 * Hard ceiling for one day's logged hours. Distinct from the configured working hours cap, which
 * is only a reference — going over THAT is overtime and allowed. This bounds what is plausible
 * for a day: more than 24 hours is a typo. The floor for a Working Day/half-leave day is
 * dailyHoursCap/halfDayHoursCap (the configured Standard Working Hours), not a fixed number — see
 * requiredMinHours below. Mirrored server-side in EodService.
 */
const MAX_HOURS_PER_DAY = 24;

/**
 * Total minutes → "H.MM" for the "hrs expected" indicator's numerator — NOT decimal hours.
 * 45 minutes renders as ".45", not ".75" (which is what 45 minutes actually is in decimal
 * hours). `totalMinutes` needs no pre-rounding into an hours/minutes pair by the caller: any
 * value (e.g. 30 task-minutes + 45 adjustment-minutes = 75) rolls over into the next hour here.
 * Only ever used for DISPLAY — every real comparison (overtime, min/max-hours validation) uses
 * the actual decimal-hours value (totalMinutes / 60), never this string.
 */
function formatHrsMinutes(totalMinutes: number): string {
  const mins = Math.max(0, Math.round(totalMinutes));
  const hours = Math.floor(mins / 60);
  const remainder = mins % 60;
  return `${hours}.${String(remainder).padStart(2, '0')}`;
}


/**
 * Identifies a specific version of the server's entry for a date. Used to decide whether the
 * form still reflects what the server last said. `updatedAt` moves on every server-side change,
 * so a manager's reject produces a different signature and forces the form to re-populate.
 *
 * Compared as a parsed epoch millisecond, NOT the raw ISO string: the exact same instant comes
 * back formatted two different ways depending on which endpoint returned it — e.g. the draft-save
 * response's in-memory `OffsetDateTime.now()` serializes with the server's own zone offset and
 * nanosecond-scale fractional digits, while a subsequent GET re-reads the same TIMESTAMPTZ column
 * back from Postgres (which normalizes to UTC and microsecond precision), serializing as `...Z`
 * with one fewer fractional digit. Comparing those two strings for equality treats a genuinely
 * unchanged row as "different", which defeated this exact guard: the implicit draft-save that
 * fires on a task's first-ever attachment upload triggered a refetch whose string didn't match,
 * so the populate effect "helpfully" replaced the just-created task rows (fresh local IDs) out
 * from under the upload that was about to attach to the old one — silently dropping it. Comparing
 * epoch millis is immune to the formatting difference while still catching an actually later
 * timestamp.
 */
function entrySignature(date: string, entry?: EodEntryDto | null): string {
  return entry ? `${date}|${entry.id}|${entry.status}|${new Date(entry.updatedAt).getTime()}` : `${date}|none`;
}

// ── Local task row type ────────────────────────────────────────────────────────

interface TaskRow {
  localId: string;
  projectId: number | null;
  /** Code as saved on the entry. Survives an allocation ending, which would drop the
   *  project from the (allocation-scoped) dropdown and leave nothing to resolve against. */
  projectCode: string | null;
  taskCategoryId: number | null;
  categoryName: string | null;
  description: string;
  hours: string;
  taskStatus: string;
  blockerReason: string;
  supportNeeded: string;
  attachments: EodAttachmentDto[];
  /** Client-side validation error for THIS row's attach control — kept per-row so one task's
   *  bad file doesn't clobber another's error message. */
  attachError: string | null;
  /** Name of the file THIS row is currently uploading, or null when idle — drives the row's
   *  loading chip and blocks a second concurrent pick until this one settles. */
  uploadingFileName: string | null;
  /** Fraction (0–1) of uploadingFileName's bytes sent so far, or null before the browser has
   *  reported a first progress event. Ignored when uploadingFileName is null. */
  uploadProgress: number | null;
}

let rowSeq = 0;

function newRow(): TaskRow {
  return {
    localId:          `row-${++rowSeq}`,
    projectId:        null,
    projectCode:      null,
    taskCategoryId:   null,
    categoryName:     null,
    description:      '',
    hours:            '',
    taskStatus:       '', // no default — the employee must pick one
    blockerReason:    '',
    supportNeeded:    '',
    attachments:      [],
    attachError:      null,
    uploadingFileName: null,
    uploadProgress:   null,
  };
}

function rowFromDto(dto: EodTaskDto): TaskRow {
  return {
    localId:          `row-${++rowSeq}`,
    projectId:        dto.projectId,
    projectCode:      dto.projectCode,
    taskCategoryId:   dto.taskCategoryId,
    categoryName:     dto.categoryName,
    description:      dto.description ?? '',
    hours:            dto.hours != null ? String(dto.hours) : '',
    taskStatus:       dto.taskStatus ?? '', // no default — matches project/category/hours
    blockerReason:    dto.blockerReason ?? '',
    supportNeeded:    dto.supportNeeded ?? '',
    attachments:      dto.attachments ?? [],
    attachError:      null,
    uploadingFileName: null,
    uploadProgress:   null,
  };
}

// ── Status badge ───────────────────────────────────────────────────────────────

function StatusBadge({ status }: { status: string }) {
  const cfg: Record<string, { color: string; label: string; Icon: React.FC<{ size: number }> }> = {
    DRAFT:              { color: '#9BA1AC', label: 'Draft',              Icon: Clock },
    SUBMITTED:          { color: '#4C8DD6', label: 'Submitted',          Icon: Clock },
    APPROVED:           { color: '#2FB67C', label: 'Approved',           Icon: CheckCircle },
    PARTIALLY_APPROVED: { color: '#E0A93B', label: 'Partially Approved', Icon: AlertTriangle },
    REJECTED:           { color: '#E4373D', label: 'Rejected',           Icon: XCircle },
    MISSED:             { color: '#6B7280', label: 'Missed',             Icon: XCircle },
  };
  const { color, label, Icon } = cfg[status] ?? cfg.DRAFT;
  return (
    <span style={{
      display: 'inline-flex', alignItems: 'center', gap: 5,
      padding: '3px 10px', borderRadius: 20,
      background: `${color}18`, border: `1px solid ${color}40`,
      fontSize: 11, fontWeight: 500, color,
    }}>
      <Icon size={11} aria-hidden />
      {label}
    </span>
  );
}

// ── Form input primitives ──────────────────────────────────────────────────────

function Label({ children }: { children: React.ReactNode }) {
  return (
    <div className="eod-form-label">
      {children}
    </div>
  );
}

/** Required-field marker, matching the asterisk already used on the blocker-reason label. */
function Req() {
  return <span style={{ color: 'var(--brand-bright)' }}>*</span>;
}

/**
 * The one "Add task" control for the Tasks section.
 */
function AddTaskButton({ onClick, style }: { onClick: () => void; style?: React.CSSProperties }) {
  return (
    <button
      onClick={onClick}
      style={{
        display: 'flex', alignItems: 'center', gap: 6,
        padding: '8px 14px', borderRadius: 6,
        background: 'transparent', border: '1px dashed var(--line2)',
        color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer',
        transition: 'border-color 120ms, color 120ms',
        ...style,
      }}
      onMouseEnter={e => {
        (e.currentTarget as HTMLButtonElement).style.borderColor = 'var(--brand)';
        (e.currentTarget as HTMLButtonElement).style.color = 'var(--txt)';
      }}
      onMouseLeave={e => {
        (e.currentTarget as HTMLButtonElement).style.borderColor = 'var(--line2)';
        (e.currentTarget as HTMLButtonElement).style.color = 'var(--txt-mut)';
      }}
    >
      <Plus size={14} aria-hidden />
      Add task
    </button>
  );
}

// Hover/focus/placeholder/disabled live in the .eod-form-field class (index.css). The base values are
// inlined here too because read-only divs and DatePicker reuse inputStyle and cannot take the class.
const inputStyle: React.CSSProperties = {
  width: '100%', padding: '10px 12px', minHeight: 44,
  background: 'var(--eod-field-bg)', border: '1px solid var(--eod-field-border)',
  borderRadius: 10, color: 'var(--txt)', fontSize: 14,
  outline: 'none', boxSizing: 'border-box',
};

// Disabled look comes from .eod-form-field:disabled; no opacity so the text stays legible.
const disabledInputStyle: React.CSSProperties = inputStyle;

function Inp(props: React.InputHTMLAttributes<HTMLInputElement>) {
  return <input {...props} className={`eod-form-field ${props.className ?? ''}`} style={{ ...(props.disabled ? disabledInputStyle : inputStyle), ...props.style }} />;
}

function Txt(props: React.TextareaHTMLAttributes<HTMLTextAreaElement>) {
  return (
    <textarea {...props} className={`eod-form-field ${props.className ?? ''}`} style={{ ...inputStyle, resize: 'vertical', minHeight: 70, lineHeight: 1.5, ...props.style }} />
  );
}

/**
 * Live "n/300 characters used" hint under a capped textarea. Without it, maxLength silently
 * stops accepting input and the field just appears to freeze — this makes the reason visible,
 * and turns amber once the cap is actually reached.
 *
 * aria-live="polite" so screen readers hear the remaining count as it changes, rather than only
 * discovering the limit by hitting it.
 */
function CharCount({ value, max = MAX_TEXT_LEN }: { value: string; max?: number }) {
  const used = value.length;
  const atLimit = used >= max;
  return (
    <div
      aria-live="polite"
      className="eod-form-count"
      data-state={atLimit ? 'limit' : used >= max * 0.9 ? 'near' : undefined}
    >
      {used}/{max} characters used
    </div>
  );
}

// ── Attachment list (shared by the EOD-level and every task-level attach control) ──────────────

/** "Preview" is the only piece of this chip that's a link rather than decoration, so it needs
 *  its own hover affordance (underline + brighten) to read as clickable — a plain color-only
 *  button looks identical to inert label text next to it. */
function PreviewAttachmentLink({ onClick }: { onClick: () => void }) {
  const [hovered, setHovered] = useState(false);
  return (
    <button
      type="button"
      onClick={onClick}
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      style={{
        background: 'none', border: 'none', cursor: 'pointer', padding: '2px 2px 2px 4px', fontSize: 11,
        color: hovered ? 'var(--brand)' : 'var(--info)',
        textDecoration: hovered ? 'underline' : 'none',
      }}
    >
      Preview
    </button>
  );
}

function AttachmentList({
  attachments, onPreview, onRemove, readOnly, uploadingFileName, uploadProgress,
}: {
  attachments: EodAttachmentDto[];
  onPreview: (attachment: EodAttachmentDto) => void;
  onRemove: (id: number) => void;
  readOnly: boolean;
  /** Name of a file this scope is currently uploading, rendered as a trailing loading chip —
   *  the upload lifecycle's in-progress state. Omit/null when nothing is in flight. */
  uploadingFileName?: string | null;
  /** Fraction (0–1) of uploadingFileName's bytes sent so far — drives the chip's progress bar
   *  width. Null before the browser reports a first event (chip shows an indeterminate bar). */
  uploadProgress?: number | null;
}) {
  if (attachments.length === 0 && !uploadingFileName) return null;
  return (
    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, marginBottom: 8 }}>
      {attachments.map(a => (
        <span key={a.id} style={{
          display: 'inline-flex', alignItems: 'center', gap: 5, padding: '4px 6px 4px 9px', borderRadius: 20,
          background: 'var(--raised2)', border: '1px solid var(--line2)', fontSize: 11.5, color: 'var(--txt)',
        }}>
          <Paperclip size={11} aria-hidden="true" style={{ color: 'var(--txt-dim)', flexShrink: 0 }} />
          {a.fileName} <span style={{ color: 'var(--txt-dim)' }}>({fmtAttachmentSize(a.fileSize)})</span>
          <PreviewAttachmentLink onClick={() => onPreview(a)} />
          {!readOnly && (
            <button
              type="button"
              onClick={() => onRemove(a.id)}
              aria-label={`Remove ${a.fileName}`}
              style={{ display: 'flex', background: 'none', border: 'none', color: 'var(--txt-dim)', cursor: 'pointer', padding: 2 }}
            >
              <X size={11} aria-hidden="true" />
            </button>
          )}
        </span>
      ))}
      {/* Upload in progress — the loading state of the lifecycle. Two phases, both real (never a
          fixed fake delay):
          1. Sending — the bar's width tracks the byte count the browser's own upload progress
             event reports (see uploadEodAttachment's onProgress), so a 200 KB file's bar fills in
             a blink and a 10 MB one visibly tracks its transfer.
          2. Finishing — every byte is on the wire (fraction reaches 1) but the server hasn't
             answered yet (it's still writing the file). This can visibly outlast the send itself,
             so the bar switches to indeterminate and the label changes rather than sitting on a
             motionless "100%" that reads as hung.
          Success/failure resolve this into a real chip above (via the parent's onSuccess) or the
          row's attachError message. */}
      {uploadingFileName && (() => {
        const sending = uploadProgress != null && uploadProgress < 1;
        return (
          <span style={{
            display: 'inline-flex', alignItems: 'center', gap: 6, padding: '4px 9px', borderRadius: 20,
            background: 'var(--raised2)', border: '1px dashed var(--line2)', fontSize: 11.5, color: 'var(--txt-mut)',
          }}>
            <Loader2 size={11} className="nf-r-spin" aria-hidden="true" style={{ color: 'var(--info)', flexShrink: 0 }} />
            {sending ? <>Uploading {uploadingFileName}…</> : <>Finishing {uploadingFileName}…</>}
            <span style={{
              position: 'relative', width: 48, height: 4, borderRadius: 2, overflow: 'hidden',
              background: 'var(--line2)', flexShrink: 0,
            }}>
              <span style={{
                position: 'absolute', inset: '0 auto 0 0', height: '100%', borderRadius: 2,
                background: 'var(--info)',
                width: sending ? `${Math.round(uploadProgress! * 100)}%` : '35%',
                transition: sending ? 'width 150ms linear' : undefined,
                ...(sending ? {} : { animation: 'nf-r-indeterminate 1.1s ease-in-out infinite' }),
              }} />
            </span>
            {sending && <span>{Math.round(uploadProgress! * 100)}%</span>}
          </span>
        );
      })()}
    </div>
  );
}

// ── Main component ─────────────────────────────────────────────────────────────

export default function SubmitEOD() {
  const { user: currentUser } = useAuth();
  const { show: toast } = useToast();
  const qc = useQueryClient();
  const [searchParams] = useSearchParams();

  // Date selector. The default and the latest selectable date are the employee's current WORK date from the
  // server (their shift decides it, not midnight): on a 15:30-00:30 shift the 17th stays selected until 15:30 on
  // the 18th. `workDate` is live (it moves the calendar limit when the next shift starts); the default is latched
  // on first load so it can never swap the day under an employee who is mid-way through filling it in.
  const { data: workDateInfo, isLoading: loadingWorkDate } = useWorkDate();
  const workDate = workDateInfo?.workDate ?? todayISO();
  const [pickedDate, setPickedDate] = useState<string | null>(() => searchParams.get('date'));
  const [latchedWorkDate, setLatchedWorkDate] = useState<string | null>(null);
  if (latchedWorkDate === null && workDateInfo) setLatchedWorkDate(workDateInfo.workDate);
  const selectedDate = pickedDate ?? latchedWorkDate ?? workDate;

  // Entry state — updated from backend responses
  const [entryId, setEntryId] = useState<number | null>(null);
  const [entryStatus, setEntryStatus] = useState<string | null>(null);
  // True while the saved entry is a holiday the system recorded itself (APPROVED, never submitted). It is
  // not "submitted" in any sense, so it must not lock the form: the Day Type stays changeable.
  const [autoHoliday, setAutoHoliday] = useState(false);
  // The date for which the user deliberately moved off the calendar's Holiday. Stops the populate effect
  // from snapping the form back to Holiday (and re-recording it) while no entry exists for that date yet.
  const holidayOptOutDate = useRef<string | null>(null);
  // Open while the "discard what you have entered?" prompt is showing for a switch to Holiday.
  const [confirmHoliday, setConfirmHoliday] = useState(false);

  // Form fields
  const [dayType,      setDayType]      = useState('WORKING_DAY');
  const [workLocation, setWorkLocation] = useState('');
  const [nextDayPlan,  setNextDayPlan]  = useState('');
  const [remarks,      setRemarks]      = useState('');
  const [tasks,        setTasks]        = useState<TaskRow[]>([newRow()]);
  const [reviewerComment, setReviewerComment] = useState<string | null>(null);

  // Weekend only: "I worked on this day". Off (default) = a no-work weekend: the Tasks section is
  // hidden and nothing is validated or sent. On = the Tasks section appears with the normal task
  // validations and every logged hour counts as overtime. Reset whenever the date changes.
  const [weekendWorked, setWeekendWorked] = useState(false);

  // Time adjustment (Working day only) — state, rules and markup shared with the Daily Log.
  const ta = useTimeAdjustment({ date: selectedDate, dayType, onChange: () => setErrors([]) });

  // Validation errors (client-side)
  const [errors, setErrors] = useState<string[]>([]);
  const errorRef = useRef<HTMLDivElement>(null);

  // Track if form has been populated from the query for the current date
  // Signature of the server state already copied into the form — NOT just the date.
  //
  // Keying on the date alone meant a stale cached entry got applied first (React Query serves
  // cache immediately, so isLoading is false), and when the background refetch returned the real
  // status the effect bailed out as "already applied". Arriving from a rejection notification
  // therefore showed the form read-only until a hard refresh emptied the cache.
  //
  // updatedAt changes on every server-side mutation, so a genuinely newer entry re-populates
  // while a redundant refetch of identical state leaves in-progress edits alone.
  const appliedRef = useRef<string | null>(null);
  const selectedDateRef = useRef(selectedDate);
  useEffect(() => { selectedDateRef.current = selectedDate; }, [selectedDate]);

  // Records the day as a holiday without Save Draft / Submit. Idempotent on the server, so a refresh or a
  // repeated trigger returns the same entry instead of creating another.
  const holidayMutation = useMutation({
    mutationFn: (date: string) => markHoliday(date),
    onSuccess: (entry, date) => {
      // Ignore a late response for a date the user has already moved away from.
      if (date !== selectedDateRef.current) return;
      setEntryId(entry.id);
      setEntryStatus(entry.status);
      setAutoHoliday(true);
      appliedRef.current = entrySignature(date, entry);
      qc.invalidateQueries({ queryKey: ['eod'] });
    },
    onError: (err: unknown) => toast(extractError(err), 'error'),
  });

  const clearHolidayMutation = useMutation({
    mutationFn: (date: string) => clearHoliday(date),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['eod'] }),
    onError: (err: unknown) => toast(extractError(err), 'error'),
  });

  function recordHoliday() { holidayMutation.mutate(selectedDate); }

  // ── Backend queries ───────────────────────────────────────────────────────

  // Scoped to this user's allocations as of the selected date, so the key must include it.
  const { data: projects = [], isLoading: loadingProjects } = useQuery({
    queryKey: ['projects', 'mine', selectedDate],
    queryFn:  () => listProjects(selectedDate),
    staleTime: 5 * 60_000,
  });

  const { data: categories = [], isLoading: loadingCategories } = useQuery({
    queryKey: ['task-categories'],
    queryFn:  listTaskCategories,
    staleTime: 5 * 60_000,
  });

  const { data: entries = [], isLoading: loadingEntry } = useQuery({
    queryKey: ['eod', selectedDate],
    queryFn:  () => listEntries(undefined, selectedDate, selectedDate),
  });

  // Day Type / Work Location auto-population source for the selected date — holiday calendar
  // today, extensible to leave/shift sources later without touching the populate effect below.
  // Only ever consulted when there's no saved entry for the date (see the effect); a saved
  // entry's own values always win.
  //
  // Also carries workingHoursPerDay (a live Super Admin Business Rules value — see
  // dailyHoursCap below), which must never look stale, so staleTime:0 overrides the 30s
  // default in main.tsx's QueryClient: every remount or window refocus (React Query's default
  // refetchOnMount/refetchOnWindowFocus behavior only refetches when data IS stale) hits the
  // network again instead of serving a cached value from before a Business Rules change.
  // Same pattern as notifications.ts's own staleTime:0 override.
  const { data: dayDefaults, isLoading: loadingDayDefaults } = useQuery({
    queryKey: ['eod', 'day-defaults', selectedDate],
    queryFn:  () => getDayDefaults(selectedDate),
    staleTime: 0,
  });

  // The Super Admin's configured Standard Working Hours (Business Rules → Time & Attendance),
  // read fresh on every day-defaults fetch — a single global value, not scoped by role,
  // department, or entry date. Same source EodService.dailyHoursCap() reads server-side, so the
  // "X / Y hrs" target below and the server's minimum-hours rejection can never disagree.
  const dailyHoursCap = dayDefaults?.workingHoursPerDay ?? FALLBACK_HOURS_PER_DAY;

  const { data: myProjects = [] } = useMyEmployeeProjects(selectedDate);
  const { data: entryPieces = [] } = useEntryPieces(
    entryStatus === 'SUBMITTED' || entryStatus === 'PARTIALLY_APPROVED' || entryStatus === 'REJECTED'
      ? entryId : null,
  );

  // The error list renders above the form, so pressing Submit from the bottom of a long task list
  // showed nothing at all until you scrolled up. Bring it into view instead. Same scrollIntoView
  // pattern the Approvals row-highlight uses.
  useEffect(() => {
    if (errors.length === 0) return;
    errorRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }, [errors]);

  // ── Populate form when entry loads for the selected date ──────────────────

  useEffect(() => {
    // Also wait on dayDefaults so a fresh date doesn't flash WORKING_DAY/Office before the
    // holiday check resolves and immediately flips it to HOLIDAY.
    if (loadingEntry || loadingDayDefaults) return;

    const entry: EodEntryDto | undefined = entries[0];
    const signature = entrySignature(selectedDate, entry);
    if (appliedRef.current === signature) return; // same server state already in the form
    appliedRef.current = signature;

    if (entry) {
      setEntryId(entry.id);
      setEntryStatus(entry.status);
      setAutoHoliday(isAutoHolidayEntry(entry));
      // The server rejects any day type but WEEKEND on a locked weekend date, so an editable
      // entry that predates the lock is shown (and re-saved) as Weekend. A submitted one keeps
      // the day type it was actually filed under.
      const entryEditable = entry.status === 'DRAFT' || entry.status === 'REJECTED';
      setDayType(entryEditable && dayDefaults?.dayType === 'WEEKEND'
        ? 'WEEKEND'
        : (entry.dayType ?? 'WORKING_DAY'));
      ta.load(entry);
      setWorkLocation(entry.workLocation ?? '');
      setNextDayPlan(entry.nextDayPlan ?? '');
      setRemarks(entry.remarks ?? '');
      setReviewerComment(entry.reviewerComment ?? null);

      setTasks(entry.tasks.length > 0
        ? entry.tasks.map(t => rowFromDto(t))
        : [newRow()],
      );
      // Entries saved before weekend_worked existed carry only their tasks, so fall back to that.
      setWeekendWorked(entry.weekendWorked === true || entry.tasks.length > 0);
      // A holiday still sitting as an editable draft (saved before holidays were automatic) is recorded now.
      if (entryEditable && entry.dayType === 'HOLIDAY') recordHoliday();
    } else {
      setEntryId(null);
      setEntryStatus(null);
      setAutoHoliday(false);
      // No saved entry for this date yet — auto-populate from the resolved source of truth
      // (holiday calendar today) rather than hardcoding, falling back to Working day/Office
      // when nothing overrides it for this date.
      // The user may have moved this date off a calendar holiday; that choice stands until a date change.
      const optedOut = holidayOptOutDate.current === selectedDate && dayDefaults?.dayType === 'HOLIDAY';
      const defaultDayType = optedOut ? 'WORKING_DAY' : (dayDefaults?.dayType ?? 'WORKING_DAY');
      setDayType(defaultDayType);
      ta.reset();
      setWorkLocation(dayDefaults?.workLocation ?? '');
      setNextDayPlan('');
      setRemarks('');
      setReviewerComment(null);
      setTasks([newRow()]);
      setWeekendWorked(false);
      // Calendar holiday: record it straight away, no Save Draft / Submit.
      if (defaultDayType === 'HOLIDAY') recordHoliday();
    }
    setErrors([]);
  }, [entries, loadingEntry, selectedDate, categories, dayDefaults, loadingDayDefaults]); // eslint-disable-line react-hooks/exhaustive-deps -- ta.load/reset only set state

  // Clear the applied signature when the date changes so the next query result repopulates
  function handleDateChange(d: string) {
    appliedRef.current = null;
    holidayOptOutDate.current = null;
    setPickedDate(d);
    setErrors([]);
  }

  /** Anything on screen that switching to Holiday would throw away. */
  function hasEnteredContent(): boolean {
    return nextDayPlan.trim() !== '' || remarks.trim() !== '' || tasks.some(t =>
      t.projectId != null || t.taskCategoryId != null || t.description.trim() !== ''
      || t.hours !== '' || t.attachments.length > 0);
  }

  function applyHoliday() {
    holidayOptOutDate.current = null;
    setDayType('HOLIDAY');
    setTasks([newRow()]);
    setNextDayPlan('');
    setRemarks('');
    setWorkLocation('');
    setWeekendWorked(false);
    ta.reset();
    setErrors([]);
    recordHoliday();
  }

  function handleDayTypeChange(next: string) {
    if (next === 'HOLIDAY' && dayType !== 'HOLIDAY') {
      if (hasEnteredContent()) { setConfirmHoliday(true); return; }
      applyHoliday();
      return;
    }
    if (dayType === 'HOLIDAY' && next !== 'HOLIDAY') {
      // Leaving Holiday: drop the auto-recorded entry so the normal flow starts from a clean slate.
      holidayOptOutDate.current = selectedDate;
      if (entryId != null) clearHolidayMutation.mutate(selectedDate);
      setEntryId(null);
      setEntryStatus(null);
      setAutoHoliday(false);
      setReviewerComment(null);
      appliedRef.current = entrySignature(selectedDate, undefined);
    }
    setDayType(next);
    // A fresh switch into (or out of) Weekend starts as a no-work day again.
    setWeekendWorked(false);
    // A holiday and a full-day leave carry no work location — but a half-day leave still does,
    // since the other half of the day is still worked.
    const nextIsWorkDay = next === 'WORKING_DAY' || next === 'FIRST_HALF_LEAVE' || next === 'SECOND_HALF_LEAVE';
    if (!nextIsWorkDay) setWorkLocation('');
    // A time adjustment only exists on a full working day — leaving one behind would submit an
    // adjustment the form no longer shows. The server clears it too.
    if (next !== 'WORKING_DAY') ta.reset();
    setErrors([]);
  }

  // ── Derived state ─────────────────────────────────────────────────────────

  // An auto-recorded holiday is APPROVED but was never submitted, so it must not lock the Day Type dropdown.
  const isReadOnly   = !autoHoliday && (entryStatus === 'SUBMITTED' || entryStatus === 'APPROVED' || entryStatus === 'MISSED' || entryStatus === 'PARTIALLY_APPROVED');
  const isEditable   = !isReadOnly;
  const isDateLocked = false;
  // A submitted entry is already fully locked by isReadOnly above (isEditable() on the backend
  // only allows DRAFT/REJECTED) — a TL-requested clarification doesn't change that, it's purely
  // an explanatory reason shown on top of the existing "submitted, awaiting review" lock.
  const { data: clarificationStatus } = useClarificationStatus(
    entryId ?? undefined, 'employee', entryStatus === 'SUBMITTED',
  );
  const hasOpenClarification = clarificationStatus?.open === true;
  const [chatOpen, setChatOpen] = useState(false);
  const totalHours   = tasks.reduce((sum, t) => sum + (parseFloat(t.hours) || 0), 0);
  const catMap       = new Map(categories.map(c => [c.id, c]));

  const projectLeadMap = useMemo(() => {
    const m = new Map<number, { leadName: string | null; leadId: number | null; pmName: string | null }>();
    for (const p of myProjects) {
      m.set(p.id, { leadName: p.leadName, leadId: p.leadId, pmName: p.pmName });
    }
    return m;
  }, [myProjects]);

  const projectGroups = useMemo(() => {
    const seen = new Set<string>();
    const groups: Array<{
      projectId: number | null;
      projectCode: string | null;
      projectName: string | null;
      reviewerLabel: string;
    }> = [];
    for (const task of tasks) {
      const key = task.projectId == null ? '__none__' : String(task.projectId);
      if (seen.has(key)) continue;
      seen.add(key);
      if (task.projectId === null) {
        groups.push({ projectId: null, projectCode: null, projectName: null, reviewerLabel: 'Your Reporting Manager' });
      } else {
        const proj = projects.find(p => p.id === task.projectId);
        const info = projectLeadMap.get(task.projectId);
        let reviewerLabel: string;
        if (info?.leadId != null && info.leadId === currentUser?.id) {
          reviewerLabel = 'Your Reporting Manager';
        } else if (info?.leadId != null && info?.leadName) {
          reviewerLabel = info.leadName;
        } else if (info?.pmName) {
          reviewerLabel = `${info.pmName} (Project Manager)`;
        } else {
          reviewerLabel = 'Admin Group';
        }
        groups.push({
          projectId: task.projectId,
          projectCode: proj?.code ?? task.projectCode,
          projectName: proj?.name ?? null,
          reviewerLabel,
        });
      }
    }
    return groups;
  }, [tasks, projects, projectLeadMap, currentUser?.id]);

  const approvedProjectIds = useMemo(
    () => new Set(
      entryPieces
        .filter(p => p.status === 'APPROVED' && p.projectId != null)
        .map(p => p.projectId as number),
    ),
    [entryPieces],
  );

  // Gates the entry spinner/form-body split below — also waits on dayDefaults so the form
  // doesn't render with stale field values for the beat before auto-population runs.
  // Also waits for the work date when no date was asked for, so the form never flashes the wrong day first.
  const formLoading = loadingEntry || loadingDayDefaults || (loadingWorkDate && pickedDate === null);

  const isHoliday  = dayType === 'HOLIDAY';
  const isLeaveDay = dayType === 'LEAVE';
  // A half-day leave still has a worked half — tasks and a work location are required, just
  // like a working day, only the minimum-hours bar (below) is lower. Deliberately NOT folded
  // into isNonWorkDay, which is reserved for days with nothing at all to log.
  const isHalfLeave = dayType === 'FIRST_HALF_LEAVE' || dayType === 'SECOND_HALF_LEAVE';
  // Leave now reuses the Holiday "nothing to log" treatment: no tasks, no work location,
  // no time adjustment. Neither day type has productive work to enter.
  const isNonWorkDay = isHoliday || isLeaveDay;
  // A weekend is a non-working day too, but — unlike Holiday/Leave — it still shows the Tasks
  // section: any task logged there is optional overtime, so it is deliberately NOT folded into
  // isNonWorkDay (which hides the whole Tasks section, see the render below).
  const isWeekend = dayType === 'WEEKEND';
  const workLocDisabled = isNonWorkDay || isWeekend;
  // The server decides what counts as a weekend (Business Rules weekend rule, holidays win), so
  // the lock reads its answer instead of re-deriving it from getDay(): Day Type is pinned to
  // Weekend and cannot be changed. A working Saturday under SUN_ONLY, or a weekend holiday, is
  // not locked.
  const weekendLocked = dayDefaults?.dayType === 'WEEKEND';
  // A weekend with no work carries no tasks at all; only "I worked on this day" brings them back.
  const noWorkWeekend = isWeekend && !weekendWorked;

  // ── Time adjustment derived state (state, rules and markup live in components/timeAdjustment) ──
  const { adjMins, adjActive } = ta;
  // A half-day leave is only expected to cover half the standard day, so that half — not the
  // full dailyHoursCap — is both its minimum-hours floor and its overtime reference. Mirrors
  // EodService.halfDayHoursCap()/applyOvertime.
  const halfDayHoursCap = dailyHoursCap / 2;
  // The TARGET never moves for a time adjustment — only which hours count as "logged" does (see
  // totalMinutesLogged below). Mirrors EodService.applyOvertime, which keeps its `reference`
  // fixed and adds the adjustment to the worked-hours side of the comparison instead.
  // A weekend has no baseline at all — the target is 0, so any hours logged are entirely
  // overtime, mirroring EodService.applyOvertime's zeroed reference for DayType.WEEKEND.
  const expectedHrs  = isWeekend ? 0 : (isHalfLeave ? halfDayHoursCap : dailyHoursCap);
  // Logged hours for the day = task rows + an active time adjustment's duration, counted in
  // whole minutes so a rollover (e.g. 30 task-minutes + 45 adjustment-minutes = 75) correctly
  // carries into the next hour instead of ever showing a 60+ minute remainder. This is the value
  // used for BOTH the "hrs expected" indicator (formatted specially, see formatHrsMinutes) and
  // the real decimal-hours arithmetic below (overtime, min/max-hours validation) — never the
  // formatted STRING. Mirrors EodService.applyOvertime/validateLoggedDay.
  const totalMinutesLogged = Math.round(totalHours * 60) + (adjActive ? adjMins : 0);
  // The decimal value is NOT totalMinutesLogged / 60: that rounds the typed task hours to whole minutes
  // (7.99h became 479 min = 7.983h, so the shortfall showed 0.02 instead of 0.01). Task hours stay exact and an
  // adjustment is credited as hours rounded to 2 decimals — exactly what EodService.validateLoggedDay does, so
  // the number on screen can never disagree with the server's accept/reject. totalMinutesLogged above is only
  // for the "H.MM" indicator.
  const effectiveLoggedHours = effectiveLoggedHoursFor(totalHours, adjMins, adjActive);
  const overtimeHrs  = Math.max(0, effectiveLoggedHours - expectedHrs);
  const hasOvertime  = !isNonWorkDay && overtimeHrs > 0.001;
  // Pre-emptively disables Submit (not just an error after clicking) once logged hours are below
  // the day's required target. `expectedHrs` IS the required minimum for a Working Day/half-leave
  // day (it's 0 only for Weekend, which has no floor) — see validate()'s requiredMinHours, which
  // computes the identical value for the server-mirrored backstop check on submit.
  const hoursShort   = !isNonWorkDay && !isWeekend && effectiveLoggedHours < expectedHrs - 0.001;
  // Shown to 2 decimals, rounded UP so a real shortfall never reads as 0.00 (see lib/eodHours).
  const hoursShortLabel = shortfallLabel(expectedHrs, effectiveLoggedHours);


  // ── Mutations ──────────────────────────────────────────────────────────────

  const draftMutation = useMutation({
    mutationFn: saveDraft,
    // No toast here. Submit reuses this mutation to persist the form before submitting, and a
    // mutate()-level onSuccess does NOT replace this one — both run — so a toast here surfaced
    // "Draft saved" alongside "EOD submitted successfully" on every submit. The toast belongs to
    // the button the user actually pressed, so it lives in handleSaveDraft instead.
    onSuccess: (entry) => {
      setEntryId(entry.id);
      setEntryStatus(entry.status);
      setReviewerComment(null);
      appliedRef.current = entrySignature(selectedDate, entry); // our own refetch is a no-op
      qc.invalidateQueries({ queryKey: ['eod'] });
    },
    onError: (err: unknown) => {
      const msg = extractError(err);
      toast(msg, 'error');
    },
  });

  const submitMutation = useMutation({
    mutationFn: (id: number) => submitEntry(id),
    onSuccess: (entry) => {
      setEntryStatus(entry.status);
      appliedRef.current = entrySignature(selectedDate, entry);
      qc.invalidateQueries({ queryKey: ['eod'] });
      toast('EOD submitted successfully');
    },
    onError: (err: unknown) => {
      toast(extractError(err), 'error');
    },
  });

  // ── Attachments ────────────────────────────────────────────────────────────
  // Uploads always go up as EOD-level (no taskId) — a task row has no stable server id from the
  // frontend's perspective (every eod_task row is destroyed and recreated on each Save Draft, so
  // the app never tracks one client-side; see EodService.saveDraft). Task-level association is
  // carried entirely through buildRequest()'s per-task attachmentIds, which the server re-points
  // to the freshly-created task row on the next save — see EodAttachmentService.reassignForSave.

  const uploadMutation = useMutation({
    mutationFn: ({ file, entryId: id, onProgress }: {
      file: File; entryId: number; onProgress: (fraction: number) => void;
    }) => uploadEodAttachment(id, file, undefined, onProgress),
  });
  const deleteAttachmentMutation = useMutation({
    mutationFn: (attachmentId: number) => deleteEodAttachment(attachmentId),
  });

  /** Runs `onReady(entryId)` once an entry id exists — saving a draft first if none does yet,
   *  the same implicit-save-before-continuing pattern handleSubmit already uses. `onFail` covers
   *  that implicit draft save failing (draftMutation's own onError already toasts the generic
   *  message; this lets a caller also clear its own in-flight state, e.g. an upload spinner that
   *  would otherwise spin forever since onReady never fires). */
  function withEntryId(onReady: (id: number) => void, onFail?: (err: unknown) => void) {
    if (entryId != null) { onReady(entryId); return; }
    draftMutation.mutate(buildRequest(), { onSuccess: (entry) => onReady(entry.id), onError: onFail });
  }

  function handleTaskFileSelected(localId: string, e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    const row = tasks.find(t => t.localId === localId);
    if (!row) return;
    const err = validateAttachmentFile(file, row.attachments.length, MAX_ATTACHMENTS_PER_TASK);
    if (err) { updateTask(localId, { attachError: err }); return; }
    // Loading state — the chip in AttachmentList picks this up immediately, before the network
    // round trip even starts.
    updateTask(localId, { attachError: null, uploadingFileName: file.name, uploadProgress: null });
    const onUploadFail = (err2: unknown) => updateTask(localId, {
      attachError: extractError(err2), uploadingFileName: null, uploadProgress: null,
    });
    withEntryId(id => {
      uploadMutation.mutate({
        file, entryId: id,
        onProgress: fraction => updateTask(localId, { uploadProgress: fraction }),
      }, {
        onSuccess: dto => {
          setTasks(prev => prev.map(t =>
            t.localId === localId
              ? { ...t, attachments: [...t.attachments, dto], uploadingFileName: null, uploadProgress: null }
              : t));
          // Success state — brief confirmation toast, on top of the new chip appearing in the list.
          toast(`"${dto.fileName}" attached`);
        },
        onError: onUploadFail,
      });
    }, onUploadFail);
  }

  function handleRemoveTaskAttachment(localId: string, attachmentId: number) {
    deleteAttachmentMutation.mutate(attachmentId, {
      onSuccess: () => setTasks(prev => prev.map(t =>
        t.localId === localId ? { ...t, attachments: t.attachments.filter(a => a.id !== attachmentId) } : t)),
      onError: err => updateTask(localId, { attachError: extractError(err) }),
    });
  }

  async function handlePreviewAttachment(attachment: EodAttachmentDto) {
    try {
      await previewEodAttachment(
        attachment,
        () => getEodAttachmentDataUrl(attachment.id),
        extractError,
      );
    } catch (err) {
      toast(extractError(err), 'error');
    }
  }

  // ── Client-side validation ────────────────────────────────────────────────

  function validate(): string[] {
    // A holiday or a leave day logs nothing, so every task and hours check is skipped
    // outright rather than satisfied with empty rows.
    if (isNonWorkDay) return [];

    const errs: string[] = [];

    // A no-work weekend has nothing to validate: no tasks, no hours, no plan.
    if (noWorkWeekend) return errs;

    // Required only when the field is actually enabled. A holiday and leave day both
    // disable and clear it, so demanding it there would make those days unsubmittable.
    if (!workLocDisabled && !workLocation) {
      errs.push('Work location is required.');
    }

    // Optional on a Weekend — adding an OT task doesn't turn it into a normal working day, and a
    // day off with nothing logged has no "tomorrow" to plan for either way.
    if (!isWeekend && !nextDayPlan.trim()) {
      errs.push('Next-day plan is required.');
    }

    // Reaching here on a weekend means "I worked on this day" is on, so the rows go through the
    // same required-field checks a Working Day row gets (blank placeholder rows included).
    const activeTasks = tasks;

    if (activeTasks.length === 0) {
      errs.push(isHalfLeave
        ? `At least one task row is required for ${HALF_LEAVE_LABELS[dayType]}.`
        : isWeekend
          ? 'At least one task row is required when you worked on a weekend.'
          : 'At least one task row is required for a working day.');
      return errs;
    }
    activeTasks.forEach((t, i) => {
      const n = i + 1;
      // A task row can still carry the "Leave" category on an otherwise Working day
      // (e.g. a few hours of leave taken during a working day) — unrelated to the
      // Day Type dropdown, so this per-row handling is unchanged.
      const leaveRow = t.categoryName === LEAVE;
      if (!t.taskCategoryId) errs.push(`Task ${n}: category is required.`);
      // Leave is not project work, so a project is required only on real work rows.
      if (!leaveRow && !t.projectId) errs.push(`Task ${n}: project is required.`);
      // Status now defaults to blank, so it has to be chosen. A leave row is forced to COMPLETED
      // and its select is disabled, so it never trips this.
      const statusMsg = statusMissingMessage('Task', n, t.taskStatus);
      if (statusMsg) errs.push(statusMsg);
      if (leaveRow && (t.projectId || t.taskStatus !== 'COMPLETED')) {
        errs.push(`Row #${n}: Leave rows cannot have a project set.`);
      }
      if (t.hours === '' || isNaN(parseFloat(t.hours))) errs.push(`Task ${n}: hours are required.`);
      if (parseFloat(t.hours) < 0) errs.push(`Task ${n}: hours cannot be negative.`);
      const blockerMsg = blockerReasonMessage('Task', n, t.taskStatus, t.blockerReason);
      if (blockerMsg) errs.push(blockerMsg);
    });
    // Exceeding the day's EXPECTED hours is overtime, surfaced to the manager on submit, never a
    // reason to block. These are different: they bound what is required/plausible for a day. A
    // Working Day's floor is the full dailyHoursCap (the configured Standard Working Hours); a
    // half-day leave's floor is half of it — OT hours logged on top never lower either (see
    // halfDayHoursCap above / EodService.validateLoggedDay). A Weekend has no floor at all —
    // anything logged there is pure overtime, never counted against a minimum (mirrors
    // EodService.validateLoggedDay skipping WEEKEND the same way it already skips LEAVE). A time
    // adjustment's minutes count toward logged hours here too, same as the "hrs expected"
    // indicator and the backend's validateLoggedDay — effectiveLoggedHours, not the raw
    // task-only totalHours. This same check also disables the Submit button pre-emptively — see
    // hoursShort below — so in practice this branch is a defence-in-depth backstop.
    const requiredMinHours = isHalfLeave ? halfDayHoursCap : dailyHoursCap;
    if (!isWeekend && effectiveLoggedHours < requiredMinHours - 0.001) {
      errs.push(isHalfLeave
        ? `Minimum ${requiredMinHours.toFixed(2)} hours required for ${HALF_LEAVE_LABELS[dayType]} - you've logged ${effectiveLoggedHours.toFixed(2)} hours.`
        : `Minimum ${requiredMinHours.toFixed(2)} hours required for a working day - you've logged ${effectiveLoggedHours.toFixed(2)} hours.`);
    }
    if (effectiveLoggedHours > MAX_HOURS_PER_DAY + 0.001) {
      errs.push(`Total hours (${effectiveLoggedHours.toFixed(2)}) cannot exceed ${MAX_HOURS_PER_DAY} for a single day.`);
    }
    errs.push(...ta.validate());
    return errs;
  }


  // ── Action handlers ───────────────────────────────────────────────────────

  function buildRequest() {
    return {
      entryDate:    selectedDate,
      dayType,
      // Only ever sent on a working day with a shift; the server clears it otherwise anyway.
      ...ta.payload(),
      // Never send a location the day type doesn't allow. The server also nulls it for a
      // holiday, but sending it would be a lie about what the form showed.
      workLocation: workLocDisabled ? null : (workLocation || null),
      // WEEKEND only; undefined (omitted) for every other day type.
      weekendWorked: isWeekend ? weekendWorked : undefined,
      nextDayPlan:  nextDayPlan  || null,
      remarks:      remarks      || null,
      // A holiday, leave day or no-work weekend carries no rows at all; the server discards any
      // it receives anyway.
      tasks: (isNonWorkDay || noWorkWeekend) ? [] : tasks.map(t => ({
        projectId:      t.projectId,
        taskCategoryId: t.taskCategoryId,
        description:    t.description || null,
        hours:          parseFloat(t.hours) || 0,
        taskStatus:     t.taskStatus || null, // '' would fail enum parsing server-side
        blockerReason:  t.blockerReason || null,
        supportNeeded:  t.supportNeeded || null,
        attachmentIds:  t.attachments.map(a => a.id),
      })),
      // No EOD-level attachment area anymore — every attachment is scoped to a task row.
      attachmentIds: [],
    };
  }

  function handleSaveDraft() {
    setErrors([]);
    // Toast lives here rather than on the mutation so it only fires for an explicit Save draft,
    // not for the save that Submit performs on the way through.
    draftMutation.mutate(buildRequest(), {
      onSuccess: () => toast('Draft saved'),
    });
  }

  function handleSubmit() {
    const errs = validate();
    if (errs.length > 0) { setErrors(errs); return; }
    setErrors([]);
    // Always persist the current in-memory edits first — submitEntry() sends no body and
    // validates whatever is already in the database, so skipping this when entryId already
    // exists would submit stale rows instead of what's on screen (e.g. a just-picked project).
    draftMutation.mutate(buildRequest(), {
      onSuccess: (entry) => submitMutation.mutate(entry.id),
    });
  }

  // ── Task row mutators ─────────────────────────────────────────────────────

  function updateTask(localId: string, patch: Partial<TaskRow>) {
    setTasks(prev => prev.map(t => t.localId === localId ? { ...t, ...patch } : t));
  }

  function addTaskToProject(projectId: number | null, projectCode: string | null) {
    const row = newRow();
    row.projectId = projectId;
    row.projectCode = projectCode;
    setTasks(prev => [...prev, row]);
  }

  function removeTask(localId: string) {
    // Clean up this row's own attachments too — otherwise they'd survive as EOD-level orphans
    // once this task's underlying row is gone (see reassignForSave's ON DELETE SET NULL note).
    const row = tasks.find(t => t.localId === localId);
    row?.attachments.forEach(a => deleteAttachmentMutation.mutate(a.id));
    const remaining = tasks.filter(t => t.localId !== localId);
    setTasks(remaining.length > 0 ? remaining : [newRow()]);
  }

  function handleCategoryChange(localId: string, catId: string) {
    const id = catId ? Number(catId) : null;
    const cat = id ? catMap.get(id) : null;
    const isLeave = cat?.name === LEAVE;
    updateTask(localId, {
      taskCategoryId:   id,
      categoryName:     cat?.name ?? null,
      // Leave is not project work, so no project and always complete. Mirrored server-side
      // in EodService.buildTask, which is what actually enforces it.
      ...(isLeave
        ? { projectId: null, projectCode: null, taskStatus: 'COMPLETED' }
        : {}),
      // Leave rows now carry real hours (8 full day, 4 half day), so no longer forced to 0.
      hours: '',
    });
  }

  // ── Loading skeleton ──────────────────────────────────────────────────────

  if (loadingProjects || loadingCategories) {
    return (
      <div style={pageBackdropWrapperStyle}>
        <PageBackdrop />
        <PageHeader selectedDate={selectedDate} workDate={workDate} onDateChange={handleDateChange} entryStatus={null} />
        <GlobalLoader fullScreen={false} label="Loading EOD form..." />
      </div>
    );
  }

  // Submit is only "highlighted" once every mandatory field passes the same validation Submit runs.
  // Not disabled when merely incomplete (except hoursShort, as before) so a click still lists what is missing.
  const submitReady = !hoursShort && validate().length === 0;

  // ── Render ─────────────────────────────────────────────────────────────────

  return (
    <div style={pageBackdropWrapperStyle}>
      <PageBackdrop />
      {/* Page header */}
      <PageHeader
        selectedDate={selectedDate}
        workDate={workDate}
        onDateChange={handleDateChange}
        entryStatus={entryStatus}
      />

      {/* Reviewer feedback banner */}
      {reviewerComment && entryStatus === 'REJECTED' && (
        <div style={{
          display: 'flex', gap: 12, alignItems: 'flex-start',
          padding: '12px 16px', borderRadius: 8, marginTop: 20,
          background: entryStatus === 'REJECTED'
            ? 'rgba(228,55,61,.08)' : 'rgba(224,169,59,.08)',
          border: `1px solid ${entryStatus === 'REJECTED' ? 'rgba(228,55,61,.3)' : 'rgba(224,169,59,.3)'}`,
        }}>
          <AlertTriangle size={15} style={{ color: entryStatus === 'REJECTED' ? '#E4373D' : '#E0A93B', flexShrink: 0, marginTop: 1 }} aria-hidden />
          <div>
            <div style={{ fontSize: 11, fontWeight: 600, color: entryStatus === 'REJECTED' ? '#E4373D' : '#E0A93B', marginBottom: 4, textTransform: 'uppercase', letterSpacing: '0.06em' }}>
              {entryStatus === 'REJECTED' ? 'Rejected' : 'Changes Requested'}
            </div>
            <div style={{ fontSize: 13, color: 'var(--txt)', lineHeight: 1.5 }}>{reviewerComment}</div>
          </div>
        </div>
      )}

      {/* Submitted/Approved banner — a clarification request gets its own explanatory variant,
          same lock (isReadOnly), just a different reason shown. */}
      {isReadOnly && (
        <div style={{
          display: 'flex', gap: 10, alignItems: 'center',
          padding: '10px 16px', borderRadius: 8, marginTop: 20,
          background: entryStatus === 'APPROVED' ? 'rgba(47,182,124,.08)'
            : entryStatus === 'PARTIALLY_APPROVED' ? 'rgba(224,169,59,.08)'
            : hasOpenClarification ? 'rgba(224,169,59,.08)' : 'rgba(76,141,214,.08)',
          border: `1px solid ${entryStatus === 'APPROVED' ? 'rgba(47,182,124,.3)'
            : entryStatus === 'PARTIALLY_APPROVED' ? 'rgba(224,169,59,.3)'
            : hasOpenClarification ? 'rgba(224,169,59,.3)' : 'rgba(76,141,214,.3)'}`,
        }}>
          {entryStatus === 'APPROVED'
            ? <CheckCircle size={14} style={{ color: '#2FB67C', flexShrink: 0 }} aria-hidden />
            : entryStatus === 'PARTIALLY_APPROVED'
              ? <AlertTriangle size={14} style={{ color: '#E0A93B', flexShrink: 0 }} aria-hidden />
              : hasOpenClarification
                ? <MessageCircleQuestion size={14} style={{ color: '#E0A93B', flexShrink: 0 }} aria-hidden />
                : <Clock size={14} style={{ color: '#4C8DD6', flexShrink: 0 }} aria-hidden />}
          <span style={{ fontSize: 13, color: 'var(--txt-mut)' }}>
            {entryStatus === 'APPROVED'
              ? 'This report has been approved. No changes can be made.'
              : entryStatus === 'PARTIALLY_APPROVED'
                ? 'Some projects have been approved. Awaiting review for the remaining projects.'
                : hasOpenClarification
                  ? `${clarificationStatus?.projectName ? `The ${clarificationStatus.projectName} reviewer` : 'A reviewer'} requested clarification on this report — it can't be edited until resolved.`
                  : 'This report has been submitted and is awaiting review.'}
          </span>
          {hasOpenClarification && entryId != null && (
            <div style={{ marginLeft: 'auto', flexShrink: 0, display: 'flex', alignItems: 'center', gap: 12 }}>
              <button
                type="button"
                onClick={() => setChatOpen(true)}
                style={{
                  fontSize: 12.5, fontWeight: 600, color: '#E0A93B', whiteSpace: 'nowrap', cursor: 'pointer',
                  background: 'none', border: '1px solid rgba(224,169,59,.4)', borderRadius: 6, padding: '4px 10px',
                }}
              >
                Open clarification chat
              </button>
              <Link
                className="nf-link"
                to={`/employee/eod-inbox?highlight=${entryId}`}
                style={{ fontSize: 12, color: 'var(--txt-dim)', textDecoration: 'none', whiteSpace: 'nowrap' }}
              >
                EOD Inbox
              </Link>
            </div>
          )}
          {chatOpen && entryId != null && currentUser && (
            <ClarificationChatPopup
              entryId={entryId}
              clarificationId={clarificationStatus?.clarificationId}
              employeeId={currentUser.id}
              employeeName={currentUser.name}
              entryDate={selectedDate}
              onClose={() => setChatOpen(false)}
            />
          )}
        </div>
      )}

      <ConfirmModal
        open={confirmHoliday}
        onClose={() => setConfirmHoliday(false)}
        onConfirm={() => { setConfirmHoliday(false); applyHoliday(); }}
        title="Mark this day as a holiday?"
        message="Everything you have entered for this date (tasks, plan, remarks and attachments) will be discarded. The day is recorded as a holiday automatically."
        confirmLabel="Mark as holiday"
      />

      {/* Validation errors */}
      {errors.length > 0 && (
        <div ref={errorRef} style={{
          padding: '12px 16px', borderRadius: 8, marginTop: 20,
          background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.25)',
        }}>
          <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--risk)', marginBottom: 6, textTransform: 'uppercase', letterSpacing: '0.06em' }}>
            Fix before submitting
          </div>
          <ul style={{ margin: 0, paddingLeft: 16 }}>
            {errors.map((e, i) => (
              <li key={i} style={{ fontSize: 13, color: 'var(--risk)', lineHeight: 1.6 }}>{e}</li>
            ))}
          </ul>
        </div>
      )}

      {/* Loading entry spinner */}
      {formLoading && (
        <GlobalLoader fullScreen={false} compact label="Loading entry..." />
      )}

      {/* Form body */}
      {!formLoading && (
        <>
          {/* Meta row */}
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 16, marginTop: 24 }}>
            <div>
              <Label>Entry date</Label>
              {isDateLocked ? (
                <div style={{ ...inputStyle, opacity: 0.7 }}>{formatDate(selectedDate)}</div>
              ) : (
                <DatePicker
                  value={selectedDate}
                  onChange={handleDateChange}
                  max={workDate}
                  inputStyle={inputStyle}
                />
              )}
            </div>
            <div>
              <Label>Day type <Req /></Label>
              {isReadOnly || (weekendLocked && isWeekend) ? (
                <div
                  style={{ ...inputStyle, opacity: 0.7 }}
                  title={!isReadOnly ? 'Weekend dates are always logged as Weekend' : undefined}
                >
                  {DAY_TYPES.find(d => d.value === dayType)?.label ?? dayType}
                </div>
              ) : (
                <Dropdown
                  value={dayType}
                  onChange={handleDayTypeChange}
                  options={DAY_TYPES.filter(d => d.value !== 'WEEKEND' || dayType === 'WEEKEND')
                    .map(d => ({ value: d.value, label: d.label }))}
                />
              )}
            </div>
            <div>
              {/* Marked required only while it is enabled — a holiday or full-day leave has no
                  work location, so the asterisk would be a lie there. */}
              <Label>Work location {!workLocDisabled && <Req />}</Label>
              {isReadOnly ? (
                <div style={{ ...inputStyle, opacity: 0.7 }}>{workLocation || '-'}</div>
              ) : (
                <Dropdown
                  value={workLocDisabled ? '' : workLocation}
                  onChange={setWorkLocation}
                  disabled={workLocDisabled}
                  placeholder="Work Location"
                  options={WORK_LOCATIONS.map(l => ({ value: l, label: l }))}
                />
              )}
            </div>
          </div>

          {/* Time adjustment (checkbox, shift timings, type, duration, impact, balance) and the read-only recap
              of one already on the entry — shared with the Daily Log. */}
          <TimeAdjustmentSection
            ta={ta}
            dailyHoursCap={dailyHoursCap}
            isEditable={isEditable}
            isReadOnly={isReadOnly}
            recapNote={<>{minutesLabel(adjMins)} counted toward this day's logged hours - the {expectedHrs.toFixed(2)}h target is unchanged.</>}
          />

          {/* Holiday, Leave and Weekend information banner */}
          {(isNonWorkDay || isWeekend) && (
            <div style={{
              display: 'flex', gap: 10, alignItems: 'flex-start',
              padding: '12px 16px', borderRadius: 8, marginTop: 28,
              background: 'rgba(47,182,124,.08)', border: '1px solid rgba(47,182,124,.3)',
            }}>
              <CheckCircle size={15} style={{ color: 'var(--ok)', flexShrink: 0, marginTop: 1 }} aria-hidden />
              <div>
                {!isHoliday && (
                  <div style={{ fontSize: 14, fontWeight: 700, color: 'var(--ok)', marginBottom: 2 }}>
                    No tasks required
                  </div>
                )}
                <div style={{ fontSize: 12, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
                  {isHoliday
                    ? HOLIDAY_MESSAGE
                    : isLeaveDay
                      ? 'You are on leave. Hours and project fields are skipped.'
                      : weekendWorked
                        ? 'You worked this weekend day. Every hour you log counts as overtime.'
                        : 'This is a weekend day. Submit as-is to record no work, or turn on "I worked on this day" to log tasks as overtime.'}
                </div>
                {/* Weekend only, and only while the entry can still be edited. Off by default. */}
                {isWeekend && isEditable && (
                  <label style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 10, fontSize: 13, color: 'var(--txt)', cursor: 'pointer' }}>
                    <input
                      type="checkbox"
                      checked={weekendWorked}
                      onChange={e => { setWeekendWorked(e.target.checked); setErrors([]); }}
                    />
                    I worked on this day
                  </label>
                )}
              </div>
            </div>
          )}

          {/* Tasks section — grouped by project. Each group shows the approver so the
              employee knows who reviews each piece before they submit. */}
          {!isNonWorkDay && !noWorkWeekend && (
          <div style={{ marginTop: 28 }}>
            {(
              <>
                {/* Header: label + hours progress bar */}
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 16 }}>
                  <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', letterSpacing: '0.08em', textTransform: 'uppercase' }}>
                    Tasks
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                    {hasOvertime && (
                      <span style={{ fontSize: 11, fontWeight: 600, color: 'var(--warn)' }}>
                        +{overtimeHrs.toFixed(2)} hrs overtime
                      </span>
                    )}
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <div style={{ width: 72, height: 5, borderRadius: 3, background: 'var(--line2)', overflow: 'hidden' }} aria-hidden="true">
                        <div style={{
                          height: '100%', borderRadius: 3, transition: 'width 200ms ease',
                          width: `${Math.min(100, (effectiveLoggedHours / Math.max(0.01, expectedHrs)) * 100)}%`,
                          background: hoursShort ? 'var(--warn)' : hasOvertime ? 'var(--warn)' : 'var(--ok)',
                        }} />
                      </div>
                      <div style={{ fontSize: 13, color: 'var(--txt-mut)', fontVariantNumeric: 'tabular-nums' }}>
                        {/* Numerator: task hours + an active adjustment's minutes, in "H.MM" notation
                            (45 minutes → ".45", NOT decimal-hours ".75") — never decimal math when an
                            adjustment is active. Denominator: the fixed target, plain decimal. */}
                        <span style={{ color: 'var(--txt)', fontWeight: 600 }}>
                          {adjActive ? formatHrsMinutes(totalMinutesLogged) : totalHours.toFixed(2)}
                        </span>
                        {' '}/ {expectedHrs.toFixed(2)} hrs {adjActive ? 'expected' : 'total'}
                      </div>
                    </div>
                  </div>
                </div>

                {/* Project groups — one card per unique projectId in tasks */}
                <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
                  {projectGroups.length === 0 && isEditable && (
                    <AddTaskButton onClick={() => addTaskToProject(null, null)} />
                  )}
                  {projectGroups.map(group => {
                    const groupTasks = tasks.filter(t => t.projectId === group.projectId);
                    const groupApproved = (entryStatus === 'REJECTED' || entryStatus === 'PARTIALLY_APPROVED') && group.projectId != null && approvedProjectIds.has(group.projectId);
                    const groupIsReadOnly = isReadOnly || groupApproved;
                    const groupPiece = entryPieces.find(p => p.projectId === group.projectId) ?? null;
                    const pieceCfg = groupPiece ? (GROUP_PIECE_STATUS_CFG[groupPiece.status] ?? GROUP_PIECE_STATUS_CFG.PENDING) : null;
                    return (
                      <div key={group.projectId ?? '__none__'} style={{ border: '1px solid var(--line2)', borderRadius: 10, overflow: 'hidden' }}>
                        {/* Group header */}
                        <div style={{
                          display: 'flex', alignItems: 'center', justifyContent: 'space-between',
                          padding: '9px 14px', background: 'var(--raised)',
                          borderBottom: '1px solid var(--line)',
                        }}>
                          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                            <div style={{
                              width: 7, height: 7, borderRadius: '50%', flexShrink: 0,
                              background: group.projectId == null ? 'var(--txt-dim)' : 'var(--info)',
                            }} />
                            <span style={{ fontWeight: 600, fontSize: 13, color: 'var(--txt)' }}>
                              {group.projectId == null
                                ? 'Other tasks'
                                : `${group.projectCode ?? ''}${group.projectCode && group.projectName ? ' · ' : ''}${group.projectName ?? 'Project'}`}
                            </span>
                          </div>
                          <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 3, flexShrink: 0 }}>
                            <div style={{ fontSize: 11, color: 'var(--txt-dim)', display: 'flex', alignItems: 'center', gap: 4 }}>
                              <Clock size={11} aria-hidden />
                              <span>Reviewed by: {group.reviewerLabel}</span>
                            </div>
                            {pieceCfg && (
                              <span style={{
                                display: 'inline-flex', alignItems: 'center', gap: 4,
                                padding: '2px 8px', borderRadius: 20,
                                background: `${pieceCfg.color}18`, border: `1px solid ${pieceCfg.color}40`,
                                fontSize: 11, fontWeight: 500, color: pieceCfg.color,
                              }}>
                                <pieceCfg.Icon size={10} aria-hidden />
                                {pieceCfg.label}
                              </span>
                            )}
                          </div>
                        </div>

                        {/* Rejection reason strip */}
                        {groupPiece?.status === 'REJECTED' && groupPiece?.comment && (
                          <div style={{
                            padding: '7px 14px',
                            background: 'rgba(228,55,61,.06)',
                            borderBottom: '1px solid rgba(228,55,61,.2)',
                            display: 'flex', alignItems: 'flex-start', gap: 7,
                          }}>
                            <MessageCircleQuestion size={13} style={{ color: '#E4373D', flexShrink: 0, marginTop: 1 }} aria-hidden />
                            <span style={{ fontSize: 12, color: '#E4373D', lineHeight: 1.45 }}>
                              <strong>Reason: </strong>{groupPiece.comment}
                            </span>
                          </div>
                        )}

                        {/* Tasks in group */}
                        {groupTasks.length > 0 && (
                          <div style={{ padding: '10px 14px', display: 'flex', flexDirection: 'column', gap: 10 }}>
                            {groupTasks.map((task, idx) => (
                              <TaskCard
                                key={task.localId}
                                task={task}
                                index={idx}
                                projects={projects}
                                categories={categories}
                                isReadOnly={groupIsReadOnly}
                                onUpdate={patch => updateTask(task.localId, patch)}
                                onRemove={() => removeTask(task.localId)}
                                onCategoryChange={catId => handleCategoryChange(task.localId, catId)}
                                // Working Day, Half Leave and a worked Weekend all need >= 1 task row, so
                                // removal is blocked at the last one. To log no work on a weekend, turn
                                // "I worked on this day" off instead.
                                canRemove={tasks.length > 1}
                                onFileSelected={e => handleTaskFileSelected(task.localId, e)}
                                onPreviewAttachment={handlePreviewAttachment}
                                onRemoveAttachment={attachmentId => handleRemoveTaskAttachment(task.localId, attachmentId)}
                              />
                            ))}
                          </div>
                        )}

                        {/* Add task to this group */}
                        {!groupIsReadOnly && (
                          <div style={{ padding: '0 14px 10px', paddingTop: groupTasks.length > 0 ? 0 : 10 }}>
                            <AddTaskButton onClick={() => addTaskToProject(group.projectId, group.projectCode)} />
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              </>
            )}
          </div>
          )}

          {/* Next-day plan — required everywhere except Weekend, where it stays optional even
              once an OT task is added (see the matching skip in validate()). */}
          {!isHoliday && (<>
          <div style={{ marginTop: 24 }}>
            <Label>Next-day plan {!isWeekend && <Req />}</Label>
            {isReadOnly
              ? <div style={{ ...inputStyle, opacity: 0.7, minHeight: 60, lineHeight: 1.5 }}>{nextDayPlan || '-'}</div>
              : <>
                  <Txt value={nextDayPlan} onChange={e => setNextDayPlan(e.target.value)} placeholder="What are you planning to work on tomorrow?" rows={3} maxLength={MAX_TEXT_LEN} />
                  <CharCount value={nextDayPlan} />
                </>}
          </div>

          {/* Remarks */}
          <div style={{ marginTop: 16 }}>
            <Label>Remarks</Label>
            {isReadOnly
              ? <div style={{ ...inputStyle, opacity: 0.7, minHeight: 50, lineHeight: 1.5 }}>{remarks || '-'}</div>
              : <>
                  <Txt value={remarks} onChange={e => setRemarks(e.target.value)} placeholder="Any blockers, dependencies, or context for your manager?" rows={2} maxLength={MAX_TEXT_LEN} />
                  <CharCount value={remarks} />
                </>}
          </div>
          </>)}

          {/* Action buttons. A holiday is recorded automatically, so there is nothing to save or submit. */}
          {isEditable && !isHoliday && (
            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 8, marginTop: 28 }}>
              {/* Submit stays disabled (not just an error after clicking) until logged hours meet
                  the day's required target — see hoursShort above. */}
              {hoursShort && (
                <div role="alert" style={{
                  display: 'flex', alignItems: 'center', gap: 8,
                  padding: '8px 12px', borderRadius: 8,
                  fontSize: 13, color: 'var(--warn)', fontWeight: 600,
                  background: 'color-mix(in srgb, var(--warn) 12%, var(--raised))',
                  border: '1px solid color-mix(in srgb, var(--warn) 40%, transparent)',
                }}>
                  <AlertTriangle size={14} style={{ flexShrink: 0 }} aria-hidden />
                  <span>
                    Log {hoursShortLabel} more hours to submit
                    {' '}({effectiveLoggedHours.toFixed(2)} / {expectedHrs.toFixed(2)} hrs)
                  </span>
                </div>
              )}
              <div className="eod-form-actions">
                <button
                  onClick={handleSaveDraft}
                  disabled={draftMutation.isPending || submitMutation.isPending}
                  style={{
                    padding: '9px 20px', borderRadius: 10,
                    background: 'var(--eod-field-bg)', border: '1px solid var(--eod-field-border-hover)',
                    color: 'var(--eod-btn-text)', fontSize: 14, fontWeight: 700, cursor: 'pointer',
                    opacity: draftMutation.isPending ? 0.6 : 1,
                  }}
                >
                  {draftMutation.isPending ? 'Saving…' : 'Save draft'}
                </button>
                <button
                  onClick={handleSubmit}
                  disabled={draftMutation.isPending || submitMutation.isPending || hoursShort}
                  title={hoursShort ? `Log ${hoursShortLabel} more hours to submit` : undefined}
                  style={{
                    padding: '9px 22px', borderRadius: 10,
                    background: !submitReady ? 'var(--raised2)' : 'var(--brand)',
                    border: `1px solid ${!submitReady ? 'var(--line2)' : 'var(--brand-deep)'}`,
                    color: submitReady ? '#fff' : 'var(--txt)',
                    fontSize: 14, fontWeight: 700,
                    cursor: hoursShort ? 'not-allowed' : 'pointer',
                    opacity: submitMutation.isPending ? 0.6 : 1,
                    boxShadow: !submitReady ? 'none' : '0 2px 8px color-mix(in srgb, var(--brand) 35%, transparent)',
                  }}
                >
                  {submitMutation.isPending ? 'Submitting…' : 'Submit report'}
                </button>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}

// ── Page header subcomponent ──────────────────────────────────────────────────

function PageHeader({
  selectedDate,
  workDate,
  onDateChange,
  entryStatus,
}: {
  selectedDate: string;
  /** Latest date the stepper offers: the employee's shift-aware current work date. */
  workDate: string;
  onDateChange?: (d: string) => void;
  entryStatus: string | null;
}) {
  // Weekday kept (useful context for "which day am I submitting EOD for"),
  // date portion standardized to DD-MM-YYYY.
  const weekday = new Date(`${selectedDate}T00:00:00`).toLocaleDateString('en-GB', { weekday: 'long' });
  const formatted = `${weekday}, ${formatDate(selectedDate)}`;

  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
      <div>
        {onDateChange ? (
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <DateStepper date={selectedDate} onChange={onDateChange} today={workDate}>
              <h1 style={{ fontFamily: '"Inter", "Segoe UI", "Roboto", "Helvetica Neue", Arial, sans-serif', fontSize: 26, fontWeight: 700, color: 'var(--txt)', margin: 0, letterSpacing: '-0.01em' }}>
            End-of-Day Report
          </h1>
            </DateStepper>
          </div>
        ) : (
          <h1 style={{ fontFamily: '"Inter", "Segoe UI", "Roboto", "Helvetica Neue", Arial, sans-serif', fontSize: 26, fontWeight: 700, color: 'var(--txt)', margin: 0, letterSpacing: '-0.01em' }}>
            End-of-Day Report
          </h1>
        )}
        <div style={{ marginTop: 4, fontSize: 13, color: 'var(--txt-mut)' }}>{formatted}</div>
      </div>
      {entryStatus && <StatusBadge status={entryStatus} />}
    </div>
  );
}

// ── Task card subcomponent ─────────────────────────────────────────────────────

interface TaskCardProps {
  task: TaskRow;
  index: number;
  projects: { id: number; code: string; name: string; client: string | null }[];
  categories: { id: number; name: string; isProductive: boolean }[];
  isReadOnly: boolean;
  onUpdate: (patch: Partial<TaskRow>) => void;
  onRemove: () => void;
  onCategoryChange: (catId: string) => void;
  canRemove: boolean;
  onFileSelected: (e: ChangeEvent<HTMLInputElement>) => void;
  onPreviewAttachment: (attachment: EodAttachmentDto) => void;
  onRemoveAttachment: (attachmentId: number) => void;
}

function TaskCard({
  task, index, projects, categories, isReadOnly, onUpdate, onRemove, onCategoryChange, canRemove,
  onFileSelected, onPreviewAttachment, onRemoveAttachment,
}: TaskCardProps) {
  // A leave row has no project and is always Completed — those two fields are locked.
  // Hours stay editable (8 full day, 4 half day).
  const isLeave   = task.categoryName === LEAVE;
  const isBlocked = task.taskStatus === 'BLOCKED';

  return (
    <div style={{
      background: 'var(--raised)', border: '1px solid var(--line)',
      borderRadius: 8, padding: '14px 16px',
      borderLeft: `3px solid ${TASK_STATUS_COLOR[task.taskStatus] ?? 'var(--line)'}`,
    }}>
      {/* Task header row */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 10 }}>
        <span style={{ fontSize: 10, color: 'var(--txt-dim)', flexShrink: 0 }}>
          #{index + 1}
        </span>
        <div className="nf-eod-task-grid" style={{ flex: 1, display: 'grid', gridTemplateColumns: '1fr 1fr 80px auto auto', gap: 8, alignItems: 'end' }}>
          {/* Project */}
          <div>
            <Label>Project</Label>
            {isReadOnly ? (
              <div style={{ ...inputStyle, fontSize: 12 }}>
                {task.projectCode ?? projects.find(p => p.id === task.projectId)?.code ?? '-'}
              </div>
            ) : (
              <Dropdown
                value={isLeave ? '' : String(task.projectId ?? '')}
                onChange={v => onUpdate({ projectId: v ? Number(v) : null })}
                disabled={isLeave}
                placeholder="Project"
                options={[
                  ...projects.map(p => ({ value: String(p.id), label: `${p.code} - ${p.name}` })),
                  // Saved project that is no longer in this user's allocations — keep it selectable
                  // so reopening a draft doesn't silently blank the field on the next save.
                  ...(task.projectId != null && !projects.some(p => p.id === task.projectId)
                    ? [{ value: String(task.projectId), label: `${task.projectCode ?? `Project #${task.projectId}`} (no longer allocated)` }]
                    : []),
                ]}
              />
            )}
          </div>
          {/* Category */}
          <div>
            <Label>Category</Label>
            {isReadOnly ? (
              <div style={{ ...inputStyle, fontSize: 12 }}>{task.categoryName ?? '-'}</div>
            ) : (
              <Dropdown
                value={String(task.taskCategoryId ?? '')}
                onChange={onCategoryChange}
                placeholder="Category"
                options={categories.map(c => ({ value: String(c.id), label: c.name }))}
              />
            )}
          </div>
          {/* Hours */}
          <div>
            <Label>Hours</Label>
            <Inp
              type="number"
              min={0}
              step={0.5}
              value={task.hours}
              onChange={e => onUpdate({ hours: e.target.value })}
              disabled={isReadOnly}
              placeholder="0"
            />
          </div>
          {/* Status — the same control the Daily Log shows on each line */}
          <TaskStatusField
            value={isLeave ? 'COMPLETED' : task.taskStatus}
            onChange={v => onUpdate({ taskStatus: v })}
            readOnly={isReadOnly}
            disabled={isLeave}
          />
          {/* Remove */}
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            {!isReadOnly && canRemove && (
              <button
                onClick={onRemove}
                title="Remove task"
                style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-dim)', padding: 2, display: 'flex', alignSelf: 'flex-end' }}
                onMouseEnter={e => (e.currentTarget.style.color = '#E4373D')}
                onMouseLeave={e => (e.currentTarget.style.color = 'var(--txt-dim)')}
              >
                <Trash2 size={13} aria-hidden />
              </button>
            )}
          </div>
        </div>
      </div>

      {/* Description */}
      <div style={{ marginBottom: isBlocked ? 10 : 0 }}>
        <Label>Description</Label>
        {isReadOnly
          ? <div style={{ ...inputStyle, opacity: 0.7, lineHeight: 1.5 }}>{task.description || '-'}</div>
          : <>
              <Txt value={task.description} onChange={e => onUpdate({ description: e.target.value })} rows={2} placeholder="What did you work on?" maxLength={MAX_TEXT_LEN} style={{ minHeight: 54 }} />
              <CharCount value={task.description} />
            </>}
      </div>

      {/* Attachment — the single place to upload documents/images for this specific task row.
          Once the report is read-only, a task with nothing attached shows no Attachment field
          at all rather than an empty, unusable upload control. */}
      {(!isReadOnly || task.attachments.length > 0) && (
        <div style={{ marginTop: 10 }}>
          <Label>Attachment</Label>
          <AttachmentList
            attachments={task.attachments}
            onPreview={onPreviewAttachment}
            onRemove={onRemoveAttachment}
            readOnly={isReadOnly}
            uploadingFileName={task.uploadingFileName}
            uploadProgress={task.uploadProgress}
          />
          {task.attachError && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 11.5, color: 'var(--risk)', marginBottom: 6 }}>
              <AlertTriangle size={11} aria-hidden="true" style={{ flexShrink: 0 }} />
              {task.attachError}
            </div>
          )}
          {!isReadOnly && !task.uploadingFileName && task.attachments.length < MAX_ATTACHMENTS_PER_TASK && (
            <label style={{
              display: 'inline-flex', alignItems: 'center', gap: 6, padding: '5px 10px', borderRadius: 6,
              background: 'transparent', border: '1px dashed var(--line2)', color: 'var(--txt-mut)',
              fontSize: 12, cursor: 'pointer',
            }}>
              <Paperclip size={12} aria-hidden="true" />
              Attach file
              <input
                type="file"
                accept={ALLOWED_ATTACHMENT_TYPES.join(',')}
                onChange={onFileSelected}
                style={{ display: 'none' }}
              />
            </label>
          )}
        </div>
      )}

      {/* Blocker reason — only for BLOCKED status (shared with the Daily Log) */}
      {isBlocked && (
        <BlockerReasonField value={task.blockerReason} onChange={v => onUpdate({ blockerReason: v })} readOnly={isReadOnly} />
      )}
    </div>
  );
}

// ── Utility ────────────────────────────────────────────────────────────────────

function extractError(err: unknown): string {
  if (err && typeof err === 'object' && 'response' in err) {
    const data = (err as { response?: { data?: { error?: string; message?: string } } }).response?.data;
    return data?.error ?? data?.message ?? 'Something went wrong';
  }
  return 'Something went wrong';
}
