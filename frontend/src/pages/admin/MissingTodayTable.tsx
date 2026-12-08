import { EmptyState } from '../../components/EmptyState';
import { useAdminMissingToday, type AdminReportFilters } from '../../api/adminStatusReports';
import { extractError } from '../../lib/extractError';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { btnPrimary } from '../../lib/uiStyles';
import { formatAsOf } from '../../lib/formatAsOf';

/**
 * What the "Missing today" tile opens: the projects that owe today's Daily report and have none submitted, approved or sent back. A
 * missing report has no row, so the project is the row. Read-only: no action on any line. The project, POC, Team Lead and PM filters
 * apply; the date range, the state and the search do not.
 */
export function MissingTodayTable({ filters }: { filters: AdminReportFilters }) {
  const q = useAdminMissingToday(filters, true);
  const data = q.data;

  if (!data && q.isLoading) {
    return (
      <div role="status" aria-label="Loading missing reports">
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10, marginBottom: 8 }} />
        <div className="nf-skeleton" style={{ height: 44, borderRadius: 10 }} />
      </div>
    );
  }
  if (!data) {
    return (
      <EmptyState
        title="Couldn't load the missing reports" hint={extractError(q.error)}
        action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => void q.refetch()}>Retry</button>}
      />
    );
  }

  const asOf = formatAsOf(data.asOf, data.zone);
  if (!data.workingDay) {
    return <EmptyState title="Not a working day" hint={`Nothing is owed today (a weekend or a company holiday), as of ${asOf}.`} />;
  }
  if (data.projects.length === 0) {
    return <EmptyState title="Nothing is missing today" hint={`Every project that owes today's report has one, as of ${asOf}.`} />;
  }
  return (
    <div style={tableCardStyle}>
      <div style={{ padding: '10px 14px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
        Projects that owe today&apos;s Daily report and have not submitted it, as of {asOf}.
      </div>
      <div style={{ overflowX: 'auto' }}>
        <table className="nf-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <caption className="sr-only">Projects missing today&apos;s Daily report</caption>
          <thead>
            <tr>
              <th scope="col" style={tableThStyle}>Project</th>
              <th scope="col" style={tableThStyle}>POC</th>
              <th scope="col" style={tableThStyle}>Team Lead</th>
              <th scope="col" style={tableThStyle}>PM</th>
            </tr>
          </thead>
          <tbody>
            {data.projects.map(p => (
              <tr key={p.projectId}>
                <td style={{ ...tableTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{p.projectName}</td>
                <td style={tableTdStyle}>{p.pocName}</td>
                <td style={tableTdStyle}>{p.tlName ?? ''}</td>
                <td style={tableTdStyle}>{p.pmName ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
