import { useSearchParams } from 'react-router-dom';
import { chipStyle } from '../../lib/uiStyles';
import { ApprovalsView } from './ApprovalsView';
import type { ReportType } from './ReportDetail';

/**
 * "Report Review" (Project Manager, Admin, Super Admin): the same screen as the Team Lead's "Status Report Approvals"
 * ({@link ApprovalsView}), over the projects the person manages (every project for an Admin or Super Admin), with a Daily / Weekly
 * switch on top. The Project Manager gets Approve / Reject once a daily report has escalated (and always on a weekly one); Admin and
 * Super Admin only read. The server scopes the rows and answers 403 when there is nothing for the person (the view shows not-authorized).
 * /report-review?report=ID opens that report, and &type=weekly a weekly one (the links in notifications).
 */
export default function ReportReviewPage() {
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
