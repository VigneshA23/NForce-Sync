import { useState } from 'react';
import { CalendarOff } from 'lucide-react';
import { ConfirmModal } from '../../components/ConfirmModal';
import { DatePicker } from '../../components/DatePicker';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { useAllProjects } from '../../api/projects';
import { httpStatusOf, readRefusal } from '../../api/statusReport';
import { MAX_EXCUSE_REASON, useAddExcuse, useExcuses, useRemoveExcuse, type ExcuseDto } from '../../api/statusReportReview';
import { displayDate } from '../../lib/date';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnNeutral, btnPrimary, btnSm, fieldLabelStyle, fieldStyle, selectStyle, textareaStyle } from '../../lib/uiStyles';

type Notice = { kind: 'error' | 'ok'; text: string } | null;

const noticeStyle = (color: string): React.CSSProperties => ({
  background: `color-mix(in srgb, ${color} 10%, var(--panel))`, border: `1px solid color-mix(in srgb, ${color} 50%, var(--line))`,
  borderRadius: 10, padding: '10px 14px', fontSize: 13, color: 'var(--txt)', lineHeight: 1.5,
});

/** What the server said when it refused, in plain words (its own message wins). */
const refusalText = (err: unknown) => readRefusal(err).message || extractError(err);

/**
 * Admin / Super Admin: excuse a missed day of a project with a reason (for example while it was On Hold), and take an excuse back.
 * An excused day stops counting as missing. The server decides everything (who may, which days, how long a reason may be) and
 * its refusals are shown as they come; anyone else gets 403, shown as the ordinary not-authorized page.
 */
export default function StatusReportExcuses() {
  const projects = useAllProjects();
  const [projectId, setProjectId] = useState<number | null>(null);
  const excuses = useExcuses(projectId);
  const add = useAddExcuse();
  const remove = useRemoveExcuse();
  const [date, setDate] = useState('');
  const [reason, setReason] = useState('');
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [notice, setNotice] = useState<Notice>(null);
  const [removing, setRemoving] = useState<ExcuseDto | null>(null);

  if ((projects.isError && httpStatusOf(projects.error) === 403) || (excuses.isError && httpStatusOf(excuses.error) === 403)) return <NotAuthorized />;

  function submit(e: React.FormEvent) {
    e.preventDefault();
    setNotice(null);
    if (projectId === null) { setFieldError('Choose a project.'); return; }
    if (date === '') { setFieldError('Choose the day to excuse.'); return; }
    const text = reason.trim();
    if (text === '') { setFieldError('A reason is required to excuse a day.'); return; }
    if (text.length > MAX_EXCUSE_REASON) { setFieldError(`The reason is too long (max ${MAX_EXCUSE_REASON} characters).`); return; }
    setFieldError(null);
    add.mutate({ projectId, date, reason: text }, {
      onSuccess: () => { setNotice({ kind: 'ok', text: `${date} is excused.` }); setDate(''); setReason(''); },
      onError: err => setNotice({ kind: 'error', text: refusalText(err) }),
    });
  }

  function confirmRemove() {
    if (removing === null || projectId === null) return;
    const day = removing.date;
    setNotice(null);
    remove.mutate({ projectId, date: day }, {
      onSuccess: () => { setRemoving(null); setNotice({ kind: 'ok', text: `The excuse for ${day} was removed.` }); },
      onError: err => { setRemoving(null); setNotice({ kind: 'error', text: refusalText(err) }); },
    });
  }

  return (
    <div>
      <PageHeader title="Report Excuses" subtitle="Excuse a missed Status Report day, with a reason, so it no longer counts as a missed day." icon={CalendarOff} />

      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 16 }}>
        <div style={{ maxWidth: 420 }}>
          <label htmlFor="excuse-project" style={fieldLabelStyle}>Project</label>
          <select
            id="excuse-project" value={projectId ?? ''} style={selectStyle} disabled={projects.isLoading}
            onChange={e => { setProjectId(e.target.value === '' ? null : Number(e.target.value)); setNotice(null); setFieldError(null); }}
          >
            <option value="">Select a project</option>
            {(projects.data ?? []).map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
          {projects.isError && <div role="alert" style={{ marginTop: 6, fontSize: 12.5, color: 'var(--risk)' }}>{extractError(projects.error)}</div>}
        </div>

        {notice && <div role={notice.kind === 'error' ? 'alert' : 'status'} style={noticeStyle(notice.kind === 'error' ? 'var(--risk)' : 'var(--ok)')}>{notice.text}</div>}

        {projectId === null ? (
          <EmptyState title="Choose a project" hint="Its excused days are listed here, and you can add or remove one." />
        ) : (
          <>
            <form onSubmit={submit} aria-label="Excuse a day" style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 12 }}>
              <h2 style={{ margin: 0, fontSize: 15, fontWeight: 600, color: 'var(--txt)' }}>Excuse a day</h2>
              <div style={{ maxWidth: 220 }}>
                <label htmlFor="excuse-date" style={fieldLabelStyle}>Day</label>
                <DatePicker id="excuse-date" inputStyle={fieldStyle} value={date} quickNav onChange={setDate} />
              </div>
              <div>
                <label htmlFor="excuse-reason" style={fieldLabelStyle}>Reason <span style={{ textTransform: 'none', letterSpacing: 0, fontWeight: 400 }}>(required, max {MAX_EXCUSE_REASON})</span></label>
                <textarea
                  id="excuse-reason" rows={3} value={reason} onChange={e => setReason(e.target.value)} style={textareaStyle}
                  aria-invalid={fieldError ? true : undefined} aria-describedby={fieldError ? 'excuse-error' : undefined}
                />
                {fieldError && <div id="excuse-error" role="alert" style={{ marginTop: 4, fontSize: 12.5, color: 'var(--risk)' }}>{fieldError}</div>}
              </div>
              <div>
                <button type="submit" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={add.isPending}>Excuse this day</button>
              </div>
            </form>

            <ExcuseList query={excuses} onRemove={setRemoving} />
          </>
        )}
      </div>

      <ConfirmModal
        open={removing !== null} onClose={() => setRemoving(null)} onConfirm={confirmRemove} isPending={remove.isPending}
        title="Remove this excuse?" confirmLabel="Remove excuse" initialFocus="cancel"
        message={removing ? `${displayDate(removing.date)} will count as a missed day again until its report is filed or it is excused.` : ''}
      />
    </div>
  );
}

