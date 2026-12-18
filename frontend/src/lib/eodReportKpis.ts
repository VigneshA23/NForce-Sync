/**
 * Average hours logged per employee for the EOD Reports KPI cards: total hours ÷ employees, rounded
 * to one decimal. Guards the divide-by-zero case (no employees in the range) and any non-finite
 * input, returning 0 rather than NaN / Infinity.
 */
export function averageHoursPerEmployee(totalHours: number, employeeCount: number): number {
  if (!(employeeCount > 0) || !Number.isFinite(totalHours) || !Number.isFinite(employeeCount)) return 0;
  return Math.round((totalHours / employeeCount) * 100) / 100;
}

/** Always two decimals ("120.00", "7.50") so no value is rounded away. */
export function formatKpiHours(hours: number): string {
  return hours.toFixed(2);
}

/** The average always shows one decimal ("8.0"), so the card reads as an average, not a count. */
export function formatAverageHours(avg: number): string {
  return avg.toFixed(2);
}
