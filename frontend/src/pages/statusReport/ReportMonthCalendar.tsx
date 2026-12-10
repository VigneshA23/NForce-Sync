import { useState } from 'react';
import { Link } from 'react-router-dom';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import type { DayDto, DayStatus, ProjectStripDto } from '../../api/statusReport';
import { displayDate } from '../../lib/date';
import { DAY_COLORS, DAY_LABEL, PREVIOUS_POC_TEXT, newReportPath, reportPath } from './statusReportUi';

/**
 * The Status Report day calendar: one month at a time, Mon-Sun, Previous / Next and a month title, laid out like the "Monthly activity"
 * calendar on My Dashboard (same cell size variables, gap, day-of-week header and `nf-cal` class; that component is private to
 * Dashboard.tsx, so this is its own file and Dashboard is untouched). The states and colours are the Status Report's (DAY_COLORS, theme
 * tokens only). The board sends the last 28 days only, so a day outside that window is drawn as a plain day with no state and cannot be
 * opened; Previous still walks back to the month reporting started in, and says so.
 */

const DAY_HEADERS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const CELL_PX = 52;
const CELL_GAP = 5;

/** yyyy-MM of a yyyy-MM-dd string. */
const monthOf = (iso: string) => iso.slice(0, 7);

/** The previous / next yyyy-MM, without going through Date's time zone. */
function shiftMonth(key: string, by: number): string {
  const y = Number(key.slice(0, 4));
  const m = Number(key.slice(5, 7)) - 1 + by;
  const year = y + Math.floor(m / 12);
  const month = ((m % 12) + 12) % 12;
  return `${year}-${String(month + 1).padStart(2, '0')}`;
}

/** Every day of a yyyy-MM, as yyyy-MM-dd. */
function daysOfMonth(key: string): string[] {
  const y = Number(key.slice(0, 4));
  const m = Number(key.slice(5, 7));
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return Array.from({ length: last }, (_v, i) => `${key}-${String(i + 1).padStart(2, '0')}`);
}

/** Empty cells before the 1st so it lands in its weekday column (Mon = 0). */
function leadingEmpties(key: string): number {
  const dow = new Date(Date.UTC(Number(key.slice(0, 4)), Number(key.slice(5, 7)) - 1, 1)).getUTCDay();   // 0 = Sun
  return dow === 0 ? 6 : dow - 1;
}

function monthTitle(key: string): string {
  return new Date(Date.UTC(Number(key.slice(0, 4)), Number(key.slice(5, 7)) - 1, 1))
    .toLocaleDateString('en-GB', { month: 'long', year: 'numeric', timeZone: 'UTC' });
}

function NavButton({ disabled, onClick, label, children }: { disabled: boolean; onClick: () => void; label: string; children: React.ReactNode }) {
  const [hovered, setHovered] = useState(false);
  return (
    <button
      type="button"
      onClick={onClick}
      disabled={disabled}
      aria-label={label}
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      style={{
        display: 'inline-flex', alignItems: 'center', gap: 4, padding: '6px 14px', borderRadius: 8, flexShrink: 0,
        background: disabled ? 'transparent' : hovered ? 'color-mix(in srgb, var(--brand) 12%, var(--raised2))' : 'var(--raised2)',
        border: `1px solid ${disabled ? 'transparent' : hovered ? 'color-mix(in srgb, var(--brand) 40%, var(--line))' : 'var(--line)'}`,
        color: disabled ? 'var(--line2)' : hovered ? 'var(--brand-bright)' : 'var(--txt-mut)',
        cursor: disabled ? 'default' : 'pointer', fontSize: 11, fontWeight: 600, fontFamily: 'inherit', transition: 'all 0.15s ease',
      }}
    >
      {children}
    </button>
  );
}

interface CellProps {
  date: string;
  day: DayDto | undefined;
  status: DayStatus | null;
  isToday: boolean;
  projectId: number;
  canFile: boolean;
}

/** Saturday or Sunday, from the date alone (no timezone shift). */
function isWeekendDate(iso: string): boolean {
  const dow = new Date(Date.UTC(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1, Number(iso.slice(8, 10)))).getUTCDay();
  return dow === 0 || dow === 6;
}

/**
 * The status a cell is drawn with. The board only carries the last 28 days up to today, so for any other day (older, or still to
 * come) a Sync holiday or a weekend is shown from the date itself; a day the board does describe keeps the board's word.
 */
function cellStatus(date: string, day: DayDto | undefined, holidays: ReadonlySet<string>): DayStatus | null {
  if (day) return day.status;
  if (holidays.has(date)) return 'holiday';
  if (isWeekendDate(date)) return 'weekend';
  return null;
}

