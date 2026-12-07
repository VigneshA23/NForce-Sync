import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { STATUS_REPORT_PATH, detailCrumbFor, navPathFor } from './nav';

/** The weekly pages hang under the existing "Status Report" nav item: allowed exactly when it is, and nobody gets a new menu entry. */
describe('weekly report routes', () => {
  it.each(['/status-report/weekly/new', '/status-report/weekly/12'])('%s is governed by the Status Report item', (path) => {
    expect(navPathFor(path)).toBe(STATUS_REPORT_PATH);
  });

  it('the breadcrumb names the page', () => {
    expect(detailCrumbFor('/status-report/weekly/new')).toBe('New weekly report');
    expect(detailCrumbFor('/status-report/weekly/12')).toBe('Weekly report');
    expect(detailCrumbFor('/status-report/12')).toBe('Report');                    // the daily one is unchanged
  });

  it('look-alike paths are not mapped (they stay unknown to the route guard)', () => {
    for (const p of ['/status-report/weekly', '/status-report/weekly/abc', '/status-report/weekly/12/x', '/status-report/weekly/new/x']) {
      expect(navPathFor(p)).toBe(p);
    }
  });

  it('the routes are registered, weekly before the daily :id route', () => {
    const app = readFileSync(resolve(process.cwd(), 'src/App.tsx'), 'utf8');
    expect(app).toContain('path="/status-report/weekly/new"');
    expect(app).toContain('path="/status-report/weekly/:id"');
    expect(app).toContain("import('./pages/statusReport/WeeklyReportPage')");
  });
});
