import { displayDate } from '../../lib/date';
import { S_BLOCKERS, S_DEFECTS, S_DETAILS, S_PLAN, S_SUMMARY, S_TESTS } from '../../lib/statusReport/dailyValidator';
import { W_DEFECTS, W_PLAN, W_STATUS } from '../../lib/statusReport/weeklyValidator';
import { tableCardStyle, tableTdStyle, tableThStyle } from '../../lib/tableStyles';
import { executedSummary, testTotals, type FormValues } from './reportForm';

const cardStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '16px 18px' };
const h2Style: React.CSSProperties = { margin: '0 0 12px', fontSize: 15, fontWeight: 600, color: 'var(--txt)' };
/** Every value is shown as plain text: line breaks kept, nothing interpreted as markup. */
const textStyle: React.CSSProperties = { whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', color: 'var(--txt)', fontSize: 13, lineHeight: 1.55 };

function Pair({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <dt style={{ fontSize: 11, fontWeight: 600, letterSpacing: '0.07em', textTransform: 'uppercase', color: 'var(--txt-mut)' }}>{label}</dt>
      <dd style={{ margin: '4px 0 0', ...textStyle }}>{value.trim() === '' ? '—' : value}</dd>
    </div>
  );
}

/** The read-only view of a report (Review & preview, and a report the person may not edit). Plain text only. */
export function ReportPreview({ values: v, projectName, variant = 'daily' }: { values: FormValues; projectName: string; variant?: 'daily' | 'weekly' }) {
  const totals = testTotals(v.tests);
  const plan = v.plan.filter(p => p.trim() !== '');
  const weekly = variant === 'weekly';
  const defectsTitle = weekly ? W_DEFECTS : S_DEFECTS;
  const planTitle = weekly ? W_PLAN : S_PLAN;
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <section aria-label={S_DETAILS} style={cardStyle}>
        <h2 style={h2Style}>{S_DETAILS}</h2>
        <dl style={{ margin: 0, display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 }}>
          <Pair label="Project" value={projectName} />
          <Pair label="Sprint number" value={v.sprint} />
          <Pair label="Sprint start" value={displayDate(v.sprintStart)} />
          <Pair label="Sprint end" value={displayDate(v.sprintEnd)} />
          <Pair label={weekly ? 'Week starting' : 'Date'} value={displayDate(v.date)} />
          <Pair label="Prepared by" value={v.preparedBy} />
          <Pair label="Reviewed by" value={v.reviewedBy} />
          <Pair label={weekly ? W_STATUS : "Today's status"} value={v.status} />
        </dl>
      </section>

      <section aria-label={S_SUMMARY} style={cardStyle}>
        <h2 style={h2Style}>{S_SUMMARY}</h2>
        <dl style={{ margin: 0, display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Pair label="Summary" value={v.summary} />
          <Pair label="Scope" value={v.scope} />
          <Pair label="Dev Summary" value={v.devSummary} />
          <Pair label="QA Summary" value={v.qaSummary} />
        </dl>
      </section>

      <section aria-label={S_TESTS} style={cardStyle}>
        <h2 style={h2Style}>{S_TESTS}</h2>
        <div style={tableCardStyle}>
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead>
                <tr>{['Module', 'Planned', 'Executed', 'Passed', 'Failed', 'Blocked', 'Remarks'].map(h => <th key={h} scope="col" style={tableThStyle}>{h}</th>)}</tr>
              </thead>
              <tbody>
                {v.tests.map((r, i) => (
                  <tr key={i}>
                    <td style={{ ...tableTdStyle, ...textStyle }}>{r.module}</td>
                    <td style={tableTdStyle}>{r.planned}</td><td style={tableTdStyle}>{r.executed}</td><td style={tableTdStyle}>{r.passed}</td>
                    <td style={tableTdStyle}>{r.failed}</td><td style={tableTdStyle}>{r.blocked}</td>
                    <td style={{ ...tableTdStyle, ...textStyle }}>{r.remarks}</td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr>
                  <th scope="row" style={{ ...tableTdStyle, fontWeight: 700, color: 'var(--txt)' }}>Total</th>
                  <td style={tableTdStyle}>{totals.planned}</td><td style={tableTdStyle}>{totals.executed}</td><td style={tableTdStyle}>{totals.passed}</td>
                  <td style={tableTdStyle}>{totals.failed}</td><td style={tableTdStyle}>{totals.blocked}</td>
                  <td style={{ ...tableTdStyle, fontWeight: 600, color: 'var(--brand-bright)' }}>{executedSummary(totals)}</td>
                </tr>
              </tfoot>
            </table>
          </div>
        </div>
      </section>

      <section aria-label={defectsTitle} style={cardStyle}>
        <h2 style={h2Style}>{defectsTitle}</h2>
        <div style={tableCardStyle}>
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead>
                <tr>
                  <th scope="col" style={tableThStyle}><span className="sr-only">Row</span></th>
                  {[weekly ? 'Raised this week' : 'Raised today', weekly ? 'Closed this week' : 'Closed today', 'Open now', 'Critical / High open', 'Comments'].map(h => <th key={h} scope="col" style={tableThStyle}>{h}</th>)}
                </tr>
              </thead>
              <tbody>
                <tr>
                  <th scope="row" style={{ ...tableTdStyle, fontWeight: 700, color: 'var(--txt)' }}>Count</th>
                  <td style={tableTdStyle}>{v.defects.raised}</td><td style={tableTdStyle}>{v.defects.closed}</td>
                  <td style={tableTdStyle}>{v.defects.open}</td><td style={tableTdStyle}>{v.defects.critHigh}</td>
                  <td style={{ ...tableTdStyle, ...textStyle }}>{v.defects.comments}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <section aria-label={S_BLOCKERS} style={cardStyle}>
        <h2 style={h2Style}>{S_BLOCKERS}</h2>
        {v.blockers.length === 0 ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No blockers.</div> : (
          <div style={tableCardStyle}>
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead><tr>{['Blocker', 'Owner', 'Raised on', 'Status', 'Notes'].map(h => <th key={h} scope="col" style={tableThStyle}>{h}</th>)}</tr></thead>
                <tbody>
                  {v.blockers.map((r, i) => (
                    <tr key={i}>
                      <td style={{ ...tableTdStyle, ...textStyle }}>{r.blocker}</td><td style={{ ...tableTdStyle, ...textStyle }}>{r.owner}</td>
                      <td style={tableTdStyle}>{displayDate(r.raisedOn)}</td><td style={tableTdStyle}>{r.status}</td><td style={{ ...tableTdStyle, ...textStyle }}>{r.notes}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        )}
      </section>

      <section aria-label={planTitle} style={cardStyle}>
        <h2 style={h2Style}>{planTitle}</h2>
        {plan.length === 0 ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>—</div> : (
          <ol style={{ margin: 0, paddingLeft: 20 }}>{plan.map((p, i) => <li key={i} style={textStyle}>{p}</li>)}</ol>
        )}
      </section>
    </div>
  );
}
