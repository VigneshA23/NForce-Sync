import { useEffect, useId, useRef } from 'react';
import { motion, AnimatePresence, useReducedMotion } from 'framer-motion';
import { X } from 'lucide-react';

interface ModalProps {
  open: boolean;
  title: string;
  onClose: () => void;
  children: React.ReactNode;
  width?: number;
  /**
   * Fixed target height in px, so the panel renders at the same outer size regardless of how
   * much `children` content there is — short content leaves blank space in the scrollable body
   * instead of shrinking the panel. Still capped to the viewport (via `min(height, 100%)`), so a
   * short window shrinks it rather than overflowing. Omit for the default: panel shrinks to fit
   * its content, capped at the viewport (existing behavior, unaffected callers keep this).
   */
  height?: number;
  /** Sticky footer (e.g. Save/Cancel) rendered outside the scrollable body — never clipped. */
  footer?: React.ReactNode;
}

/** What Tab can land on inside a dialog. */
const FOCUSABLE = [
  'a[href]', 'button:not([disabled])', 'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])', 'textarea:not([disabled])', '[tabindex]:not([tabindex="-1"])',
].join(',');

function focusablesIn(root: HTMLElement): HTMLElement[] {
  return Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE))
    .filter(el => !el.hasAttribute('hidden') && el.getAttribute('aria-hidden') !== 'true');
}

/**
 * Focus handling, done once here for every dialog (see CLAUDE.md: Modal is the only dialog implementation):
 *  - on open, focus moves INTO the dialog — unless something inside already took it (a child's `autoFocus` is kept) — to the
 *    element marked `data-autofocus` if there is one, otherwise to the dialog panel itself, so a screen reader announces it
 *    (its title is the accessible name) and Tab then walks into it from the top. It never guesses "the first field": a date picker
 *    or select that opens on focus must not pop open by itself;
 *  - Tab and Shift+Tab stay inside the dialog;
 *  - on close, focus returns to what had it before the dialog opened (if that is still on the page).
 */
