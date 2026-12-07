import { UserCheck } from 'lucide-react';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import {
  httpStatusOf, useProjectsMissingPoc, useRemindPms,
  type MissingPocProjectDto, type MissingPocReason, type PocProjectStatus, type RemindPmsResult,
} from '../../api/statusReportPoc';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { useToast } from '../../lib/toast';
import { btnPrimary, btnSecondary, statusPillStyle } from '../../lib/uiStyles';

export const REASON_LABEL: Record<MissingPocReason, string> = {
  NO_POC: 'No POC set',
  POC_NO_LONGER_VALID: 'POC no longer valid',
};

const STATUS_LABEL: Record<PocProjectStatus, string> = {
  ACTIVE: 'Active',
  ON_HOLD: 'On Hold',
  COMPLETED: 'Completed',
  INACTIVE: 'Inactive',
};

const STATUS_COLOR: Record<PocProjectStatus, string> = {
  ACTIVE: 'var(--ok)',
  ON_HOLD: 'var(--warn)',
  COMPLETED: 'var(--info)',
  INACTIVE: 'var(--txt-dim)',
};

/**
 * Admin / Super Admin, read-only: the Active and On Hold projects that have no usable Status Report POC — either none is set, or
 * the stored one no longer qualifies — by project name. The server decides who may open it (anyone else gets 403, shown as the
 * ordinary "not authorized" page). Setting a POC is the project's Project Manager's job, on their own settings page.
 */
export default function StatusReportPocCoverage() {
  const missing = useProjectsMissingPoc();
  const remind = useRemindPms();
  const { showToast } = useToast();

  if (missing.isError && httpStatusOf(missing.error) === 403) return <NotAuthorized />;

  // Only when there is something listed to remind about; one press at a time.
  const canRemind = !!missing.data && missing.data.length > 0 && !remind.isPending;

  function onRemind() {
    remind.mutate(undefined, {
      onSuccess: (result) => showToast('success', remindMessage(result)),
      onError: (err) => showToast('error', extractError(err)),
    });
  }

  return (
    <div>
      <PageHeader
        title="Status Report POC coverage"
        subtitle="Active and On Hold projects with no Status Report POC, or whose POC no longer qualifies."
        icon={UserCheck}
        actions={
          <button
            type="button"
            className="nf-btn nf-btn--secondary"
            style={{ ...btnSecondary, opacity: canRemind ? 1 : 0.55 }}
            disabled={!canRemind}
            onClick={onRemind}
          >
            {remind.isPending ? 'Reminding…' : 'Remind PMs'}
          </button>
        }
      />
      <div style={{ marginTop: 18 }}>
        {renderBody()}
      </div>
    </div>
  );

  function renderBody() {   // a plain function, not a nested component: a nested component would remount on every render
    if (missing.isLoading) {
      return (
        <div role="status" aria-label="Loading projects without a POC">
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 10 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 10 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10 }} />
        </div>
      );
    }
    if (missing.isError || !missing.data) {
      return (
        <EmptyState
          title="Couldn't load the list"
          hint={extractError(missing.error)}
          action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => missing.refetch()}>Retry</button>}
        />
      );
    }
    if (missing.data.length === 0) {
      return <EmptyState title="Every Active and On Hold project has a Status Report POC" hint="Nothing needs attention." />;
    }
    return <CoverageTable rows={missing.data} />;
  }
}

/** What the button reports: how many reminders went out and how many projects were skipped, and why. */
export function remindMessage(r: RemindPmsResult): string {
  const skipped = r.skippedAlreadyNudged + r.skippedPmInactive;
  return `Reminders sent: ${r.sent}. Skipped: ${skipped} (${r.skippedAlreadyNudged} already reminded, ${r.skippedPmInactive} PM inactive).`;
}

function CoverageTable({ rows }: { rows: MissingPocProjectDto[] }) {
  return (
    <div style={tableCardStyle}>
      <div style={{ overflowX: 'auto' }}>
        <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              <th scope="col" style={tableThStyle}>Code</th>
              <th scope="col" style={tableThStyle}>Project</th>
              <th scope="col" style={tableThStyle}>Status</th>
              <th scope="col" style={tableThStyle}>Project Manager</th>
              <th scope="col" style={tableThStyle}>Reason</th>
            </tr>
          </thead>
          <tbody>
            {rows.map(r => (
              <tr key={r.projectId}>
                <td style={{ ...tableTdStyle, fontWeight: 600, color: 'var(--txt)' }}>{r.code}</td>
                <td style={{ ...tableTdStyle, color: 'var(--txt)' }}>{r.name}</td>
                <td style={tableTdStyle}>
                  <span style={statusPillStyle(STATUS_COLOR[r.status])}>{STATUS_LABEL[r.status]}</span>
                </td>
                <td style={{ ...tableTdStyle, color: r.pmName ? 'var(--txt)' : 'var(--txt-dim)' }}>{r.pmName ?? '—'}</td>
                <td style={tableTdStyle}>
                  <span style={{ color: 'var(--txt)' }}>{REASON_LABEL[r.reason]}</span>
                  {r.reason === 'POC_NO_LONGER_VALID' && r.pocName && (
                    <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>{r.pocName}</div>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
