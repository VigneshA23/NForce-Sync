import { NotAuthorized } from '../NotAuthorized';
import { useAuth } from '../../lib/auth';
import { TypedApprovalsView } from './TypedApprovalsView';

/**
 * "Status Report Approvals" (Team Lead section): the daily and weekly status reports of the projects the person LEADS (a Daily / Weekly
 * switch on top, as on Report Review). Only for a user who leads at least one project; anyone else gets the not-authorized page, and the
 * server answers 403 for a project they do not lead. The screen itself is {@link ApprovalsView}, shared with Report Review so every
 * approver sees the same thing.
 */
export default function StatusReportApprovalsPage() {
  const { user } = useAuth();
  if ((user?.capabilities?.leadsProjectIds?.length ?? 0) === 0) return <NotAuthorized />;
  return <TypedApprovalsView title="Status Report Approvals" subtitleFor={type => `Review and act on the ${type} status reports of the projects you lead`} />;
}
