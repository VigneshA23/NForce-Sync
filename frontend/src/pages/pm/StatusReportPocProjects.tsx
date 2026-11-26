import { Link } from 'react-router-dom';
import { Settings, UserCheck } from 'lucide-react';
import { EmptyState } from '../../components/EmptyState';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { httpStatusOf, useMyPocProjects, type MyPocProjectDto, type PocProjectStatus } from '../../api/statusReportPoc';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnPrimary, statusPillStyle } from '../../lib/uiStyles';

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
 * "Status Report POC" in the Project Manager's sidebar: their own projects (every status they manage, ON_HOLD and closed ones
 * too) with who currently files each one's status reports, and a Manage link to that project's settings page. The server sends
 * only the PM's own projects and only to the PM role; anyone else gets 403, shown here as the ordinary "not authorized" page.
 */
export default function StatusReportPocProjects() {
  const mine = useMyPocProjects();

  if (mine.isError && httpStatusOf(mine.error) === 403) return <NotAuthorized />;

  return (
    <div>
      <PageHeader
        title="Status Report POC"
        subtitle="Choose a project to set the person who files its status reports."
        icon={UserCheck}
      />
      <div style={{ marginTop: 18 }}>
        {renderBody()}
      </div>
    </div>
  );

  function renderBody() {   // a plain function, not a nested component: a nested component would remount on every render
    if (mine.isLoading) {
      return (
        <div role="status" aria-label="Loading your projects">
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 10 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10, marginBottom: 10 }} />
          <div className="nf-skeleton" style={{ height: 48, borderRadius: 10 }} />
        </div>
      );
    }
    if (mine.isError || !mine.data) {
      return (
        <EmptyState
          title="Couldn't load your projects"
          hint={extractError(mine.error)}
          action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => mine.refetch()}>Retry</button>}
        />
      );
    }
    if (mine.data.length === 0) {
      return <EmptyState title="You don't manage any projects yet" hint="Projects you are the Project Manager of will appear here." />;
    }
    return <ProjectTable rows={mine.data} />;
  }
}

function ProjectTable({ rows }: { rows: MyPocProjectDto[] }) {
  return (
    <div style={tableCardStyle}>
      <div style={{ overflowX: 'auto' }}>
        <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              <th scope="col" style={tableThStyle}>Code</th>
              <th scope="col" style={tableThStyle}>Project</th>
              <th scope="col" style={tableThStyle}>Status</th>
              <th scope="col" style={tableThStyle}>Status report POC</th>
              <th scope="col" style={tableThStyle}><span className="sr-only">Manage</span></th>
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
                <td style={{ ...tableTdStyle, color: r.pocName ? 'var(--txt)' : 'var(--txt-dim)' }}>
                  {r.pocName ?? 'Not assigned'}
                </td>
                <td style={{ ...tableTdStyle, textAlign: 'right' }}>
                  <Link
                    to={`/projects/${r.projectId}/settings`}
                    aria-label={`Manage the Status Report POC of ${r.name}`}
                    style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 12.5, fontWeight: 600, color: 'var(--brand-bright)', textDecoration: 'none' }}
                  >
                    <Settings size={13} aria-hidden="true" /> Manage
                  </Link>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
