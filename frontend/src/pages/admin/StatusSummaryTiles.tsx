import { useAdminSummary, type AdminReportFilters, type AdminReportState, type AdminSummary } from '../../api/adminStatusReports';
import { extractError } from '../../lib/extractError';
import { btnPrimary } from '../../lib/uiStyles';

/** The tiles the page can open: the other states are chosen with the existing chips. */
export type TileState = Extract<AdminReportState, 'PENDING' | 'APPROVED' | 'REJECTED' | 'ESCALATED'>;

interface Props {
  filters: AdminReportFilters;
  /** The Missing today table is open (it replaces the list). */
  missingOpen: boolean;
  onSubmittedToday: () => void;
  onState: (state: TileState) => void;
  onMissing: () => void;
}

/** One tile is this tall whether it is loading, loaded or failed, so nothing below it jumps. */
const TILE_HEIGHT = 92;

const GRID: React.CSSProperties = { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 };

/** "10:30 IST" for the business zone, else the zone's own name; the server's instant is shown in the server's zone, never the browser's. */
export function formatAsOf(asOf: string, zone: string): string {
  const t = new Date(asOf);
  if (Number.isNaN(t.getTime())) return '';
  const time = new Intl.DateTimeFormat('en-GB', { timeZone: zone, hour: '2-digit', minute: '2-digit', hour12: false }).format(t);
  return `${time} ${zone === 'Asia/Kolkata' ? 'IST' : zone}`;
}

function tileStyle(pressed: boolean, accent: string): React.CSSProperties {
  return {
    display: 'flex', flexDirection: 'column', justifyContent: 'space-between', alignItems: 'flex-start', gap: 4,
    height: TILE_HEIGHT, padding: '10px 14px', textAlign: 'left', cursor: 'pointer', borderRadius: 10,
    border: `1px solid ${pressed ? 'var(--brand-bright)' : 'var(--line2)'}`, borderLeft: `4px solid ${accent}`,
    background: pressed ? 'color-mix(in srgb, var(--brand) 10%, var(--panel))' : 'var(--raised)', color: 'var(--txt)',
  };
}

function Tile({ label, count, caption, pressed, accent, onClick }: {
  label: string; count: number; caption?: string; pressed: boolean; accent: string; onClick: () => void;
}) {
  return (
    <button type="button" className="nf-tile" aria-pressed={pressed} style={tileStyle(pressed, accent)} onClick={onClick}>
      <span style={{ fontSize: 12, fontWeight: 600, color: pressed ? 'var(--brand-bright)' : 'var(--txt-mut)' }}>{label}</span>
      <span style={{ fontSize: 24, fontWeight: 700, lineHeight: 1.1, fontVariantNumeric: 'tabular-nums' }}>{count}</span>
      <span style={{ fontSize: 11, color: 'var(--txt-mut)', minHeight: 14 }}>{caption ?? ''}</span>
    </button>
  );
}

/**
 * The Daily "Status summary": read-only counts above the filters. Each tile is a toggle button (aria-pressed): the first four open
 * the list below filtered to exactly the set they count; Missing today opens a small table of the projects that owe a report (a missing
 * report has no row). The counts come from the server for the same filters as the list, so a tile's number is the list's row count.
 * Pending with TL and Escalated to PM exist only behind the Escalated flag (no TL or escalation flow yet: they are 0 and open an empty list).
 */
export function StatusSummaryTiles({ filters, missingOpen, onSubmittedToday, onState, onMissing }: Props) {
  const q = useAdminSummary(filters, true);
  const s: AdminSummary | undefined = q.data;

  if (!s && q.isError) {
    return (
      <div role="alert" aria-label="Status summary" style={{ ...GRID, gridTemplateColumns: '1fr' }}>
        <div style={{ ...tileStyle(false, 'var(--risk)'), cursor: 'default', flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontSize: 13 }}>Couldn&apos;t load the status summary. {extractError(q.error)}</span>
          <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => void q.refetch()}>Retry</button>
        </div>
      </div>
    );
  }
  if (!s) {
    return (
      <div role="status" aria-label="Loading status summary" style={GRID}>
        {[0, 1, 2, 3, 4].map(i => <div key={i} className="nf-skeleton" style={{ height: TILE_HEIGHT, borderRadius: 10 }} />)}
      </div>
    );
  }

  const asOf = formatAsOf(s.asOf, s.zone);
  const stateOn = (st: TileState) => !missingOpen && !filters.submittedToday && filters.state === st;
  const missingCaption = s.workingDay ? `as of ${asOf}` : `Not a working day · as of ${asOf}`;

  return (
    <div role="group" aria-label="Status summary" style={GRID}>
      <Tile label="Submitted today" count={s.submittedToday} caption="reports submitted today" accent="var(--info)"
        pressed={!missingOpen && filters.submittedToday} onClick={onSubmittedToday} />
      <Tile label="Pending" count={s.pending} caption="awaiting PM" accent="var(--warn)" pressed={stateOn('PENDING')} onClick={() => onState('PENDING')} />
      {s.escalatedEnabled && (
        <>
          <Tile label="Pending with TL" count={s.pendingWithTl} accent="var(--info)" pressed={stateOn('ESCALATED')} onClick={() => onState('ESCALATED')} />
          <Tile label="Escalated to PM" count={s.escalated} accent="var(--info)" pressed={stateOn('ESCALATED')} onClick={() => onState('ESCALATED')} />
        </>
      )}
      <Tile label="Approved" count={s.approved} accent="var(--ok)" pressed={stateOn('APPROVED')} onClick={() => onState('APPROVED')} />
      <Tile label="Rejected" count={s.rejected} caption="sent back" accent="var(--risk)" pressed={stateOn('REJECTED')} onClick={() => onState('REJECTED')} />
      <Tile label="Missing today" count={s.missingToday} caption={missingCaption} accent="var(--risk)" pressed={missingOpen} onClick={onMissing} />
    </div>
  );
}
