import { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ConfirmModal } from '../components/ConfirmModal';

/**
 * Warns before someone leaves a page that holds changes that are not saved.
 *  - Closing or reloading the tab: the browser's own "Leave site?" prompt (beforeunload).
 *  - Following an in-app link (sidebar, breadcrumb, any <a href>): the click is held and a confirm dialog asks first; "Cancel" stays
 *    (initial focus is on Cancel), "Leave without saving" goes on to where the link pointed.
 * The app uses a plain BrowserRouter (not a data router), so React Router's useBlocker is not available: the browser's own Back and
 * Forward buttons cannot be held back here and are NOT covered (only a reload or closing the tab is, by beforeunload).
 * Render the returned `dialog` somewhere in the page.
 */
export function useUnsavedChangesGuard(dirty: boolean): { dialog: React.ReactNode } {
  const navigate = useNavigate();
  const [pending, setPending] = useState<string | null>(null);

  useEffect(() => {
    if (!dirty) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [dirty]);

  useEffect(() => {
    if (!dirty) return;
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const a = (e.target as Element | null)?.closest?.('a[href]') as HTMLAnchorElement | null;
      if (!a || (a.target && a.target !== '_self') || a.hasAttribute('download')) return;
      const url = new URL(a.href, window.location.href);
      if (url.origin !== window.location.origin) return;
      const here = window.location.pathname + window.location.search;
      if (url.pathname + url.search === here) return;   // the same page (a hash jump): nothing is lost
      e.preventDefault();
      e.stopPropagation();   // before React Router's own link handler sees it
      setPending(url.pathname + url.search + url.hash);
    };
    document.addEventListener('click', onClick, true);
    return () => document.removeEventListener('click', onClick, true);
  }, [dirty]);

  const stay = useCallback(() => setPending(null), []);
  const leave = useCallback(() => {
    const to = pending;
    setPending(null);
    if (to) navigate(to);
  }, [pending, navigate]);

  const dialog = (
    <ConfirmModal
      open={pending !== null}
      onClose={stay}
      onConfirm={leave}
      title="Leave this page?"
      message="You have changes that are not saved. If you leave now they will be lost."
      confirmLabel="Leave without saving"
      initialFocus="cancel"
    />
  );
  return { dialog };
}
