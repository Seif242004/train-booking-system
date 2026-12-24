// The assistant's events arrive as JSON over SSE. They are read defensively: a missing or odd field shows less, it never crashes the page.
export type Data = Record<string, unknown>;

/** One block of the transcript: what the passenger typed, a text answer, or a typed card. */
export interface Entry {
  id: string;
  /** `user`, or the name of the server's event (text, error, trip, seat_map, booking, proposal, payment ...). */
  type: string;
  data: Data;
  /** The browser's clock when the block arrived: the base of every countdown in it. */
  received: number;
  /** Proposals only: undefined while the passenger can still decide, then the outcome. */
  state?: string;
  /** Restored from an earlier page load: shown as history, so it offers no action. */
  restored?: boolean;
}

export const newId = () => crypto.randomUUID();
export const object = (value: unknown): Data => (value && typeof value === 'object' && !Array.isArray(value) ? (value as Data) : {});
export const text = (value: unknown): string => (typeof value === 'string' || typeof value === 'number' ? String(value) : '');
export const list = (value: unknown): Data[] => (Array.isArray(value) ? value.map(object) : []);

// Links are drawn only when the address has exactly the expected shape, so an answer can never send the passenger anywhere else.
const TICKET = /^\/bookings\/\d{1,12}\/ticket$/;
const PAYMENT = /^\/bookings\/\d{1,12}\/pay$/;
const SEATS = /^\/trips\/\d{1,12}\/seats\?from=\d+&to=\d+$/;
const safe = (value: unknown, pattern: RegExp) => (pattern.test(text(value)) ? text(value) : '');
export const ticketPath = (value: unknown) => safe(value, TICKET);
export const paymentPath = (value: unknown) => safe(value, PAYMENT);
export const seatPath = (value: unknown) => safe(value, SEATS);

/** The language of a piece of text, for `lang` (screen readers pick the voice from it). */
export const langOf = (value: string) => (/[\u0600-\u06ff]/.test(value) ? 'ar' : 'en');
