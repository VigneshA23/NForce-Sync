import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { ClipboardCheck } from 'lucide-react';
import { PageHeader } from '../../components/PageHeader';
import { btnNeutral, chipStyle } from '../../lib/uiStyles';
import { NotAuthorized } from '../NotAuthorized';
import { ApprovalsView } from './ApprovalsView';
import { ReportDetail, type ReportType } from './ReportDetail';

/**
 * "Report Review" (Project Manager, Admin, Super Admin): the same screen as the Team Lead's "Status Report Approvals"
 * ({@link ApprovalsView}), over the projects the person manages (every project for an Admin or Super Admin), with a Daily / Weekly
 * switch on top. The Project Manager gets Approve / Reject once a daily or weekly report has escalated; Admin and
 * Super Admin only read. The server scopes the rows and answers 403 when there is nothing for the person (the view shows not-authorized).
 * /report-review?report=ID opens that report, and &type=weekly a weekly one (the links in notifications).
 */
/**
 * /report-review?report=ID&view=1 is the read-only preview (the View link of the Team Lead and PM Status Reports pages): the report, who
 * decided it and why, its History and Excel download, with no Approve or Reject. Without view=1 this is the review screen below.
 */
export default function ReportReviewPage() {
  const [params] = useSearchParams();
  const parsed = Number(params.get('report'));
  const id = Number.isInteger(parsed) && parsed > 0 ? parsed : null;
  if (params.get('view') === '1' && id !== null) return <ReportView id={id} type={params.get('type') === 'weekly' ? 'weekly' : 'daily'} />;
  return <ReviewScreen />;
}

/** /team/status-reports/:id (SYNC-885): the same read-only view, reachable by a Team Lead who has no Report Review page. */
export function TeamReportView() {
  const parsed = Number(useParams().id);
  return Number.isInteger(parsed) && parsed > 0 ? <ReportView id={parsed} type="daily" /> : <NotAuthorized />;
}

function ReportView({ id, type }: { id: number; type: ReportType }) {
  const navigate = useNavigate();
  return (
    <div>
      <PageHeader title="Status report" subtitle="Read-only view of the report." icon={ClipboardCheck} />
      <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 14, maxWidth: 980 }}>
        <div>
          <button type="button" className="nf-btn nf-btn--neutral" style={btnNeutral} onClick={() => navigate(-1)}>Back</button>
        </div>
        <ReportDetail key={`${type}:${id}`} id={id} canDecide={false} type={type} readOnly />
      </div>
    </div>
  );
}

function ReviewScreen() {
  const [params, setParams] = useSearchParams();
  const type: ReportType = params.get('type') === 'weekly' ? 'weekly' : 'daily';
  // switching the queue clears the open report (an id belongs to one type); the view is rebuilt, so its filters start fresh too
  const switchType = (next: ReportType) => { if (next !== type) setParams(next === 'weekly' ? { type: 'weekly' } : {}); };

  return (
    <ApprovalsView
      key={type} type={type} title="Report Review" subtitle={`Review and act on the ${type} status reports of your projects`}
      headerExtra={(
        <div role="group" aria-label="Report type" style={{ display: 'flex', gap: 8, marginTop: 18 }}>
          {(['daily', 'weekly'] as const).map(t => (
            <button key={t} type="button" className="nf-chip" style={chipStyle(type === t)} aria-pressed={type === t} onClick={() => switchType(t)}>
              {t === 'daily' ? 'Daily' : 'Weekly'}
            </button>
          ))}
        </div>
      )}
    />
  );
}
