import { useEffect, useRef, useState, type FormEvent, type MouseEvent } from 'react';
import { AssistantCard, PROPOSAL_MS } from './AssistantCards';
import { assistantRequest, ChatRefused, streamChat } from './assistantApi';
import { loadChat, looksSensitive, saveChat } from './assistantSession';
import { newId, object, text, type Data, type Entry } from './assistantTypes';
import { copy, type Language } from './copy';

interface Props {
  subject: string;
  open: boolean;
  onClose: () => void;
}

const HISTORY = 6; // the server accepts at most six earlier messages
const PHONE = '(max-width: 640px)';

/**
 * The chat. It only shows what the server sends and passes on the passenger's clicks: links are ordinary links that nothing follows by
 * itself, and an action happens only through the Confirm button of a card. Closing the panel hides it; the chat stays.
 */
export default function AssistantPanel({ subject, open, onClose }: Props) {
  // The key in the launcher makes a new panel per subject, so the stored chat is read once.
  const [saved] = useState(() => loadChat(subject));
  const [language, setLanguage] = useState<Language>(saved?.language ?? (navigator.language.startsWith('ar') ? 'ar' : 'en'));
  const [entries, setEntries] = useState<Entry[]>(saved?.entries ?? []);
  const [history, setHistory] = useState<string[]>(saved?.history ?? []);
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const [spoken, setSpoken] = useState('');
  const panel = useRef<HTMLElement>(null);
  const log = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const running = useRef<AbortController | null>(null);
  const c = copy[language];

  useEffect(() => saveChat(subject, { language, entries, history }), [subject, language, entries, history]);
  // Leaving (sign-out, another subject) stops the answer that is still streaming.
  useEffect(() => () => running.current?.abort(), []);
  useEffect(() => {
    if (open) input.current?.focus();
  }, [open]);

  // On a phone the sheet follows the visible part of the screen, so the keyboard does not cover the message box.
  useEffect(() => {
    const view = window.visualViewport;
    if (!open || !view) return undefined;
    const fit = () => {
      panel.current?.style.setProperty('--assistant-view', `${view.height}px`);
      panel.current?.style.setProperty('--assistant-keyboard', `${Math.max(0, window.innerHeight - view.height - view.offsetTop)}px`);
    };
    fit();
    view.addEventListener('resize', fit);
    view.addEventListener('scroll', fit);
    return () => {
      view.removeEventListener('resize', fit);
      view.removeEventListener('scroll', fit);
    };
  }, [open]);

  const last = entries.at(-1);
  useEffect(() => {
    if (log.current) log.current.scrollTop = log.current.scrollHeight;
    // A new confirmation card takes the focus (the card, not its button, so a stray Enter confirms nothing), unless the passenger is typing.
    if (last?.type === 'proposal' && !last.state && !last.restored && document.activeElement === input.current && !input.current?.value) {
      log.current?.querySelector<HTMLElement>(`[data-entry="${last.id}"]`)?.focus();
    }
  }, [last, busy, open]);

  const add = (type: string, data: Data) => setEntries((old) => [...old, { id: newId(), type, data, received: Date.now() }]);
  const settle = (id: string, state: string) => setEntries((old) => old.map((entry) => (entry.id === id ? { ...entry, state } : entry)));

  const startNewChat = () => {
    running.current?.abort();
    running.current = null;
    // Cards still waiting are given back to the server. They expire by themselves if this fails.
    for (const { type, state, received, data } of entries) {
      if (type === 'proposal' && !state && typeof data.proposalId === 'string' && Date.now() < received + PROPOSAL_MS) {
        void assistantRequest('/assistant/proposals/dismiss', { body: { proposalId: data.proposalId } }).catch(() => {});
      }
    }
    setEntries([]);
    setHistory([]);
    setMessage('');
    setSpoken('');
    setBusy(false);
    input.current?.focus();
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const value = message.trim();
    if (!value || busy) return;
    const controller = new AbortController();
    running.current = controller;
    setMessage('');
    setSpoken('');
    setBusy(true);
    add('user', { text: value });
    let answer = '';
    try {
      await streamChat(value, history, controller.signal, (type, data) => {
        if (controller.signal.aborted || type === 'status' || type === 'done') return;
        answer = text(data.text || data.message) || answer;
        add(type, data);
      });
      if (!looksSensitive(value)) setHistory((old) => [...old, value].slice(-HISTORY));
      setSpoken(answer || c.answered);
    } catch (error) {
      if (controller.signal.aborted) return;
      const problem = !(error instanceof ChatRefused) ? c.interrupted : error.status === 429 ? c.tooMany : error.status >= 500 ? c.unavailable : c.error;
      add('error', { message: problem });
      setSpoken(problem);
    } finally {
      // "New chat" may already have started another request.
      if (running.current === controller) {
        running.current = null;
        setBusy(false);
      }
    }
  };

  const act = async (entry: Entry, confirm: boolean) => {
    settle(entry.id, 'working');
    // The clicked button is about to be disabled, which would drop the focus.
    log.current?.querySelector<HTMLElement>(`[data-entry="${entry.id}"]`)?.focus();
    try {
      const response = await assistantRequest(`/assistant/proposals/${confirm ? 'confirm' : 'dismiss'}`, { body: { proposalId: entry.data.proposalId } });
      const result = (await response.json()) as Data;
      settle(entry.id, response.ok ? text(result.outcome) : text(object(result.error).code) || 'failed');
      if (response.ok && result.booking) add('booking', object(result.booking));
    } catch {
      // The request may have arrived although its answer did not, so it is never sent again.
      settle(entry.id, confirm ? 'unknown' : 'dismissed');
    }
  };

  // On a phone the sheet covers the page, so following a link closes it.
  const followLink = (event: MouseEvent) => {
    if ((event.target as Element).closest('a') && window.matchMedia(PHONE).matches) onClose();
  };

  return (
    <section
      ref={panel}
      className="assistant-panel"
      role="dialog"
      aria-label={c.title}
      lang={language}
      dir={language === 'ar' ? 'rtl' : 'ltr'}
      hidden={!open}
      onClick={followLink}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.stopPropagation();
          onClose();
        }
      }}
    >
      <header className="assistant-header on-dark">
        <h2>{c.title}</h2>
        <button type="button" lang={language === 'ar' ? 'en' : 'ar'} onClick={() => setLanguage(language === 'ar' ? 'en' : 'ar')}>{c.language}</button>
        <button type="button" onClick={startNewChat}>{c.fresh}</button>
        <button type="button" className="assistant-close" aria-label={c.close} onClick={onClose}><span aria-hidden="true">×</span></button>
      </header>
      <div className="assistant-note">
        <p>{c.caution}</p>
        <p>{c.note}</p>
      </div>
      <div ref={log} className="assistant-log" role="region" aria-label={c.title} tabIndex={0}>
        {entries.length === 0 && <p className="assistant-small">{c.welcome}</p>}
        {entries.map((entry) => <AssistantCard key={entry.id} entry={entry} entries={entries} c={c} act={(card, confirm) => void act(card, confirm)} />)}
        {busy && <p role="status" className="assistant-small">{c.thinking}</p>}
      </div>
      {/* The finished answer is announced once; the countdowns in the cards are not. */}
      <p role="status" className="sr-only">{spoken}</p>
      <form className="assistant-form" onSubmit={(event) => void submit(event)}>
        <input
          ref={input}
          aria-label={c.message}
          placeholder={c.placeholder}
          value={message}
          maxLength={2000}
          autoComplete="off"
          dir={message ? 'auto' : undefined}
          onChange={(event) => setMessage(event.target.value)}
        />
        <button type="submit" className="button button-primary button-compact" disabled={busy || !message.trim()}>{c.send}</button>
      </form>
    </section>
  );
}
