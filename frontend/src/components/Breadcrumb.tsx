import { Link } from 'react-router-dom';

/**
 * The header breadcrumb: "Sync / <page>", or — on a detail page that hangs under a sidebar item — "Sync / <page> / <crumb>"
 * (e.g. "Sync / Status Report POC / Project settings"), where the middle level links back to the parent page.
 * Shell.tsx used to render the two-level form inline; the markup and styles of that form are unchanged.
 */
// The header is a dark gradient in every theme, so the crumb colors are fixed light tones. A theme token such as --txt-mut turns dark
// grey in the light theme and made the middle level (the link) almost invisible (SYNC-918). All three clear 4.5:1 on the header.
const CRUMB_TRAIL = '#B4BAC4';    // "Sync" and the link back to the parent page
const CRUMB_SEPARATOR = '#8D94A0';
const CRUMB_CURRENT = '#F1F3F5';   // the page you are on

export function Breadcrumb({ label, crumb, parentPath }: {
  /** The page's own label (the sidebar item's label, or for a detail page, its parent's). */
  label: string;
  /** An extra last level for a detail page, e.g. "Project settings". */
  crumb?: string;
  /** Where the middle level links to when there is a `crumb`: the parent page. */
  parentPath: string;
}) {
  const separator = <span style={{ fontSize: 13, color: CRUMB_SEPARATOR, margin: '0 5px' }} aria-hidden="true">/</span>;
  return (
    <nav aria-label="Breadcrumb" className="shell-breadcrumb">
      <span style={{ fontSize: 13, color: CRUMB_TRAIL, fontWeight: 500 }}>Sync</span>
      {separator}
      {crumb ? (
        <>
          <Link to={parentPath} style={{ fontSize: 13, color: CRUMB_TRAIL, fontWeight: 500, textDecoration: 'none' }}>{label}</Link>
          {separator}
          <span aria-current="page" style={{ fontSize: 13, color: CRUMB_CURRENT, fontWeight: 500 }}>{crumb}</span>
        </>
      ) : (
        <span aria-current="page" style={{ fontSize: 13, color: CRUMB_CURRENT, fontWeight: 500 }}>{label}</span>
      )}
    </nav>
  );
}
