import {
  AlertTriangle, CalendarClock, CheckCircle2, CircleSlash, ShieldAlert, UserCog, Users,
} from 'lucide-react';
import { ClickableKpi, KpiCard } from '../../components/KpiCard';
import { useAdminSummary, type AdminReportFilters, type AdminReportState, type AdminSummary } from '../../api/adminStatusReports';
import { extractError } from '../../lib/extractError';
import { formatAsOf } from '../../lib/formatAsOf';
import { btnPrimary } from '../../lib/uiStyles';

/** The tiles that open a state of the list below (Submitted today and Missing today are their own views). */
export type TileState = Extract<AdminReportState, 'PENDING_TL' | 'PENDING_PM' | 'ESCALATED' | 'APPROVED' | 'REJECTED'>;

interface Props {
  filters: AdminReportFilters;
  /** The Missing today table is open (it replaces the list). */
  missingOpen: boolean;
  onSubmittedToday: () => void;
  onState: (state: TileState) => void;
  onMissing: () => void;
}

/** The Audit Log's tile palette (pages/admin/AuditLog.tsx), so the two pages read as one family. */
const ACCENT = { info: '#4C8DD6', ok: '#2FB67C', warn: '#E0A93B', risk: '#E4373D', purple: '#9B6DFF' };

/** Seven tiles across on a wide screen, wrapping on a narrow one (the Audit Log strip is a fixed seven). */
const GRID: React.CSSProperties = { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 };

const SKELETON_HEIGHT = 92;

const ICON = 17;

/**
 * The Daily "Status summary": read-only counts above the filters, drawn with the same KpiCard as the Audit Log (coloured left edge,
 * diagonal wash, accent icon, bold figure). Each tile is a toggle (aria-pressed): the first six open the list below filtered to exactly
 * the set they count; Missing today opens a small table of the projects that owe a report (a missing report has no row). The counts come
 * from the server for the same filters as the list, so a tile's number is the list's row count. The three pending tiles never overlap:
 * a submitted report is with the Team Lead, with the PM directly (the Team Lead filed it), or escalated to the PM.
 */
export function StatusSummaryTiles({ filters, missingOpen, onSubmittedToday, onState, onMissing }: Props) {
  const q = useAdminSummary(filters, true);
  const s: AdminSummary | undefined = q.data;

  if (!s && q.isError) {
    return (
      <div role="alert" aria-label="Status summary" style={{ ...GRID, gridTemplateColumns: '1fr' }}>
        <div style={{
          display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, padding: '10px 14px', borderRadius: 16,
          border: '1px solid var(--line)', borderLeft: `6px solid ${ACCENT.risk}`, background: 'var(--panel)', color: 'var(--txt)',
        }}>
          <span style={{ fontSize: 13 }}>Couldn&apos;t load the status summary. {extractError(q.error)}</span>
          <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => void q.refetch()}>Retry</button>
        </div>
      </div>
    );
  }
  if (!s) {
    return (
      <div role="status" aria-label="Loading status summary" style={GRID}>
        {[0, 1, 2, 3, 4, 5, 6].map(i => <div key={i} className="nf-skeleton" style={{ height: SKELETON_HEIGHT, borderRadius: 16 }} />)}
      </div>
    );
  }

  const asOf = formatAsOf(s.asOf, s.zone);
  const stateOn = (st: TileState) => !missingOpen && !filters.submittedToday && filters.state === st;
  const missingCaption = s.workingDay ? `as of ${asOf}` : `Not a working day · as of ${asOf}`;
  const icon = (I: React.ComponentType<{ size?: number; 'aria-hidden'?: boolean | 'true' }>) => <I size={ICON} aria-hidden="true" />;

  const stateTile = (st: TileState, label: string, value: number, accent: string, ic: React.ReactNode, caption?: string) => (
    <ClickableKpi key={st} pressed={stateOn(st)} onClick={() => onState(st)}>
      <KpiCard icon={ic} label={label} value={value} accent={accent} caption={caption} selected={stateOn(st)} />
    </ClickableKpi>
  );

  return (
    <div role="group" aria-label="Status summary" style={GRID}>
      <ClickableKpi pressed={!missingOpen && filters.submittedToday} onClick={onSubmittedToday}>
        <KpiCard icon={icon(CalendarClock)} label="Submitted today" value={s.submittedToday} accent={ACCENT.info} caption="reports submitted today"
          selected={!missingOpen && filters.submittedToday} />
      </ClickableKpi>
      {stateTile('PENDING_TL', 'Pending with TL', s.pendingWithTl, ACCENT.warn, icon(Users), 'awaiting Team Lead')}
      {stateTile('PENDING_PM', 'Pending with PM', s.pendingWithPm, ACCENT.warn, icon(UserCog), 'awaiting PM')}
      {stateTile('ESCALATED', 'Escalated to PM', s.escalated, ACCENT.purple, icon(ShieldAlert), 'waited past the limit')}
      {stateTile('APPROVED', 'Approved', s.approved, ACCENT.ok, icon(CheckCircle2))}
      {stateTile('REJECTED', 'Rejected', s.rejected, ACCENT.risk, icon(CircleSlash), 'sent back')}
      <ClickableKpi pressed={missingOpen} onClick={onMissing}>
        <KpiCard icon={icon(AlertTriangle)} label="Missing today" value={s.missingToday} accent={ACCENT.risk} caption={missingCaption} selected={missingOpen} />
      </ClickableKpi>
    </div>
  );
}
