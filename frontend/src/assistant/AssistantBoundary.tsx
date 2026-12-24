import { Component, type ReactNode } from 'react';

/** Keeps a crash inside the assistant: the page around it goes on working and only this short message is shown. */
export class AssistantBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return <p role="status" className="assistant-unavailable">Assistant unavailable right now.</p>;
  }
}
