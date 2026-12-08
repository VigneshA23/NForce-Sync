/** "10:30 IST" for the business zone, else the zone's own name; the server's instant is shown in the server's zone, never the browser's. */
export function formatAsOf(asOf: string, zone: string): string {
  const t = new Date(asOf);
  if (Number.isNaN(t.getTime())) return '';
  const time = new Intl.DateTimeFormat('en-GB', { timeZone: zone, hour: '2-digit', minute: '2-digit', hour12: false }).format(t);
  return `${time} ${zone === 'Asia/Kolkata' ? 'IST' : zone}`;
}