function ExcuseList({ query, onRemove }: { query: ReturnType<typeof useExcuses>; onRemove: (e: ExcuseDto) => void }) {
  if (query.isLoading) {
    return (
      <div role="status" aria-label="Loading excuses">
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10 }} />
      </div>
    );
  }
  if (query.isError || !query.data) {
    return (
      <EmptyState
        title="Couldn't load the excuses" hint={extractError(query.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => query.refetch()}>Retry</button>}
      />
    );
  }
  if (query.data.length === 0) return <EmptyState title="No excused days" hint="Nothing has been excused for this project yet." />;
  return (
    <div style={tableCardStyle}>
      <div style={{ overflowX: 'auto' }}>
        <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <caption className="sr-only">Excused days</caption>
          <thead>
            <tr>
              <th scope="col" style={tableThStyle}>Day</th>
              <th scope="col" style={tableThStyle}>Reason</th>
              <th scope="col" style={tableThStyle}>Excused by</th>
              <th scope="col" style={tableThStyle}><span className="sr-only">Actions</span></th>
            </tr>
          </thead>
          <tbody>
            {query.data.map(e => (
              <tr key={e.date}>
                <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600, whiteSpace: 'nowrap' }}>{displayDate(e.date)}</td>
                <td style={{ ...tableTdStyle, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{e.reason}</td>
                <td style={tableTdStyle}>{e.excusedByName}</td>
                <td style={{ ...tableTdStyle, textAlign: 'right' }}>
                  <button type="button" className="nf-btn nf-btn--neutral" style={{ ...btnNeutral, ...btnSm }} aria-label={`Remove the excuse for ${e.date}`} onClick={() => onRemove(e)}>Remove</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
