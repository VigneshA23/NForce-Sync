import { Plus, Trash2 } from 'lucide-react';
import { DatePicker } from '../../components/DatePicker';
import { formatDate } from '../../lib/date';
import {
  BLOCKER_STATUSES, MAX_BLOCKER_ROWS, MAX_ITEM, MAX_LONG, MAX_PLAN_ITEMS, MAX_TEST_ROWS, STATUSES,
  S_BLOCKERS, S_DEFECTS, S_DETAILS, S_PLAN, S_SUMMARY, S_TESTS, parseSprint,
} from '../../lib/statusReport/dailyValidator';
import { W_DEFECTS, W_PLAN, W_STATUS } from '../../lib/statusReport/weeklyValidator';
import { btnNeutral, btnSm, fieldLabelStyle, fieldStyle, selectStyle, textareaStyle } from '../../lib/uiStyles';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import {
  canAddBlocker, canAddPlanItem, canAddTestRow, emptyBlocker, emptyTestRow, executedSummary, fieldId, testTotals,
  type BlockerValues, type DefectValues, type FormValues, type TestRowValues,
} from './reportForm';

const sectionDomId = (section: string) => `section-${section.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/-$/, '')}`;

export interface FieldsProps {
  values: FormValues;
  onChange: (next: FormValues) => void;
  /** The message to show under the field at this validator path, if any. */
  errorFor: (path: string) => string | undefined;
  /** Called when a field is left (so its error may show). */
  onTouch: (path: string) => void;
  /** Called when a field is edited (so a server error on it can be dropped). */
  onEdit: (path: string) => void;
  disabled: boolean;
  /** The projects the person may file for (a new report); for a saved report the project is fixed. */
  projects: { projectId: number; projectName: string }[];
  projectLocked: boolean;
  projectName: string;
  /** The project's sprint plan: typing a planned sprint number fills the sprint dates. */
  sprintPlan?: { number: number; startDate: string; endDate: string }[];
  /** 'weekly' words the form for a week ("Week starting", "Plan for next week") and marks what is optional; default 'daily'. */
  variant?: 'daily' | 'weekly';
  /** Weekly only: the sprints the chosen week falls in (from the PM's plan) and what is still missing from it. */
  weekSprintNote?: { lines: string[]; warning: string };
}

/**
 * What the sprint plan says about the sprint number typed on a Daily report. Shown only once the plan has been loaded (`plan` is
 * undefined while it loads, and for a Weekly report). The server is the authority: an unplanned number is refused at submit.
 */
function SprintHint({ sprint, plan, projectName }: { sprint: string; plan: { number: number; startDate: string; endDate: string }[]; projectName: string }) {
  const typed = sprint.trim();
  const n = parseSprint(sprint);
  let text: string;
  let warn = false;
  if (plan.length === 0) {
    return null;   // the Sprint number field itself says so (the page's "Sprint details have not been configured" message)
  } else if (typed === '') {
    text = 'Enter the sprint number. The start and end dates are filled in from the sprint plan your Project Manager set.';
  } else if (n === null) {
    return null;   // not a number: the field's own message says so
  } else {
    const found = plan.find(s => s.number === n);
    if (found) {
      text = `Planned for sprint ${found.number}: ${formatDate(found.startDate)} to ${formatDate(found.endDate)}.`;
    } else {
      warn = true;
      text = `Planned sprints for ${projectName || 'this project'}: ${plan.map(s => s.number).join(', ')}. You can save a draft, but you cannot submit until the sprint is added.`;
    }
  }
  return <p data-testid="sprint-hint" aria-live="polite" style={{ margin: '12px 0 0', fontSize: 12.5, lineHeight: 1.5, color: warn ? 'var(--warn)' : 'var(--txt-mut)' }}>{text}</p>;
}

/** "Planned is required (Test execution, Row 1)" -> "Planned is required": the field already says where it is, so the tail is noise. */
const plain = (message: string) => message.replace(/\s*\((?:[^()]*,\s*)(?:Row \d+|Count)\)\s*$/, '');

