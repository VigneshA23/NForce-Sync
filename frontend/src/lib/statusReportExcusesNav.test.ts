import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { getNavPaths } from './nav';

const app = readFileSync('src/App.tsx', 'utf8');

describe('"Report Excuses" is removed', () => {
  it.each(['admin', 'superadmin', 'pm', 'employee'] as const)('%s has no menu entry or path for it', role => {
    expect(getNavPaths(role)).not.toContain('/admin/status-report-excuses');
  });

  it('has no route', () => {
    expect(app).not.toContain('status-report-excuses');
    expect(app).not.toContain('StatusReportExcuses');
  });
});
