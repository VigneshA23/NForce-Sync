import { parseDate } from './dailyValidator';
import { addDays, dmy } from './weekDates';

export interface PlannedSprint { number: number; startDate: string; endDate: string }

export interface WeekSprints {
  /** "8" or "8, 9": the planned sprints the week touches, in order; empty when none. */
  sprint: string;
  /** The first sprint's start and the last sprint's end (yyyy-MM-dd); empty when none. */
  start: string;
  end: string;
  /** One "Sprint 8: 30-10-2026 to 12-11-2026" per sprint the week touches. */
  lines: string[];
  /** What the PM still has to do (no plan, or the week runs past / starts before the planned sprints); empty when the week is fully covered. */
  warning: string;
}

const NONE: WeekSprints = { sprint: '', start: '', end: '', lines: [], warning: '' };

/**
 * The sprints a Weekly report falls in, from the Project Manager's plan (the same rule as the server, which stays the authority).
 * A week (Monday to Friday) can touch two sprints: the one that is ending and the next one. When the next sprint is not planned yet
 * the warning asks the POC to request it from the PM. Nothing until the plan has loaded (`plan` undefined) or a week is chosen.
 */
export function weekSprints(plan: PlannedSprint[] | undefined, mondayIso: string): WeekSprints {
  const monday = parseDate(mondayIso);
  if (plan === undefined || monday === null) return NONE;
  if (plan.length === 0) {
    return { ...NONE, warning: 'Sprint details have not been configured for this project. Please contact your Project Manager to configure the sprint details.' };
  }
  const iso = mondayIso.trim();
  const friday = addDays(iso, 4);
  const hit = plan
    .filter(s => parseDate(s.startDate) !== null && parseDate(s.endDate) !== null && s.endDate >= iso && s.startDate <= friday)
    .sort((a, b) => (a.startDate < b.startDate ? -1 : 1));
  if (hit.length === 0) {
    return { ...NONE, warning: 'No sprint in the plan covers this week. Please request your Project Manager to add the sprint.' };
  }
  const first = hit[0], last = hit[hit.length - 1];
  const end = hit.reduce((m, s) => (s.endDate > m ? s.endDate : m), last.endDate);
  let warning = '';
  if (end < friday) {
    const next = last.number + 1;
    warning = `Sprint ${next} has not been configured from ${dmy(addDays(end, 1))}. Please request your Project Manager to add Sprint ${next}.`;
  } else if (first.startDate > iso) {
    warning = `No sprint in the plan covers ${dmy(iso)} to ${dmy(addDays(first.startDate, -1))}. Please request your Project Manager to add the earlier sprint.`;
  }
  return {
    sprint: hit.map(s => String(s.number)).join(', '), start: first.startDate, end, warning,
    lines: hit.map(s => `Sprint ${s.number}: ${dmy(s.startDate)} to ${dmy(s.endDate)}`),
  };
}
