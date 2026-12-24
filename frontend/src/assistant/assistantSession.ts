import type { Language } from './copy';
import type { Entry } from './assistantTypes';

// The chat lives in this tab only (sessionStorage), under the Keycloak subject. It is removed on sign-out, for another subject and by
// "New chat". A browser that refuses sessionStorage keeps the chat in memory: every access is in try/catch.
const PREFIX = 'assistant-chat:';
const MAX_ENTRIES = 40;
const MAX_CHARS = 100_000;

export interface Chat {
  language: Language;
  entries: Entry[];
  /** The last passenger messages, sent along as context. */
  history: string[];
}

/** Contact details, long numbers and password phrases are shown while the panel is open but never stored or sent again as context. */
export function looksSensitive(value: string): boolean {
  return /@|pass\s*word|passcode|\bpin\b|كلم[هة]\s*(?:ال)?(?:مرور|سر)|الرقم\s*السري|باسورد|(?:\p{Nd}[ ().-]*){9,}/iu.test(value);
}

export function loadChat(subject: string): Chat | null {
  try {
    const saved = JSON.parse(sessionStorage.getItem(PREFIX + subject) ?? 'null') as Chat | null;
    if (!saved || !Array.isArray(saved.entries) || !Array.isArray(saved.history)) return null;
    return { ...saved, entries: saved.entries.map((entry) => ({ ...entry, restored: true })) };
  } catch {
    return null;
  }
}

export function saveChat(subject: string, chat: Chat): void {
  try {
    const entries = chat.entries
      .filter((entry) => !(entry.type === 'user' && looksSensitive(String(entry.data.text ?? ''))))
      .slice(-MAX_ENTRIES)
      .map((entry) => {
        // The proposal id is the right to confirm: it stays in memory.
        const { proposalId: _capability, ...data } = entry.data;
        return { ...entry, data };
      });
    const value = JSON.stringify({ ...chat, entries });
    if (value.length <= MAX_CHARS) sessionStorage.setItem(PREFIX + subject, value);
    else sessionStorage.removeItem(PREFIX + subject);
  } catch {
    // Storage refused or full: the chat stays in memory.
  }
}

/** Removes every stored chat, except the one of `keep`. */
export function clearChats(keep?: string): void {
  try {
    for (const key of Object.keys(sessionStorage)) {
      if (key.startsWith(PREFIX) && key !== PREFIX + keep) sessionStorage.removeItem(key);
    }
  } catch {
    // Nothing was stored.
  }
}
