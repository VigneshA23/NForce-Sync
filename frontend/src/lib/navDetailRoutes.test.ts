import { describe, expect, it } from 'vitest';
import { getNavPaths, navPathFor } from './nav';
import type { Role } from './types';

describe('navPathFor', () => {
  it('maps a Team EOD Status detail URL back to its sidebar parent, so the route guard allows it', () => {
    expect(navPathFor('/my-reports/eod-status/167')).toBe('/my-reports/eod-status');
  });

  it('leaves ordinary and non-matching paths untouched', () => {
    expect(navPathFor('/my-reports/eod-status')).toBe('/my-reports/eod-status');
    expect(navPathFor('/my-reports/overview')).toBe('/my-reports/overview');
    expect(navPathFor('/my-reports/eod-status/abc')).toBe('/my-reports/eod-status/abc');
    expect(navPathFor('/my-reports/eod-status/167/extra')).toBe('/my-reports/eod-status/167/extra');
  });
});

describe('navPathFor: project settings (Status Report POC)', () => {
  it('maps a project settings URL to the Status Report POC page, so the guard allows it exactly when that item is allowed', () => {
    expect(navPathFor('/projects/12/settings')).toBe('/projects/status-report-poc');
  });

  it('only maps a numeric id and the exact path', () => {
    expect(navPathFor('/projects/abc/settings')).toBe('/projects/abc/settings');
    expect(navPathFor('/projects/12/settings/extra')).toBe('/projects/12/settings/extra');
    expect(navPathFor('/projects/12')).toBe('/projects/12');
  });

  it('is allowed for the Project Manager role only; Employee and Admin have no Status Report POC item, so the guard refuses them', () => {
    const allowed = (role: Role) => getNavPaths(role).includes(navPathFor('/projects/12/settings'));
    expect(allowed('pm')).toBe(true);
    expect(allowed('employee')).toBe(false);
    expect(allowed('admin')).toBe(false);
  });
});
