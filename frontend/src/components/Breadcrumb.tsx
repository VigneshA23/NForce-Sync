import { Link } from 'react-router-dom';

/**
 * The header breadcrumb: "Sync / <page>", or — on a detail page that hangs under a sidebar item — "Sync / <page> / <crumb>"
 * (e.g. "Sync / Status Report POC / Project settings"), where the middle level links back to the parent page.
 * Shell.tsx used to render the two-level form inline; the markup and styles of that form are unchanged.
 */
export function Breadcrumb({ label, crumb, parentPath }: {
  /** The page's own label (the sidebar item's label, or for a detail page, its parent's). */
  label: string;
  /** An extra last level for a detail page, e.g. "Project settings". */
  crumb?: string;
  /** Where the middle level links to when there is a `crumb`: the parent page. */
  parentPath: string;
}) {
  const separator = <span style={{ fontSize: 13, color: '#3E4450', margin: '0 5px' }} aria-hidden="true">/</span>;
  return (
    <nav aria-label="Breadcrumb" className="shell-breadcrumb">
      <span style={{ fontSize: 13, color: '#6B7280', fontWeight: 500 }}>Sync</span>
      {separator}
      {crumb ? (
        <>
          <Link to={parentPath} style={{ fontSize: 13, color: 'var(--txt-mut)', fontWeight: 500, textDecoration: 'none' }}>{label}</Link>
          {separator}
          <span aria-current="page" style={{ fontSize: 13, color: '#C8CCD2', fontWeight: 500 }}>{crumb}</span>
        </>
      ) : (
        <span aria-current="page" style={{ fontSize: 13, color: '#C8CCD2', fontWeight: 500 }}>{label}</span>
      )}
    </nav>
  );
}
