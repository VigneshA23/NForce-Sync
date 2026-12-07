import { Modal } from './Modal';
import { btnDanger, btnNeutral, btnPrimary } from '../lib/uiStyles';

interface ConfirmModalProps {
  open: boolean;
  onClose: () => void;
  onConfirm: () => void;
  title: string;
  message: React.ReactNode;
  confirmLabel: string;
  isPending?: boolean;
  /**
   * Opt-in: put initial keyboard focus on Cancel when the dialog opens — the safe default for a destructive confirm. Left unset,
   * a confirm behaves as before (Modal moves focus to the dialog itself, no button is pre-focused).
   */
  initialFocus?: 'cancel';
  /** Look of the confirm button: 'danger' (default, for destroying something) or 'primary' (for a plain "go ahead", e.g. Submit). */
  confirmTone?: 'danger' | 'primary';
}

/** Shared "Are you sure?" confirmation dialog built on the base Modal — the reusable
 *  counterpart to the ConfirmModal copies duplicated locally in BusinessRules.tsx and
 *  OrganizationMasters.tsx. New confirm flows should import this instead of redefining one. */
export function ConfirmModal({ open, onClose, onConfirm, title, message, confirmLabel, isPending = false, initialFocus, confirmTone = 'danger' }: ConfirmModalProps) {
  return (
    <Modal
      open={open}
      title={title}
      onClose={onClose}
      width={420}
      footer={
        <div style={{ display: 'flex', gap: 10, marginLeft: 'auto' }}>
          {/* OneHR dialog order: dismiss on the left, the action on the right. */}
          <button onClick={onClose} className="nf-btn nf-btn--neutral" style={btnNeutral} data-autofocus={initialFocus === 'cancel' ? '' : undefined}>Cancel</button>
          <button onClick={onConfirm} disabled={isPending} className={`nf-btn nf-btn--${confirmTone}`} style={confirmTone === 'primary' ? btnPrimary : btnDanger}>
            {isPending ? 'Working…' : confirmLabel}
          </button>
        </div>
      }
    >
      <div style={{ fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.7 }}>{message}</div>
    </Modal>
  );
}