function MonthCell({ date, day, status, isToday, projectId, canFile }: CellProps) {
  const dayNum = String(Number(date.slice(8, 10)));
  const colors = status ? DAY_COLORS[status] : null;
  const label = day ? (day.status === 'previous_poc' ? (day.note || PREVIOUS_POC_TEXT) : DAY_LABEL[day.status]) : status ? DAY_LABEL[status] : 'no status shown';
  const name = `${displayDate(date)}: ${label}`;
  const style: React.CSSProperties = {
    width: 'var(--nf-cal-cell)', height: 'var(--nf-cal-cell)', borderRadius: 7, boxSizing: 'border-box', textDecoration: 'none',
    display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 3,
    background: colors ? colors.background : 'transparent',
    color: colors ? colors.color : 'var(--txt-dim)',
    border: `1.5px solid ${colors ? colors.border : 'var(--line)'}`,
    boxShadow: isToday ? '0 0 0 2px var(--brand-bright), 0 0 8px 2px color-mix(in srgb, var(--brand-bright) 40%, transparent)' : undefined,
  };
  const inner = (
    <>
      <span style={{ fontSize: isToday ? 14 : 13, fontWeight: isToday ? 800 : 600, lineHeight: 1, fontVariantNumeric: 'tabular-nums' }}>{dayNum}</span>
      {colors && <span aria-hidden="true" style={{ width: 4, height: 4, borderRadius: '50%', background: colors.color, flexShrink: 0 }} />}
    </>
  );
  // a day with a report opens it; a day still owed (due, missed) starts one; every other day is not a link
  if (day && day.reportId !== null) {
    return <Link to={reportPath(day.reportId)} title={name} aria-label={name} style={style}>{inner}</Link>;
  }
  if (day && canFile && (day.status === 'due' || day.status === 'missed')) {
    return <Link to={newReportPath(projectId, date)} title={name} aria-label={name} style={style}>{inner}</Link>;
  }
  return <div title={name} role="img" aria-label={name} style={style}>{inner}</div>;
}

/** One project's calendar. `today` is the server's business day (yyyy-MM-dd). The component keeps the month being looked at. */
export function ReportMonthCalendar({ strip, today }: { strip: ProjectStripDto; today: string }) {
  const byDate = new Map(strip.days.map(d => [d.date, d] as const));
  const holidays = new Set(strip.holidays ?? []);
  const dataFrom = strip.days.length > 0 ? strip.days[0].date : null;     // the board's window starts here (28 days, or reporting start)
  const maxMonth = monthOf(today);
  // Previous walks back to the month reporting started in (never before the first day the board has data for)
  const minMonth = monthOf(strip.reportingFrom && dataFrom && strip.reportingFrom < dataFrom ? strip.reportingFrom : (dataFrom ?? today));

  const [month, setMonth] = useState(maxMonth);
  const cells = daysOfMonth(month);
  const monthStart = cells[0];
  const hasPlainPastDays = dataFrom !== null && monthStart < dataFrom && monthStart <= today;

  return (
    <div
      className="nf-cal"
      style={{
        display: 'flex', flexDirection: 'column', alignItems: 'center',
        '--nf-cal-cell': `clamp(34px, 7vw, ${CELL_PX}px)`,
        '--nf-cal-width': `calc(var(--nf-cal-cell) * 7 + ${CELL_GAP * 6}px)`,
      } as React.CSSProperties}
    >
      <div style={{ display: 'flex', alignItems: 'center', width: 'var(--nf-cal-width)', marginBottom: 16 }}>
        <NavButton label="Previous month" disabled={month <= minMonth} onClick={() => setMonth(m => shiftMonth(m, -1))}>
          <ChevronLeft size={13} aria-hidden="true" /> Previous
        </NavButton>
        <h3 aria-live="polite" style={{ flex: 1, textAlign: 'center', margin: 0, fontSize: 14, fontWeight: 700, color: 'var(--txt)', letterSpacing: '-0.01em' }}>
          {monthTitle(month)}
        </h3>
        <NavButton label="Next month" disabled={month >= maxMonth} onClick={() => setMonth(m => shiftMonth(m, 1))}>
          Next <ChevronRight size={13} aria-hidden="true" />
        </NavButton>
      </div>

      <div aria-hidden="true" style={{ display: 'grid', gridTemplateColumns: 'repeat(7, var(--nf-cal-cell))', gap: CELL_GAP, marginBottom: CELL_GAP, width: 'var(--nf-cal-width)' }}>
        {DAY_HEADERS.map(d => (
          <div key={d} style={{ textAlign: 'center', fontSize: 9, color: 'var(--txt-dim)', fontWeight: 700, textTransform: 'uppercase', letterSpacing: '0.07em' }}>{d}</div>
        ))}
      </div>

      <ul aria-label={`Days of ${monthTitle(month)}`} style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gridTemplateColumns: 'repeat(7, var(--nf-cal-cell))', gap: CELL_GAP, width: 'var(--nf-cal-width)' }}>
        {Array.from({ length: leadingEmpties(month) }).map((_v, i) => <li key={`pad-${i}`} aria-hidden="true" data-pad="" />)}
        {cells.map(date => (
          <li key={date}>
            <MonthCell date={date} day={byDate.get(date)} status={cellStatus(date, byDate.get(date), holidays)} isToday={date === today} projectId={strip.projectId} canFile={strip.canFile} />
          </li>
        ))}
      </ul>

      {hasPlainPastDays && (
        <div role="note" style={{ marginTop: 12, width: 'var(--nf-cal-width)', fontSize: 12, color: 'var(--txt-mut)' }}>
          Status is shown for the last 28 days only. Earlier days appear as plain days.
        </div>
      )}
    </div>
  );
}
