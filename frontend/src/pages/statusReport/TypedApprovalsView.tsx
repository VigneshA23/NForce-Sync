import { useSearchParams } from 'react-router-dom';
import { chipStyle } from '../../lib/uiStyles';
import { useStatusReportPendingCount } from '../../api/statusReportReview';
import { ApprovalsView } from './ApprovalsView';
import type { ReportType } from './ReportDetail';

/**
 * The approvals screen with a Daily / Weekly switch on top, shared by "Report Review" (Project Manager, Admin, Super Admin) and
 * "Status Report Approvals" (Team Lead), so every approver finds the Weekly reports in the same place. `?type=weekly` selects the
 * weekly queue (the links in notifications use it); switching clears the open report (an id belongs to one type) and the view is rebuilt,
 * so its filters start fresh too.
 */
export function TypedApprovalsView({ title, subtitleFor }: { title: string; subtitleFor: (type: ReportType) => string }) {
  const [params, setParams] = useSearchParams();
  const type: ReportType = params.get('type') === 'weekly' ? 'weekly' : 'daily';
  // How many reports of each kind wait for THIS person to decide (the same queries as the sidebar badge and the list below, so they agree).
  const pending = { daily: useStatusReportPendingCount(true, 'daily'), weekly: useStatusReportPendingCount(true, 'weekly') };
  const switchType = (next: ReportType) => { if (next !== type) setParams(next === 'weekly' ? { type: 'weekly' } : {}); };

  return (
    <ApprovalsView
      key={type} type={type} title={title} subtitle={subtitleFor(type)}
      headerExtra={(
        <div role="group" aria-label="Report type" style={{ display: 'flex', gap: 8, marginTop: 18 }}>
          {(['daily', 'weekly'] as const).map(t => (
            <button key={t} type="button" className="nf-chip" style={chipStyle(type === t)} aria-pressed={type === t} onClick={() => switchType(t)}>
              {t === 'daily' ? 'Daily' : 'Weekly'}
              {pending[t] > 0 && (
                <span data-testid={`pending-${t}`} title={`${pending[t]} waiting for you`} style={{ marginLeft: 8, minWidth: 18, padding: '0 6px', borderRadius: 999, background: 'var(--brand)', color: '#fff', fontSize: 11, fontWeight: 700, lineHeight: '18px', display: 'inline-block', textAlign: 'center' }}>
                  {pending[t]}
                </span>
              )}
            </button>
          ))}
        </div>
      )}
    />
  );
}
