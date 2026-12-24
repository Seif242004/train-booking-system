import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { useAuth } from '../auth/AuthContext';
import { assistantRequest } from './assistantApi';
import { AssistantBoundary } from './AssistantBoundary';
import { clearChats } from './assistantSession';
import './assistant.css';

const Panel = lazy(() => import('./AssistantPanel'));

/**
 * The floating button. It asks once per sign-in whether the assistant can answer (that check costs no model call) and shows a short
 * message when it cannot. The panel is downloaded on the first click and then only hidden, so closing it does not lose the chat.
 */
export default function AssistantLauncher() {
  const { user, sessionEnded } = useAuth();
  const subject = user?.sub ?? '';
  const [available, setAvailable] = useState<boolean | null>(null); // null = not known yet: nothing is shown
  const [open, setOpen] = useState(false);
  const [used, setUsed] = useState(false);
  const launcher = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    clearChats(subject);
    setOpen(false);
    setUsed(false);
    setAvailable(null);
    if (!subject || sessionEnded) return undefined;
    const controller = new AbortController();
    assistantRequest('/assistant/status', { signal: controller.signal })
      .then(async (response) => setAvailable(response.ok && (await response.json()).available === true))
      .catch(() => {
        if (!controller.signal.aborted) setAvailable(false);
      });
    return () => controller.abort();
  }, [subject, sessionEnded]);

  if (!subject || sessionEnded || available === null) return null;
  if (!available) return <p role="status" className="assistant-unavailable">Assistant unavailable right now.</p>;

  const close = () => {
    setOpen(false);
    launcher.current?.focus();
  };
  return (
    <div className="assistant">
      {used && (
        <AssistantBoundary>
          <Suspense fallback={<p role="status" className="assistant-unavailable">Loading…</p>}>
            <Panel key={subject} subject={subject} open={open} onClose={close} />
          </Suspense>
        </AssistantBoundary>
      )}
      <button
        ref={launcher}
        type="button"
        className="assistant-launch"
        aria-expanded={open}
        onClick={() => {
          setUsed(true);
          setOpen((value) => !value);
        }}
      >
        <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round">
          <path d="M4 5h16v11H10l-5 4v-4H4z" />
        </svg>
        <span className="assistant-launch-label">AI assistant</span>
      </button>
    </div>
  );
}
