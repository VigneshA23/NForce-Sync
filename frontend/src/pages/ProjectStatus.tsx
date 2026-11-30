import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';

type Launch = { configured: false } | { configured: true; url: string; reachable?: boolean };
/** The one way left into the legacy Project Status app: the Project Workspace ("workspace"). Filing and review are native now. The server decides who may use it. */
type ModuleKey = 'workspace';
type Failure = 'forbidden' | 'error';

/** In-app card (instead of the browser's error page) for the cases where Project Status cannot be shown. */
function Unavailable({ title, message, onRetry }: { title: string; message: string; onRetry?: () => void }) {
  return (
    <div
      role="alert"
      style={{
        maxWidth: 460, margin: '72px auto 0', padding: '28px 32px', textAlign: 'center',
        background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12,
        fontFamily: "'Inter', sans-serif", color: 'var(--txt)',
      }}
    >
      <div style={{ fontSize: 16, fontWeight: 600, marginBottom: 8 }}>{title}</div>
      <p style={{ margin: 0, fontSize: 13, lineHeight: 1.55, color: 'var(--txt-dim)' }}>{message}</p>
      {onRetry && (
        <button
          type="button"
          onClick={onRetry}
          style={{
            marginTop: 18, padding: '8px 18px', fontFamily: 'inherit', fontSize: 13, fontWeight: 600,
            color: 'var(--txt)', background: 'var(--brand)', border: '1px solid var(--brand)', borderRadius: 8, cursor: 'pointer',
          }}
        >
          Retry
        </button>
      )}
    </div>
  );
}

/**
 * One part of NForce One's project status reporting, shown inside Sync's own page area (no bar, no frame border). The backend
 * hands back a short-lived, single-use sign-in address, so the person is already signed in when it loads; it is fetched fresh
 * each time this page opens (and on Retry). Whether this person may open it is decided on the server (a 403 shows its own card).
 */
function StatusModule({ module, title }: { module: ModuleKey; title: string }) {
  const [launch, setLaunch] = useState<Launch | null>(null);
  const [failed, setFailed] = useState<Failure | null>(null);
  const [attempt, setAttempt] = useState(0);
  const retry = useCallback(() => setAttempt((n) => n + 1), []);

  useEffect(() => {
    let live = true;
    setLaunch(null);
    setFailed(null);
    api.get<Launch>('/integration/status-app/launch', { params: { module } })
      .then((r) => { if (live) setLaunch(r.data); })
      .catch((e: unknown) => {
        const status = (e as { response?: { status?: number } } | null)?.response?.status;
        if (live) setFailed(status === 403 ? 'forbidden' : 'error');
      });
    return () => { live = false; };
  }, [module, attempt]);

  const note: React.CSSProperties = { color: '#9BA1AC' };
  if (failed === 'forbidden') {
    return <Unavailable title={`${title} is not available to you`} message="Your account is not set up to use this part of Project Status. If you think it should be, please contact an administrator." />;
  }
  if (failed) {
    return <Unavailable title={`${title} could not be opened`} message="Something went wrong while contacting the server. Please try again." onRetry={retry} />;
  }
  if (!launch) return <div style={note}>Opening {title}…</div>;
  if (!launch.configured) {
    return (
      <Unavailable
        title={`${title} is not connected`}
        message="This part is not connected yet. An administrator needs to set STATUS_APP_URL and STATUS_APP_SSO_SECRET and restart the backend."
      />
    );
  }
  if (launch.reachable === false) {
    return (
      <Unavailable
        title={`${title} service is unavailable`}
        message="The Project Status service is not responding right now. Please try again in a moment, or contact an administrator if this continues."
        onRetry={retry}
      />
    );
  }
  // The page area has 28px padding and a 56px top bar: cancel the padding and fill what is left, edge to edge.
  return (
    <iframe
      title={title}
      src={launch.url}
      style={{ display: 'block', border: 0, width: 'calc(100% + 56px)', height: 'calc(100vh - 56px)', margin: -28 }}
    />
  );
}

/** "Project Workspace": the checkpoint's third part (Employee and Super Admin), independent of the Status Report POC rule. */
export const ProjectWorkspacePage = () => <StatusModule module="workspace" title="Project Workspace" />;
