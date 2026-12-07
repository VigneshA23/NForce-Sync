import { useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { ArrowLeft, PauseCircle, Settings, UserCheck } from 'lucide-react';
import { AsyncCombobox, type ComboOption } from '../../components/AsyncCombobox';
import { ConfirmModal } from '../../components/ConfirmModal';
import { EmptyState } from '../../components/EmptyState';
import { Card, CardTitle } from '../../components/KpiCard';
import { PageHeader } from '../../components/PageHeader';
import { NotAuthorized } from '../NotAuthorized';
import { SprintPlanCard } from './SprintPlanCard';
import {
  MAX_POC_SEARCH_LENGTH, currentPocFromConflict, httpStatusOf, isProjectClosed,
  usePocCandidates, useSaveStatusReportPoc, useStatusReportPoc, type StatusReportPocDto,
} from '../../api/statusReportPoc';
import { extractError } from '../../lib/extractError';
import { useToast } from '../../lib/toast';
import { useDebouncedValue } from '../../lib/useDebouncedValue';
import { btnPrimary, btnSecondary, statusPillStyle, viewAllLinkStyle } from '../../lib/uiStyles';

/** How long typing must pause before the candidate search is sent. */
export const SEARCH_DEBOUNCE_MS = 250;

/**
 * Project settings, for the project's own Project Manager: for now only the Status Report POC — the one person who files
 * this project's status reports. Reached from the Project Dashboard (a row's "Settings" link, or the button beside the
 * project filter). The server decides who may open it: anyone who is not this project's PM gets 403, shown here as the
 * ordinary "not authorized" page, so the field is never rendered for them.
 */
export default function ProjectSettings() {
  const { id } = useParams();
  const projectId = /^\d+$/.test(id ?? '') ? Number(id) : undefined;
  const poc = useStatusReportPoc(projectId);

  if (projectId === undefined) return <NotAuthorized />;
  if (poc.isLoading) return <PageSkeleton />;
  if (poc.isError || !poc.data) {
    if (httpStatusOf(poc.error) === 403) return <NotAuthorized />;
    return (
      <Shell>
        <EmptyState
          title="Couldn't load the project settings"
          hint={extractError(poc.error)}
          action={<button type="button" className="nf-btn nf-btn--primary" style={btnPrimary} onClick={() => poc.refetch()}>Retry</button>}
        />
      </Shell>
    );
  }
  return <PocSettings projectId={projectId} state={poc.data} />;
}

function Shell({ children }: { children: React.ReactNode }) {
  return (
    <div>
      <Link to="/projects/status-report-poc" style={{ ...viewAllLinkStyle, display: 'inline-flex', alignItems: 'center', gap: 6, marginBottom: 14 }}>
        <ArrowLeft size={14} aria-hidden="true" /> Status Report POC
      </Link>
      {children}
    </div>
  );
}

function PageSkeleton() {
  return (
    <Shell>
      <div className="nf-skeleton" role="status" aria-label="Loading project settings" style={{ height: 88, borderRadius: 12, marginBottom: 16 }} />
      <div className="nf-skeleton" style={{ height: 200, borderRadius: 12 }} />
    </Shell>
  );
}

function PocSettings({ projectId, state }: { projectId: number; state: StatusReportPocDto }) {
  const { showToast } = useToast();
  const save = useSaveStatusReportPoc(projectId);

  const closed = isProjectClosed(state.projectStatus);
  const onHold = state.projectStatus === 'ON_HOLD';

  // What the PM picked this visit; null = nothing picked, the combobox shows the saved POC.
  const [picked, setPicked] = useState<ComboOption | null>(null);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [listOpen, setListOpen] = useState(false);
  const [text, setText] = useState('');
  const [confirmClear, setConfirmClear] = useState(false);
  const clearButton = useRef<HTMLButtonElement>(null);
  const searchText = useDebouncedValue(text.trim(), SEARCH_DEBOUNCE_MS);
  const candidates = usePocCandidates(projectId, searchText, listOpen && !closed);

  const saved: ComboOption | null = state.pocUserId != null
    ? { id: state.pocUserId, label: state.pocName ?? 'Unknown user' }
    : null;
  const shown = picked ?? saved;
  const dirty = picked !== null && picked.id !== state.pocUserId;

  const options: ComboOption[] = (candidates.data ?? []).map(c => ({ id: c.id, label: c.fullName }));
  // "loading" also covers the pause between a keystroke and the debounced request
  const searching = candidates.isFetching || text.trim() !== searchText;

  function onSave() {
    if (!picked || !dirty) return;
    setSaveError(null);
    save.mutate({ userId: picked.id, expectedVersion: state.version }, {
      onSuccess: () => {
        setPicked(null);
        showToast('success', 'Status report POC updated');
      },
      onError: (err) => {
        setPicked(null);
        setSaveError(currentPocFromConflict(err)
          ? 'Someone else changed the POC while you were choosing. The current one is shown below; pick again if you still want to change it.'
          : extractError(err));
      },
    });
  }

  /** Closes the confirm dialog and puts focus back on the Clear button (the dialog also restores it; this covers browsers that don't focus a button on click). */
  function closeClearDialog() {
    setConfirmClear(false);
    setTimeout(() => clearButton.current?.focus(), 0);
  }

  function onClear() {
    setSaveError(null);
    save.mutate({ userId: null, expectedVersion: state.version }, {
      onSuccess: () => {
        setPicked(null);
        setConfirmClear(false);
        showToast('success', 'Status report POC cleared');
        // the Clear button is gone now (nothing left to clear): keyboard focus goes to the field, which reads "Not set"
        setTimeout(() => document.getElementById('status-report-poc')?.focus(), 0);
      },
      onError: (err) => {
        setPicked(null);
        setConfirmClear(false);
        setSaveError(currentPocFromConflict(err)
          ? 'Someone else changed the POC while you were choosing. The current one is shown below; pick again if you still want to change it.'
          : extractError(err));
        setTimeout(() => clearButton.current?.focus(), 0);
      },
    });
  }

  return (
    <Shell>
      <PageHeader title={state.projectName} subtitle={`Project settings · ${state.projectCode}`} icon={Settings} />

      {onHold && (
        <div role="status" style={bannerStyle('var(--warn)')}>
          <PauseCircle size={16} aria-hidden="true" />
          Reporting is paused while this project is On Hold.
        </div>
      )}
      {closed && (
        <div role="status" style={bannerStyle('var(--info)')}>
          This project is closed. Its Status Report POC can no longer be changed.
        </div>
      )}

      <Card style={{ padding: 20, marginTop: 16, maxWidth: 640 }}>
        <CardTitle icon={UserCheck}>Status report POC</CardTitle>
        <p style={{ margin: '4px 0 16px', fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
          The one person who files this project's status reports. Only active people allocated to this project today can be chosen.
        </p>

        <div style={{ display: 'flex', alignItems: 'flex-end', gap: 10 }}>
        <div style={{ flex: 1, minWidth: 0 }}>
        <AsyncCombobox
          id="status-report-poc"
          label="Status report POC"
          value={shown}
          onSelect={option => { setPicked(option.id === state.pocUserId ? null : option); setSaveError(null); }}
          options={options}
          loading={searching}
          error={candidates.isError ? extractError(candidates.error) : null}
          emptyText="No active allocated users match"
          onQueryChange={setText}
          onOpenChange={setListOpen}
          disabled={closed}
          maxLength={MAX_POC_SEARCH_LENGTH}
          placeholder="Not set — search by name…"
        />
        </div>
        {state.pocUserId != null && !closed && (
          <button
            ref={clearButton}
            type="button"
            className="nf-btn nf-btn--secondary"
            style={btnSecondary}
            disabled={save.isPending}
            onClick={() => setConfirmClear(true)}
          >
            Clear POC
          </button>
        )}
        </div>

        {saveError && (
          <div role="alert" style={{ marginTop: 12, fontSize: 13, color: 'var(--risk)' }}>{saveError}</div>
        )}

        <div style={{ display: 'flex', gap: 10, marginTop: 18 }}>
          <button
            type="button"
            className="nf-btn nf-btn--primary"
            style={{ ...btnPrimary, opacity: dirty && !save.isPending && !closed ? 1 : 0.55 }}
            disabled={!dirty || save.isPending || closed}
            onClick={onSave}
          >
            {save.isPending ? 'Saving…' : 'Save'}
          </button>
          {dirty && (
            <button type="button" className="nf-btn nf-btn--secondary" style={btnSecondary} onClick={() => { setPicked(null); setSaveError(null); }}>
              Cancel
            </button>
          )}
        </div>
      </Card>

      <SprintPlanCard projectId={projectId} />

      <ConfirmModal
        open={confirmClear}
        onClose={() => { if (!save.isPending) closeClearDialog(); }}
        onConfirm={onClear}
        title="Clear the Status Report POC?"
        message={<p style={{ margin: 0 }}>No daily reports will be filed until a new POC is set.</p>}
        confirmLabel="Clear POC"
        isPending={save.isPending}
        initialFocus="cancel"
      />
    </Shell>
  );
}

function bannerStyle(color: string): React.CSSProperties {
  return {
    ...statusPillStyle(color),
    display: 'flex', alignItems: 'center', gap: 8, borderRadius: 9, padding: '10px 14px', marginTop: 14,
    fontSize: 13, maxWidth: 640, whiteSpace: 'normal',
  };
}