export function Modal({ open, title, onClose, children, width = 440, height, footer }: ModalProps) {
  const reduced = useReducedMotion();
  const panelRef = useRef<HTMLDivElement>(null);
  // A unique id per dialog: with a fixed one, a dialog opened on top of another took the OUTER dialog's title as its name.
  const titleId = useId();

  // Remember what had focus BEFORE this dialog opened. Read while rendering (the click that opens it has not been committed yet),
  // because by the time an effect runs a child's autoFocus may already have moved focus into the dialog.
  const openerRef = useRef<HTMLElement | null>(null);
  const wasOpen = useRef(false);
  if (open && !wasOpen.current) {
    openerRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  }
  wasOpen.current = open;

  useEffect(() => {
    if (!open) return;
    const panel = panelRef.current;
    if (panel && !panel.contains(document.activeElement)) {
      (panel.querySelector<HTMLElement>('[data-autofocus]') ?? panel).focus();
    }
    return () => {
      const opener = openerRef.current;
      if (opener && opener.isConnected) opener.focus();
    };
  }, [open]);

  function onPanelKeyDown(e: React.KeyboardEvent<HTMLDivElement>) {
    if (e.key !== 'Tab') return;
    const panel = panelRef.current;
    if (!panel) return;
    // A dialog stacked on top handles Tab for itself; the one underneath (this panel's ancestor) must not also react.
    e.stopPropagation();
    const items = focusablesIn(panel);
    if (items.length === 0) { e.preventDefault(); panel.focus(); return; }
    const first = items[0];
    const last = items[items.length - 1];
    const active = document.activeElement;
    const inside = !!active && panel.contains(active);
    if (e.shiftKey && (active === first || active === panel || !inside)) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && (active === last || !inside)) { e.preventDefault(); first.focus(); }
  }

  useEffect(() => {
    if (!open) return;
    function onKey(e: KeyboardEvent) {
      if (e.key === 'Escape') onClose();
    }
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [open, onClose]);

  // Lock scrolling behind the dialog. The page scrolls on the document (Shell's
  // <main> sets no overflow), so `body` is the element to freeze. Save/restore the
  // previous values rather than clearing them, so a dialog stacked on top of
  // another leaves the page still locked when only the inner one closes.
  useEffect(() => {
    if (!open) return;
    const { body } = document;
    const prevOverflow = body.style.overflow;
    const prevPaddingRight = body.style.paddingRight;
    // Hiding the scrollbar reclaims its width and would shift the page underneath;
    // pad by exactly that much to keep it visually still. Resolves to 0 for an
    // already-locked body (nested dialog) or an overlay scrollbar, so it can't double up.
    const scrollbarWidth = window.innerWidth - document.documentElement.clientWidth;
    if (scrollbarWidth > 0) {
      const current = parseFloat(getComputedStyle(body).paddingRight) || 0;
      body.style.paddingRight = `${current + scrollbarWidth}px`;
    }
    body.style.overflow = 'hidden';
    return () => {
      body.style.overflow = prevOverflow;
      body.style.paddingRight = prevPaddingRight;
    };
  }, [open]);

  return (
    <AnimatePresence>
      {open && (
        <>
          {/* Backdrop */}
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={{ duration: reduced ? 0 : 0.15 }}
            onClick={onClose}
            aria-hidden="true"
            style={{
              position: 'fixed',
              inset: 0,
              background: 'rgba(0,0,0,.65)',
              backdropFilter: 'blur(3px)',
              zIndex: 900,
            }}
          />
          {/* Panel wrapper — flex-centers the panel. Centering must NOT use
              `transform` on the panel itself: framer-motion owns that property
              while animating scale/y and overwrites it (to `none` once the enter
              animation settles), which would strip a `translate(-50%,-50%)` and
              leave the panel's top-left corner at the viewport centre.
              `pointerEvents: none` keeps backdrop click-to-close working. */}
          <div
            style={{
              position: 'fixed',
              inset: 0,
              zIndex: 901,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              padding: 16,
              pointerEvents: 'none',
            }}
          >
          {/* Panel */}
          <motion.div
            ref={panelRef}
            role="dialog"
            className="nf-modal"
            aria-modal="true"
            aria-labelledby={titleId}
            tabIndex={-1}
            onKeyDown={onPanelKeyDown}
            initial={{ opacity: 0, scale: reduced ? 1 : 0.96, y: reduced ? 0 : 8 }}
            animate={{ opacity: 1, scale: 1, y: 0 }}
            exit={{ opacity: 0, scale: reduced ? 1 : 0.96, y: reduced ? 0 : 4 }}
            transition={{ duration: reduced ? 0 : 0.2, ease: [0.23, 1, 0.32, 1] }}
            style={{
              width: `min(${width}px, 100%)`,
              ...(height != null ? { height: `min(${height}px, 100%)` } : null),
              maxHeight: '100%',
              display: 'flex',
              flexDirection: 'column',
              background: 'var(--panel)',
              border: '1px solid var(--line2)',
              borderRadius: 20,
              boxShadow: '0 28px 70px rgba(0,0,0,.45)',
              overflow: 'hidden',
              pointerEvents: 'auto',
              outline: 'none',   // the panel takes programmatic focus (tabIndex -1); it is a container, not a control
            }}
          >
            {/* Header — sticky, never scrolls */}
            <div
              style={{
                flexShrink: 0,
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                padding: '18px 22px',
                borderBottom: '1px solid var(--line)',
                background: 'linear-gradient(180deg, color-mix(in srgb, var(--brand) 4%, var(--panel)) 0%, var(--panel) 100%)',
              }}
            >
              <h2
                id={titleId}
                style={{
                  fontFamily: '"Inter", "Segoe UI", "Roboto", "Helvetica Neue", Arial, sans-serif',
                  fontSize: 16,
                  fontWeight: 700,
                  letterSpacing: '-0.01em',
                  color: 'var(--txt)',
                  margin: 0,
                }}
              >
                {title}
              </h2>
              <button
                onClick={onClose}
                aria-label="Close dialog"
                style={{
                  background: 'transparent',
                  border: 'none',
                  cursor: 'pointer',
                  color: 'var(--txt-dim)',
                  padding: 6,
                  display: 'flex',
                  alignItems: 'center',
                  borderRadius: 8,
                  transition: 'color 0.14s, background-color 0.14s',
                }}
                onMouseEnter={(e) => { e.currentTarget.style.color = 'var(--txt)'; e.currentTarget.style.background = 'var(--raised)'; }}
                onMouseLeave={(e) => { e.currentTarget.style.color = 'var(--txt-dim)'; e.currentTarget.style.background = 'transparent'; }}
              >
                <X size={16} aria-hidden="true" />
              </button>
            </div>
            {/* Body — scrolls internally so footer buttons stay reachable when content exceeds viewport height */}
            <div style={{
              padding: '20px 22px', flex: 1, minHeight: 0, overflowY: 'auto',
              // Don't hand a wheel gesture off to an ancestor scroller once this
              // region hits its top/bottom edge.
              overscrollBehavior: 'contain',
            }}>{children}</div>
            {/* Footer — sticky, never scrolls or gets clipped */}
            {footer && (
              <div
                className="nf-modal-footer"
                style={{
                  flexShrink: 0,
                  padding: '14px 22px 18px',
                  borderTop: '1px solid var(--line)',
                  background: 'var(--panel)',
                  display: 'flex',
                  gap: 10,
                }}
              >
                {footer}
              </div>
            )}
          </motion.div>
          </div>
        </>
      )}
    </AnimatePresence>
  );
}
