import { Link } from 'react-router-dom';
import { DatePicker } from '../../components/DatePicker';
import { btnPrimary, fieldLabelStyle, fieldStyle, selectStyle } from '../../lib/uiStyles';
import type { RuleIssueDto } from '../../api/statusReport';
import { weeklyReportPath } from '../../api/statusReportWeekly';
import { addDays, dmy } from '../../lib/statusReport/weekDates';

/** The "Week rules" list: what the server says stops this week (not owed, already filed, not ready), each on its own line. */
export function WeekRulesPanel({ rules }: { rules: RuleIssueDto[] }) {
  if (rules.length === 0) return null;
  return (
    <section aria-label="Week rules" style={{ background: 'var(--panel)', border: '1px solid var(--warn)', borderRadius: 12, padding: '14px 18px' }}>
      <h2 style={{ margin: 0, fontSize: 14, fontWeight: 600, color: 'var(--warn)' }}>Week rules</h2>
      <ul style={{ margin: '8px 0 0', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
        {rules.map((r, n) => (
          <li key={`${r.code}:${n}`}>
            {r.message}{' '}
            {r.existingReportId ? <Link to={weeklyReportPath(r.existingReportId)} style={{ color: 'var(--brand-bright)', fontWeight: 600 }}>Open that report</Link> : null}
          </li>
        ))}
      </ul>
    </section>
  );
}

/**
 * Step 1 of a NEW weekly report: only the project and the week are asked for. The person picks ANY day of the week (the box shows
 * its Monday to Friday), then builds the report from the week's approved daily reports; the full form opens afterwards, filled in.
 * Pure UI: the page owns the state and does the building.
 */
export function WeeklyPickStep(p: {
  projects: { projectId: number; projectName: string }[];
  projectId: string;
  /** The day the person picked (any day of the week), yyyy-MM-dd or ''. */
  pickedDay: string;
  /** That week's Monday, or '' while no valid day is picked. */
  monday: string;
  busy: boolean;
  /** Build is refused while the project or week is missing, or the advisory week rules already say this week cannot be filed. */
  canBuild: boolean;
  onProject: (projectId: string) => void;
  onPickDay: (iso: string) => void;
  onBuild: () => void;
}) {
  return (
    <section aria-label="Choose the week" style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, padding: '18px 20px', maxWidth: 860 }}>
      <h2 style={{ margin: 0, fontSize: 16, color: 'var(--txt)' }}>Choose the week</h2>
      <p style={{ margin: '8px 0 16px', fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
        You do not type this report from scratch. Choose the week and the report is built from the approved daily reports: repeated
        information is merged and each day&apos;s details are listed with their date. You can then edit everything before you save it.
      </p>
      <div style={{ display: 'grid', gridTemplateColumns: 'minmax(180px, 1fr) minmax(160px, 220px) minmax(200px, 1fr)', gap: 14, alignItems: 'end' }}>
        <div>
          <label htmlFor="weekly-pick-project" style={fieldLabelStyle} className="nf-required" data-required="true">Project</label>
          <select
            id="weekly-pick-project" value={p.projectId} disabled={p.busy} className="nf-field" aria-required="true"
            onChange={e => p.onProject(e.target.value)} style={selectStyle}
          >
            <option value="">Select a project…</option>
            {p.projects.map(pr => <option key={pr.projectId} value={pr.projectId}>{pr.projectName}</option>)}
          </select>
        </div>
        <div>
          <label htmlFor="weekly-pick-week" style={fieldLabelStyle} className="nf-required" data-required="true">Week (Monday to Friday)</label>
          <DatePicker id="weekly-pick-week" value={p.pickedDay} disabled={p.busy} quickNav ariaRequired inputStyle={fieldStyle} onChange={p.onPickDay} />
        </div>
        <input
          readOnly aria-label="Week range" value={p.monday ? `${dmy(p.monday)} to ${dmy(addDays(p.monday, 4))}` : ''} placeholder="Pick any day of the week"
          style={{ ...fieldStyle, background: 'var(--bg)', color: 'var(--txt)' }}
        />
      </div>
      <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 16 }}>
        <button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} disabled={!p.canBuild || p.busy} onClick={p.onBuild}>
          {p.busy ? 'Building the report…' : 'Build the report from the approved daily reports'}
        </button>
      </div>
    </section>
  );
}
