import { lazy, Suspense, useEffect } from 'react';
import { useAuth } from '../auth/AuthContext';
import { AssistantBoundary } from './AssistantBoundary';
import { clearChats } from './assistantSession';

const AssistantLauncher = lazy(() => import('./AssistantLauncher'));

/**
 * The only thing the page shell knows about the assistant. A signed-out visitor downloads nothing and sends nothing; coming back
 * signed out (Keycloak returns to the home page) clears the chat of this tab.
 */
export function AssistantMount() {
  const { status, authenticated } = useAuth();
  useEffect(() => {
    if (status === 'ready' && !authenticated) clearChats();
  }, [status, authenticated]);
  if (!authenticated) return null;
  return (
    <AssistantBoundary>
      <Suspense fallback={null}>
        <AssistantLauncher />
      </Suspense>
    </AssistantBoundary>
  );
}
