import { useState } from 'react';
import { CalendarDays } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { DatePicker } from '../../components/DatePicker';
import { Card, CardTitle } from '../../components/KpiCard';
import { useRemoveSprint, useSaveSprint, useSprintPlan, type SprintDto } from '../../api/sprintPlan';
import { formatDate } from '../../lib/date';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { useToast } from '../../lib/toast';
import { btnPrimary, btnSecondary, btnSm, fieldLabelStyle, fieldStyle } from '../../lib/uiStyles';

/**
 * The sprint plan of a project, on its settings page, for the project's own Project Manager (the server refuses everybody else).
 * The planned dates fill in on a Status Report when the POC types a planned sprint number, so the PM sets them once here.
 * One form adds a sprint or, after "Edit", changes its dates (a sprint number is unique in a project; changing the number means
 * a new sprint). Every rule is the server's: this page only shows its message. A closed project's plan is read-only.
 */
export function SprintPlanCard({ projectId }: { projectId: number }) {
  const plan = useSprintPlan(projectId);
  const save = useSaveSprint(projectId);
  const remove = useRemoveSprint(projectId);
  const { showToast } = useToast();

  const [number, setNumber] = useState('');
  const [start, setStart] = useState('');
  const [end, setEnd] = useState('');
  const [editing, setEditing] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [removing, setRemoving] = useState<SprintDto | null>(null);

  const resetForm = () => { setNumber(''); setStart(''); setEnd(''); setEditing(null); setError(null); };

  const body = (content: React.ReactNode) => (
    <Card style={{ padding: 20, marginTop: 16, maxWidth: 640 }}>
      <CardTitle icon={CalendarDays}>Sprint plan</CardTitle>
      {content}
    </Card>
  );

  if (plan.isLoading) {
    return body(<div className="nf-skeleton" role="status" aria-label="Loading the sprint plan" style={{ height: 96, borderRadius: 10 }} />);
  }
  if (plan.isError || !plan.data) {
    // not an alert: the page already has its own; this card only says what it could not load
    return body(
      <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>
        Couldn&apos;t load the sprint plan. {extractError(plan.error)}{' '}
        <button type="button" className="nf-btn nf-btn--secondary" style={{ ...btnSecondary, ...btnSm }} onClick={() => void plan.refetch()}>Retry</button>
      </div>,
    );
  }

  const data = plan.data;
  const closed = data.closed;
  const busy = save.isPending || remove.isPending;
  const canSave = !closed && !busy && number !== '' && start !== '' && end !== '' && Number(number) > 0;

  const onSave = () => {
    setError(null);
    const n = Number(number);
    save.mutate({ number: n, startDate: start, endDate: end }, {
      onSuccess: () => { showToast('success', `Sprint ${n} saved`); resetForm(); },
      onError: (err) => setError(extractError(err)),
    });
  };

  const startEdit = (s: SprintDto) => {
    setNumber(String(s.number)); setStart(s.startDate); setEnd(s.endDate); setEditing(s.number); setError(null);
  };

  const onRemove = () => {
    if (!removing) return;
    const n = removing.number;
    remove.mutate(n, {
      onSuccess: () => { showToast('success', `Sprint ${n} removed`); setRemoving(null); if (editing === n) resetForm(); },
      onError: (err) => { setRemoving(null); setError(extractError(err)); },
    });
  };

  const minStart = data.projectStartDate ?? undefined;

  return body(
    <>
      <p style={{ margin: '0 0 14px', fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
        When the Status Report POC types a sprint number from this plan, the planned start and end fill in on the report. They can still
        correct the dates there. Once a project has a plan, a report can only be submitted for a planned sprint.
      </p>

      {closed && (
        <div style={{ marginBottom: 14, fontSize: 13, color: 'var(--warn)' }}>This project is closed. Its sprint plan can no longer be changed.</div>
      )}

      {data.sprints.length === 0 ? (
        <div style={{ fontSize: 13, color: 'var(--txt-mut)', marginBottom: 14 }}>
          No sprints planned yet.{closed ? '' : ' Add the first one below.'}
        </div>
      ) : (
        <div style={{ ...tableCardStyle, marginBottom: 16 }}>
          <div style={{ overflowX: 'auto' }}>
            <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead>
                <tr>
                  <th scope="col" style={tableThStyle}>Sprint</th>
                  <th scope="col" style={tableThStyle}>Planned start</th>
                  <th scope="col" style={tableThStyle}>Planned end</th>
                  <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
                </tr>
              </thead>
              <tbody>
                {data.sprints.map(s => (
                  <tr key={s.number}>
                    <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600 }}>Sprint {s.number}</td>
                    <td style={tableTdStyle}>{formatDate(s.startDate)}</td>
                    <td style={tableTdStyle}>{formatDate(s.endDate)}</td>
                    <td style={{ ...tableTdStyle, textAlign: 'right', whiteSpace: 'nowrap' }}>
                      {!closed && (
                        <>
                          <button type="button" className="nf-btn nf-btn--neutral" style={btnSm} disabled={busy} aria-label={`Edit sprint ${s.number}`} onClick={() => startEdit(s)}>Edit</button>
                          <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnSm, marginLeft: 8 }} disabled={busy} aria-label={`Remove sprint ${s.number}`} onClick={() => setRemoving(s)}>Remove</button>
                        </>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {!closed && (
        <form
          aria-label={editing === null ? 'Add a sprint' : `Change sprint ${editing}`}
          onSubmit={e => { e.preventDefault(); if (canSave) onSave(); }}
        >
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 12 }}>
            <div>
              <label htmlFor="sprint-number" style={fieldLabelStyle}>Sprint number</label>
              <input
                id="sprint-number" className="nf-field" style={fieldStyle} inputMode="numeric" maxLength={3} placeholder="3"
                value={number} disabled={busy || editing !== null}
                onChange={e => setNumber(e.target.value.replace(/\D/g, ''))}
              />
            </div>
            <div>
              <label htmlFor="sprint-start" style={fieldLabelStyle}>Sprint starts on</label>
              <DatePicker id="sprint-start" inputStyle={fieldStyle} min={minStart} value={start} disabled={busy} quickNav onChange={setStart} />
            </div>
            <div>
              <label htmlFor="sprint-end" style={fieldLabelStyle}>Sprint ends on</label>
              <DatePicker id="sprint-end" inputStyle={fieldStyle} min={start || minStart} value={end} disabled={busy} quickNav onChange={setEnd} />
            </div>
          </div>

          {error && <div role="alert" style={{ marginTop: 12, fontSize: 13, color: 'var(--risk)' }}>{error}</div>}

          <div style={{ display: 'flex', gap: 10, marginTop: 14, flexWrap: 'wrap' }}>
            <button
              type="submit" className="nf-btn nf-btn--primary"
              style={{ ...btnPrimary, opacity: canSave ? 1 : 0.55 }} disabled={!canSave}
            >
              {save.isPending ? 'Saving…' : editing === null ? 'Save sprint' : `Save sprint ${editing}`}
            </button>
            {(editing !== null || number !== '' || start !== '' || end !== '') && (
              <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} disabled={busy} onClick={resetForm}>
                {editing === null ? 'Clear' : 'Cancel'}
              </button>
            )}
          </div>
        </form>
      )}

      <ConfirmModal
        open={removing !== null}
        onClose={() => { if (!remove.isPending) setRemoving(null); }}
        onConfirm={onRemove}
        title={removing ? `Remove sprint ${removing.number}?` : 'Remove sprint?'}
        message={(
          <p style={{ margin: 0 }}>
            Reports already filed keep their dates. While other sprints stay planned, a report for this sprint number can no longer be
            submitted.
          </p>
        )}
        confirmLabel="Remove sprint"
        isPending={remove.isPending}
        initialFocus="cancel"
      />
    </>,
  );
}
