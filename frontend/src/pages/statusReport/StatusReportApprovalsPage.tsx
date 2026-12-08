import { NotAuthorized } from '../NotAuthorized';
import { useAuth } from '../../lib/auth';
import { ApprovalsView } from './ApprovalsView';

/**
 * "Status Report Approvals" (Team Lead section): the daily status reports of the projects the person LEADS. Only for a user who leads at
 * least one project; anyone else gets the not-authorized page, and the server answers 403 for a project they do not lead. The screen
 * itself is {@link ApprovalsView}, shared with Report Review so every approver sees the same thing.
 */
export default function StatusReportApprovalsPage() {
  const { user } = useAuth();
  if ((user?.capabilities?.leadsProjectIds?.length ?? 0) === 0) return <NotAuthorized />;
  return <ApprovalsView title="Status Report Approvals" subtitle="Review and act on the daily status reports of the projects you lead" />;
}
