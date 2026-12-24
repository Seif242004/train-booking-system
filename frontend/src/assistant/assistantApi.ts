import { getFreshToken } from '../auth/keycloak';
import { config } from '../config';
import type { Data } from './assistantTypes';

/** A chat request that was refused before it started streaming (429 = too many messages). */
export class ChatRefused extends Error {
  constructor(readonly status: number) {
    super(`chat ${status}`);
  }
}

export async function assistantRequest(path: string, options: { body?: unknown; signal?: AbortSignal } = {}) {
  const token = await getFreshToken();
  return fetch(config.gatewayUrl + path, {
    method: options.body === undefined ? 'GET' : 'POST',
    headers: { Authorization: `Bearer ${token}`, ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }) },
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    signal: options.signal,
  });
}

/**
 * Sends one message and calls `receive` for every event as it arrives. EventSource cannot send the Authorization header, so the stream is
 * read from a normal fetch: events are separated by a blank line, and the unfinished rest stays in the buffer until its next chunk.
 */
export async function streamChat(message: string, history: string[], signal: AbortSignal, receive: (event: string, data: Data) => void) {
  const response = await assistantRequest('/assistant/chat', { body: { message, history }, signal });
  if (!response.ok || !response.body) throw new ChatRefused(response.status);
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  let finished = false;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += value;
    if (buffer.length > 262_144) throw new Error('stream limit');
    const blocks = buffer.split(/\r?\n\r?\n/);
    buffer = blocks.pop() ?? '';
    for (const block of blocks) {
      const name = block.match(/^event:\s*(.+)$/m)?.[1];
      const data = block.match(/^data:\s*(.+)$/m)?.[1];
      if (name === 'done') finished = true;
      if (name && data) receive(name, JSON.parse(data) as Data);
    }
  }
  // Without the final event the answer was cut off, and the passenger has to know.
  if (!finished) throw new Error('stream interrupted');
}
