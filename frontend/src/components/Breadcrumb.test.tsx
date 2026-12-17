// @vitest-environment jsdom
/** The header breadcrumb: "Sync / <page>", and on a detail page "Sync / <page> / <crumb>" with the middle level linking back. */
import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { Breadcrumb } from './Breadcrumb';

afterEach(cleanup);

const renderCrumb = (props: React.ComponentProps<typeof Breadcrumb>) =>
  render(<MemoryRouter><Breadcrumb {...props} /></MemoryRouter>);

describe('Breadcrumb', () => {
  it('two levels on an ordinary page: Sync / <page>, the page being the current one', () => {
    renderCrumb({ label: 'Project Dashboard', parentPath: '/projects/dashboard' });
    const nav = screen.getByRole('navigation', { name: 'Breadcrumb' });
    expect(nav.textContent).toBe('Sync/Project Dashboard');
    expect(screen.getByText('Project Dashboard').getAttribute('aria-current')).toBe('page');
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('three levels on a detail page: Sync / Status Report POC / Project settings, the middle one a link to the parent', () => {
    renderCrumb({ label: 'Status Report POC', crumb: 'Project settings', parentPath: '/projects/status-report-poc' });
    const nav = screen.getByRole('navigation', { name: 'Breadcrumb' });
    expect(nav.textContent).toBe('Sync/Status Report POC/Project settings');
    const parent = screen.getByRole('link', { name: 'Status Report POC' });
    expect(parent.getAttribute('href')).toBe('/projects/status-report-poc');
    expect(screen.getByText('Project settings').getAttribute('aria-current')).toBe('page');
    expect(parent.getAttribute('aria-current')).toBeNull();
  });

  // SYNC-918: the header is dark in every theme; a theme token (dark grey in the light theme) made the link unreadable.
  it('uses fixed light colors on the dark header, never a theme token', () => {
    renderCrumb({ label: 'Status Reports', crumb: 'Report', parentPath: '/team-lead/status-reports' });
    const nav = screen.getByRole('navigation', { name: 'Breadcrumb' });
    for (const el of Array.from(nav.querySelectorAll<HTMLElement>('span, a'))) {
      expect(el.style.color, el.textContent ?? '').toMatch(/^(#|rgb)/);
      expect(el.style.color).not.toContain('var(');
    }
  });
});
