// @vitest-environment jsdom
import { beforeEach, describe, expect, it } from 'vitest';
import { pathToRestoreAfterReload, rememberPath, resetLastPathForTests } from './lastPath';
import type { ServerUserCapabilities } from './auth';

const caps = { leadsProjectIds: [], leadsProjectNames: [], managesProjectIds: [], managesProjectNames: [], hasDirectReports: false,
  eodForm: 'PROJECT_GROUPED', submitsEod: true, pocProjectIds: [], statusReportMenuVisible: true } as unknown as ServerUserCapabilities;

beforeEach(() => { sessionStorage.clear(); resetLastPathForTests(); });

describe('reopening the page after a reload that landed on "/" (SYNC-894)', () => {
  it('reopens the remembered page, with its query', () => {
    rememberPath(7, '/eod/history', '?status=APPROVED');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBe('/eod/history?status=APPROVED');
  });
  it('does nothing unless the page load was a reload', () => {
    rememberPath(7, '/eod/history');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'navigate')).toBeNull();
  });
  it('only once per page load', () => {
    rememberPath(7, '/eod/history');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBe('/eod/history');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBeNull();
  });
  it('never someone else\'s page, and never one this user may not open', () => {
    rememberPath(8, '/eod/history');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBeNull();
    resetLastPathForTests();
    rememberPath(7, '/admin/users');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBeNull();
  });
  it('never remembers "/" or the login page, and an empty store restores nothing', () => {
    rememberPath(7, '/'); rememberPath(7, '/login');
    expect(pathToRestoreAfterReload(7, 'employee', caps, 'reload')).toBeNull();
  });
});