const joinAnd = (names: string[]) => (names.length <= 1 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`);

/**
 * One short line per table row instead of one per cell: "Row 1: every column is required.", "Row 2: Planned and Executed are required.",
 * or, when a value is wrong rather than empty, the validator's own sentence for it.
 */
function rowLines(rows: { label: string; message: string | undefined }[][]): string[] {
  const out: string[] = [];
  rows.forEach((cells, i) => {
    const bad = cells.filter(c => c.message);
    if (bad.length === 0) return;
    const missing = bad.filter(c => /\bis required\b/.test(c.message as string));
    if (missing.length === cells.length) out.push(`Row ${i + 1}: every column is required.`);
    else if (missing.length > 0) {
      const names = missing.length <= 3 ? joinAnd(missing.map(c => c.label)) : `${missing.slice(0, 3).map(c => c.label).join(', ')} and ${missing.length - 3} more`;
      out.push(`Row ${i + 1}: ${names} ${missing.length === 1 ? 'is' : 'are'} required.`);
    }
    for (const c of bad) if (!missing.includes(c)) out.push(plain(c.message as string));
  });
  return out;
}

const errStyle: React.CSSProperties = { marginTop: 4, fontSize: 12, color: 'var(--risk)' };
const cardStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '16px 18px' };
const h2Style: React.CSSProperties = { margin: '0 0 14px', fontSize: 15, fontWeight: 600, color: 'var(--txt)' };
const gridStyle: React.CSSProperties = { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 };
const invalidBorder = (bad: boolean): React.CSSProperties => (bad ? { borderColor: 'var(--risk)' } : {});

function Section({ title, hint, required, children }: { title: string; hint?: string; required?: boolean; children: React.ReactNode }) {
  const id = sectionDomId(title);
  return (
    <section id={id} aria-labelledby={`${id}-h`} style={cardStyle}>
      <h2 id={`${id}-h`} tabIndex={-1} style={h2Style} className={required ? 'nf-required' : undefined} data-required={required ? 'true' : undefined}>{title}</h2>
      {hint && <p style={{ margin: '-8px 0 12px', fontSize: 12.5, color: 'var(--txt-mut)' }}>{hint}</p>}
      {children}
    </section>
  );
}

function Labelled({ path, label, hint, error, required, children }: { path: string; label: string; hint?: string; error?: string; required?: boolean; children: React.ReactNode }) {
  const id = fieldId(path);
  return (
    <div>
      <label htmlFor={id} style={fieldLabelStyle} className={required ? 'nf-required' : undefined} data-required={required ? 'true' : undefined}>{label}{hint ? <span style={{ textTransform: 'none', letterSpacing: 0, fontWeight: 400 }}> ({hint})</span> : null}</label>
      {children}
      {error && <div id={`${id}-err`} style={errStyle}>{plain(error)}</div>}
    </div>
  );
}

export function DailyReportFields(p: FieldsProps) {
  const { values: v, errorFor, onTouch, onEdit, disabled } = p;
  const set = (patch: Partial<FormValues>, path: string) => { onEdit(path); p.onChange({ ...v, ...patch }); };

  const text = (path: string, key: keyof FormValues, label: string, opts: { hint?: string; type?: string; multiline?: boolean; readOnly?: boolean; required?: boolean; min?: string; locked?: boolean } = {}) => {
    const error = errorFor(path);
    const id = fieldId(path);
    const common = {
      id, value: v[key] as string, disabled: disabled || !!opts.locked, autoComplete: 'off',
      'aria-required': opts.required ? true : undefined,
      'aria-invalid': error ? true : undefined, 'aria-describedby': error ? `${id}-err` : undefined,
      onChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => {
        if (opts.readOnly) return;   // the server's to set (Prepared by / Reviewed by)
        const value = e.target.value;
        // On a Daily report the sprint dates are the Project Manager's: they follow the typed sprint number from the plan, and are empty
        // when that number is not planned. The POC never types them.
        const typedNumber = key === 'sprint' ? parseSprint(value) : null;   // "3" and "Sprint 3" both mean 3, as on the server
        const planned = typedNumber === null ? undefined : p.sprintPlan?.find(s => s.number === typedNumber);
        if (key === 'sprint' && p.variant !== 'weekly' && p.sprintPlan !== undefined) {
          set({ sprint: value, sprintStart: planned ? planned.startDate : '', sprintEnd: planned ? planned.endDate : '' }, path);
          return;
        }
        set(planned ? { sprint: value, sprintStart: planned.startDate, sprintEnd: planned.endDate } : ({ [key]: value } as Partial<FormValues>), path);
      },
      onBlur: () => onTouch(path),
    };
    if (opts.type === 'date') {
      // Sync's own calendar (shows DD-MM-YYYY whatever the browser's language), not the browser's native date box.
      return (
        <Labelled path={path} label={label} hint={opts.hint} error={error} required={opts.required}>
          <DatePicker
            id={id} value={v[key] as string} disabled={disabled || !!opts.locked} min={opts.min} quickNav
            ariaRequired={opts.required} ariaInvalid={!!error} ariaDescribedBy={error ? `${id}-err` : undefined}
            inputStyle={{ ...fieldStyle, ...invalidBorder(!!error) }}
            onChange={iso => { set({ [key]: iso } as Partial<FormValues>, path); onTouch(path); }}
          />
        </Labelled>
      );
    }
    return (
      <Labelled path={path} label={label} hint={opts.hint} error={error} required={opts.required}>
        {opts.multiline
          ? <textarea {...common} rows={4} className="nf-field" style={{ ...textareaStyle, ...invalidBorder(!!error) }} />
          : <input {...common} type={opts.type ?? 'text'} readOnly={opts.readOnly} aria-readonly={opts.readOnly ? true : undefined} tabIndex={opts.readOnly ? -1 : undefined} className={opts.readOnly ? 'nf-field nf-readonly' : 'nf-field'} style={{ ...fieldStyle, ...invalidBorder(!!error), ...(opts.readOnly ? { opacity: 0.8, cursor: 'default' } : {}) }} />}
      </Labelled>
    );
  };

  const weekly = p.variant === 'weekly';
  const projectError = errorFor('details.project');
  const statusError = errorFor('details.status');

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <p data-testid="required-legend" style={{ margin: 0, fontSize: 12.5, color: 'var(--txt-mut)' }}>
        <span aria-hidden="true" style={{ color: 'var(--risk)', fontWeight: 700 }}>*</span>{' '}
        {weekly ? 'Fields marked * are required. Everything else is optional.' : 'Fields marked * are required.'}
      </p>
      <Section title={S_DETAILS}>
        <div style={gridStyle}>
          <Labelled path="details.project" label="Project" error={projectError} required>
            {p.projectLocked ? (
              <input id={fieldId('details.project')} value={p.projectName} disabled readOnly className="nf-field" style={fieldStyle} />
            ) : (
              <select
                id={fieldId('details.project')} value={v.projectId} disabled={disabled} className="nf-field" aria-required="true"
                aria-invalid={projectError ? true : undefined} aria-describedby={projectError ? `${fieldId('details.project')}-err` : undefined}
                onChange={e => set({ projectId: e.target.value }, 'details.project')} onBlur={() => onTouch('details.project')}
                style={{ ...selectStyle, ...invalidBorder(!!projectError) }}
              >
                <option value="">Select a project</option>
                {p.projects.map(pr => <option key={pr.projectId} value={pr.projectId}>{pr.projectName}</option>)}
              </select>
            )}
          </Labelled>
          {text('details.sprint', 'sprint', 'Sprint number', weekly ? { hint: 'from the sprint plan', locked: true } : { hint: 'such as 3', required: true })}
          {text('details.sprintStart', 'sprintStart', 'Sprint start', { type: 'date', required: !weekly, locked: true })}
          {text('details.sprintEnd', 'sprintEnd', 'Sprint end', { type: 'date', required: !weekly, min: v.sprintStart || undefined, locked: true })}
          {text('details.date', 'date', weekly ? 'Week starting' : 'Date', { type: 'date', hint: weekly ? 'a Monday' : undefined, required: true })}
          {text('details.preparedBy', 'preparedBy', 'Prepared by', { hint: 'filled in automatically', readOnly: true })}
          {text('details.reviewedBy', 'reviewedBy', 'Reviewed by', { hint: 'filled in automatically', readOnly: true })}
          <Labelled path="details.status" label={weekly ? W_STATUS : "Today's status"} hint={weekly ? 'optional' : undefined} error={statusError} required={!weekly}>
            <select
              id={fieldId('details.status')} value={v.status} disabled={disabled} className="nf-field" aria-required={weekly ? undefined : true}
              aria-invalid={statusError ? true : undefined} aria-describedby={statusError ? `${fieldId('details.status')}-err` : undefined}
              onChange={e => set({ status: e.target.value }, 'details.status')} onBlur={() => onTouch('details.status')}
              style={{ ...selectStyle, ...invalidBorder(!!statusError) }}
            >
              <option value="">Select</option>
              {STATUSES.map(s => <option key={s} value={s}>{s}</option>)}
            </select>
          </Labelled>
        </div>
        {weekly && p.weekSprintNote && (p.weekSprintNote.lines.length > 0 || p.weekSprintNote.warning) && (
          <div data-testid="week-sprint-note" aria-live="polite" style={{ margin: '12px 0 0', fontSize: 12.5, lineHeight: 1.5 }}>
            {p.weekSprintNote.lines.length > 0 && <p style={{ margin: 0, color: 'var(--txt-mut)' }}>This week falls in {p.weekSprintNote.lines.join(' · ')}.</p>}
            {p.weekSprintNote.warning && <p style={{ margin: '4px 0 0', color: 'var(--warn)' }}>{p.weekSprintNote.warning}</p>}
          </div>
        )}
        {!weekly && p.sprintPlan !== undefined && <SprintHint sprint={v.sprint} plan={p.sprintPlan} projectName={p.projectName} />}
      </Section>

      <Section title={S_SUMMARY} hint={weekly ? 'Only the summary is required; everything else is optional.' : undefined}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          {text('summaryBlock.summary', 'summary', 'Summary', { multiline: true, hint: `max ${MAX_LONG}`, required: true })}
          {text('summaryBlock.scope', 'scope', 'Scope', { multiline: true, hint: `max ${MAX_LONG}`, required: !weekly })}
          {text('summaryBlock.devSummary', 'devSummary', 'Dev Summary', { multiline: true, hint: `max ${MAX_LONG}`, required: !weekly })}
          {text('summaryBlock.qaSummary', 'qaSummary', 'QA Summary', { multiline: true, hint: `max ${MAX_LONG}`, required: !weekly })}
        </div>
      </Section>

      <Section title={S_TESTS} required={!weekly} hint={`${weekly ? 'Optional, up to' : 'Up to'} ${MAX_TEST_ROWS} rows. Whole numbers only.`}>
        <TestTable {...p} />
      </Section>

      <Section title={weekly ? W_DEFECTS : S_DEFECTS} required={!weekly}>
        <DefectFields {...p} />
      </Section>

      <Section title={S_BLOCKERS} hint={`Optional, up to ${MAX_BLOCKER_ROWS} rows. A row you add must be complete.`}>
        <BlockerTable {...p} />
      </Section>

      <Section
        title={weekly ? W_PLAN : S_PLAN}
        required={!weekly}
        hint={weekly ? `Optional, up to ${MAX_PLAN_ITEMS} items, each up to ${MAX_ITEM} characters.` : `At least one item, up to ${MAX_PLAN_ITEMS}, each up to ${MAX_ITEM} characters.`}
      >
        <PlanList {...p} />
      </Section>
    </div>
  );
}

/* -------------------------------------------------------------------------------------------------- test table */

const cellInput = (bad: boolean): React.CSSProperties => ({ ...fieldStyle, height: 36, padding: '0 10px', minWidth: 70, ...invalidBorder(bad) });
const removeBtn: React.CSSProperties = { ...btnNeutral, ...btnSm, padding: '4px 8px' };

function RowErrors({ messages }: { messages: string[] }) {
  if (messages.length === 0) return null;
  return <ul style={{ margin: '10px 0 0', paddingLeft: 18, fontSize: 12, color: 'var(--risk)' }}>{messages.map((m, i) => <li key={i}>{m}</li>)}</ul>;
}

function TestTable(p: FieldsProps) {
  const { values: v, disabled } = p;
  const totals = testTotals(v.tests);
  const setRow = (i: number, key: keyof TestRowValues, value: string) => {
    p.onEdit(`tests[${i}].${key}`);
    p.onChange({ ...v, tests: v.tests.map((r, j) => (j === i ? { ...r, [key]: value } : r)) });
  };
  const cols: { key: keyof TestRowValues; label: string; numeric: boolean }[] = [
    { key: 'module', label: 'Module', numeric: false }, { key: 'planned', label: 'Planned', numeric: true },
    { key: 'executed', label: 'Executed', numeric: true }, { key: 'passed', label: 'Passed', numeric: true },
    { key: 'failed', label: 'Failed', numeric: true }, { key: 'blocked', label: 'Blocked', numeric: true },
    { key: 'remarks', label: 'Remarks', numeric: false },
  ];
  const messages = rowLines(v.tests.map((_, i) => cols.map(c => ({ label: c.label, message: p.errorFor(`tests[${i}].${c.key}`) }))));
  const listLevel = p.errorFor('tests');
  return (
    <div id={fieldId('tests')}>
      <div style={tableCardStyle}>
        <div style={{ overflowX: 'auto' }}>
          <table style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr>
                {cols.map(c => <th key={c.key} scope="col" style={tableThStyle} className={p.variant !== 'weekly' ? 'nf-required' : undefined} data-required={p.variant !== 'weekly' ? 'true' : undefined}>{c.label}</th>)}
                <th scope="col" style={tableThStyle}><span className="sr-only">Remove row</span></th>
              </tr>
            </thead>
            <tbody>
              {v.tests.map((r, i) => (
                <tr key={i}>
                  {cols.map(c => {
                    const path = `tests[${i}].${c.key}`;
                    const err = p.errorFor(path);
                    return (
                      <td key={c.key} style={{ ...tableTdStyle, padding: '8px 8px' }}>
                        <input
                          id={fieldId(path)} aria-label={`${c.label}, row ${i + 1}`} value={r[c.key]} disabled={disabled}
                          inputMode={c.numeric ? 'numeric' : undefined} aria-invalid={err ? true : undefined} aria-required={p.variant !== 'weekly' ? true : undefined}
                          className="nf-field" style={cellInput(!!err)}
                          onChange={e => setRow(i, c.key, e.target.value)} onBlur={() => p.onTouch(path)}
                        />
                      </td>
                    );
                  })}
                  <td style={{ ...tableTdStyle, padding: '8px 8px' }}>
                    <button
                      type="button" className="nf-btn nf-btn--neutral" style={removeBtn}
                      disabled={disabled || v.tests.length <= 1} aria-label={`Remove test row ${i + 1}`}
                      onClick={() => { p.onEdit('tests'); p.onChange({ ...v, tests: v.tests.filter((_, j) => j !== i) }); }}
                    ><Trash2 size={13} aria-hidden="true" /></button>
                  </td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <th scope="row" style={{ ...tableTdStyle, fontWeight: 700, color: 'var(--txt)' }}>Total</th>
                {(['planned', 'executed', 'passed', 'failed', 'blocked'] as const).map(k => (
                  <td key={k} data-total={k} style={{ ...tableTdStyle, fontWeight: 700, color: 'var(--txt)', fontVariantNumeric: 'tabular-nums' }}>{totals[k]}</td>
                ))}
                <td colSpan={2} data-testid="executed-percent" style={{ ...tableTdStyle, fontWeight: 600, color: 'var(--brand-bright)' }}>{executedSummary(totals)}</td>
              </tr>
            </tfoot>
          </table>
        </div>
      </div>
      <div style={{ marginTop: 10 }}>
        <button
          type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
          disabled={disabled || !canAddTestRow(v)} onClick={() => p.onChange({ ...v, tests: [...v.tests, emptyTestRow()] })}
        ><Plus size={13} aria-hidden="true" /> Add row</button>
      </div>
      {listLevel && <div style={errStyle}>{plain(listLevel)}</div>}
      <RowErrors messages={messages} />
    </div>
  );
}

/* ----------------------------------------------------------------------------------------------------- defects */

function DefectFields(p: FieldsProps) {
  const { values: v, disabled } = p;
  const set = (key: keyof DefectValues, value: string) => {
    p.onEdit(`defects[0].${key}`);
    p.onChange({ ...v, defects: { ...v.defects, [key]: value } });
  };
  const one = (key: keyof DefectValues, label: string, numeric: boolean) => {
    const required = p.variant !== 'weekly';
    const path = `defects[0].${key}`;
    const err = p.errorFor(path);
    const id = fieldId(path);
    return (
      <Labelled path={path} label={label} error={err} required={required}>
        <input
          id={id} value={v.defects[key]} disabled={disabled} inputMode={numeric ? 'numeric' : undefined} className="nf-field" aria-required={required ? true : undefined}
          aria-invalid={err ? true : undefined} aria-describedby={err ? `${id}-err` : undefined}
          style={{ ...fieldStyle, ...invalidBorder(!!err) }}
          onChange={e => set(key, e.target.value)} onBlur={() => p.onTouch(path)}
        />
      </Labelled>
    );
  };
  return (
    <div style={gridStyle}>
      {one('raised', p.variant === 'weekly' ? 'Raised this week' : 'Raised today', true)}
      {one('closed', p.variant === 'weekly' ? 'Closed this week' : 'Closed today', true)}
      {one('open', 'Open now', true)}
      {one('critHigh', 'Critical / High open', true)}
      {one('comments', 'Comments', false)}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------------- blockers */

function BlockerTable(p: FieldsProps) {
  const { values: v, disabled } = p;
  const setRow = (i: number, key: keyof BlockerValues, value: string) => {
    p.onEdit(`blockers[${i}].${key}`);
    p.onChange({ ...v, blockers: v.blockers.map((r, j) => (j === i ? { ...r, [key]: value } : r)) });
  };
  const cols: { key: keyof BlockerValues; label: string }[] = [
    { key: 'blocker', label: 'Blocker' }, { key: 'owner', label: 'Owner' }, { key: 'raisedOn', label: 'Raised on' },
    { key: 'status', label: 'Status' }, { key: 'notes', label: 'Notes' },
  ];
  const messages = rowLines(v.blockers.map((_, i) => cols.map(c => ({ label: c.label, message: p.errorFor(`blockers[${i}].${c.key}`) }))));
  const listLevel = p.errorFor('blockers');
  return (
    <div id={fieldId('blockers')}>
      {v.blockers.length === 0 ? (
        <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No blockers.</div>
      ) : (
        <div style={tableCardStyle}>
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead>
                <tr>
                  {cols.map(c => <th key={c.key} scope="col" style={tableThStyle}>{c.label}</th>)}
                  <th scope="col" style={tableThStyle}><span className="sr-only">Remove row</span></th>
                </tr>
              </thead>
              <tbody>
                {v.blockers.map((r, i) => (
                  <tr key={i}>
                    {cols.map(c => {
                      const path = `blockers[${i}].${c.key}`;
                      const err = p.errorFor(path);
                      return (
                        <td key={c.key} style={{ ...tableTdStyle, padding: '8px 8px' }}>
                          {c.key === 'status' ? (
                            <select
                              id={fieldId(path)} aria-label={`${c.label}, row ${i + 1}`} value={r.status} disabled={disabled}
                              aria-invalid={err ? true : undefined} className="nf-field" style={{ ...selectStyle, height: 36, minWidth: 120, ...invalidBorder(!!err) }}
                              onChange={e => setRow(i, 'status', e.target.value)} onBlur={() => p.onTouch(path)}
                            >
                              <option value="">Select</option>
                              {BLOCKER_STATUSES.map(s => <option key={s} value={s}>{s}</option>)}
                            </select>
                          ) : (
                            <input
                              id={fieldId(path)} aria-label={`${c.label}, row ${i + 1}`} value={r[c.key]} disabled={disabled}
                              type={c.key === 'raisedOn' ? 'date' : 'text'} aria-invalid={err ? true : undefined}
                              className="nf-field" style={cellInput(!!err)}
                              onChange={e => setRow(i, c.key, e.target.value)} onBlur={() => p.onTouch(path)}
                            />
                          )}
                        </td>
                      );
                    })}
                    <td style={{ ...tableTdStyle, padding: '8px 8px' }}>
                      <button
                        type="button" className="nf-btn nf-btn--neutral" style={removeBtn} disabled={disabled} aria-label={`Remove blocker row ${i + 1}`}
                        onClick={() => { p.onEdit('blockers'); p.onChange({ ...v, blockers: v.blockers.filter((_, j) => j !== i) }); }}
                      ><Trash2 size={13} aria-hidden="true" /></button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
      <div style={{ marginTop: 10 }}>
        <button
          type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
          disabled={disabled || !canAddBlocker(v)} onClick={() => p.onChange({ ...v, blockers: [...v.blockers, emptyBlocker()] })}
        ><Plus size={13} aria-hidden="true" /> Add blocker</button>
      </div>
      {listLevel && <div style={errStyle}>{listLevel}</div>}
      <RowErrors messages={messages} />
    </div>
  );
}

/* -------------------------------------------------------------------------------------------------------- plan */

function PlanList(p: FieldsProps) {
  const { values: v, disabled } = p;
  const listLevel = p.errorFor('plan');
  // The validator numbers items after dropping blank ones, so an item's path index is its position among the non-blank ones.
  let nonBlank = -1;
  const pathOf = v.plan.map(item => (item.trim() === '' ? null : `plan[${++nonBlank}]`));
  return (
    <div id={fieldId('plan')}>
      <ol style={{ listStyle: 'none', margin: 0, padding: 0, display: 'flex', flexDirection: 'column', gap: 8 }}>
        {v.plan.map((item, i) => {
          const err = pathOf[i] ? p.errorFor(pathOf[i] as string) : undefined;
          return (
            <li key={i} style={{ display: 'flex', gap: 8, alignItems: 'flex-start' }}>
              <div style={{ flex: 1 }}>
                <input
                  id={pathOf[i] ? fieldId(pathOf[i] as string) : `f-plan-blank-${i}`} aria-label={`Plan item ${i + 1}`} value={item} disabled={disabled} className="nf-field"
                  aria-invalid={err ? true : undefined} style={{ ...fieldStyle, ...invalidBorder(!!err) }}
                  onChange={e => { p.onEdit('plan'); p.onChange({ ...v, plan: v.plan.map((x, j) => (j === i ? e.target.value : x)) }); }}
                  onBlur={() => p.onTouch('plan')}
                />
                {err && <div style={errStyle}>{plain(err)}</div>}
              </div>
              <button
                type="button" className="nf-btn nf-btn--neutral" style={{ ...removeBtn, height: 42 }}
                disabled={disabled || v.plan.length <= 1} aria-label={`Remove plan item ${i + 1}`}
                onClick={() => { p.onEdit('plan'); p.onChange({ ...v, plan: v.plan.filter((_, j) => j !== i) }); }}
              ><Trash2 size={13} aria-hidden="true" /></button>
            </li>
          );
        })}
      </ol>
      <div style={{ marginTop: 10 }}>
        <button
          type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }}
          disabled={disabled || !canAddPlanItem(v)} onClick={() => p.onChange({ ...v, plan: [...v.plan, ''] })}
        ><Plus size={13} aria-hidden="true" /> Add item</button>
      </div>
      {listLevel && <div style={errStyle}>{plain(listLevel)}</div>}
    </div>
  );
}
