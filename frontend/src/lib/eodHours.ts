/**
 * Submit EOD's hours arithmetic, kept pure so the numbers on screen can be tested against the server's rules
 * (EodService.validateLoggedDay): task hours are summed exactly, never rounded to whole minutes, and an approved
 * time adjustment is credited as hours rounded to two decimals.
 */

/** Hours credited for an active time adjustment, rounded to 2 decimals exactly like the server does. */
export function adjustmentHoursFor(adjMins: number, adjActive: boolean): number {
  return adjActive ? Math.round((adjMins / 60) * 100) / 100 : 0;
}

/** The day's logged hours: the typed task hours (exact) plus any active adjustment. */
export function effectiveLoggedHoursFor(taskHours: number, adjMins: number, adjActive: boolean): number {
  return taskHours + adjustmentHoursFor(adjMins, adjActive);
}

/**
 * The remaining hours to display, always two decimals and rounded UP so a real shortfall never reads "0.00".
 * The 1e-9 absorbs float noise: 8 - 7.95 is 0.04999999999999982 in floating point and must still read 0.05.
 */
export function shortfallLabel(expectedHours: number, loggedHours: number): string {
  const shortBy = Math.max(0, expectedHours - loggedHours);
  return (Math.ceil(shortBy * 100 - 1e-9) / 100).toFixed(2);
}
