import { useEffect, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { gatewayGet } from '../api';
import type { Booking } from '../bookingTypes';
import { formatRemaining, remainingMs, startCountdown } from '../countdown';
import { money } from '../format';
import { calendarFile, saveFile } from '../ics';
import { clock, dayOf } from '../time';
import { langOf, list, object, paymentPath, seatPath, text, ticketPath, type Data, type Entry } from './assistantTypes';
import type { Copy } from './copy';

// Prices, times and states are drawn from the server's typed events, never from the model's words. <bdi> keeps numbers, codes and times
// in their own order inside Arabic text.
const LOW_MS = 60_000;
/** A card can be confirmed for two minutes. Counted from its arrival, so a browser clock that is wrong does not matter. */
export const PROPOSAL_MS = 120_000;

/** Draws again every second while `running`, and returns the browser's time. */
function useNow(running: boolean): number {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (!running) return undefined;
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [running]);
  return now;
}

const amount = (value: unknown, currency: unknown) => (typeof value === 'number' ? money(value, text(currency) || 'EGP') : '');
const times = (from: unknown, to: unknown) => [clock(text(from)), clock(text(to))].filter(Boolean).join(' → ');
// The calendar day exactly as the API wrote it (like time.ts), with the names of the days and months in the panel's language.
function day(dateTime: unknown, c: Copy): string {
  if (!/^\d{4}-\d{2}-\d{2}/.test(text(dateTime))) return '';
  const format = new Intl.DateTimeFormat(c.locale, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
  return format.format(new Date(`${dayOf(text(dateTime))}T00:00:00Z`));
}

/** The 300-second rule and the time left by the server's clock. At zero the payment link goes away and the server's status is asked. */
function Hold({ data, received, c }: { data: Data; received: number; c: Copy }) {
  const bookingId = text(data.id || data.bookingId);
  const expires = text(data.expiresAt);
  const server = text(data.serverTime);
  const [ended, setEnded] = useState(false);
  const now = useNow(!ended);
  const left = expires && server ? remainingMs(startCountdown(expires, server, received), now) : null;
  const known = left !== null && Number.isFinite(left);
  const over = known && left <= 0;
  const [status, setStatus] = useState('');

  useEffect(() => {
    if (!over) return undefined;
    setEnded(true);
    if (!/^\d{1,12}$/.test(bookingId)) return undefined;
    // The clock only disables the link; the server decides (a payment may just have succeeded). It sweeps every second.
    const timer = window.setTimeout(() => {
      gatewayGet(`/bookings/${bookingId}`)
        .then((result) => result.status === 200 && setStatus(text(object(result.body).status)))
        .catch(() => {});
    }, 2000);
    return () => window.clearTimeout(timer);
  }, [over, bookingId]);

  const path = paymentPath(data.href) || paymentPath(`/bookings/${bookingId}/pay`);
  return (
    <div className="assistant-hold">
      <p>{c.hold}</p>
      {known && !over && (
        <p>
          {c.remaining}: <strong role="timer" aria-live="off"><bdi>{formatRemaining(left)}</bdi></strong>
        </p>
      )}
      {/* Said once when it changes, not every second. */}
      <p role="status" className={over ? undefined : 'sr-only'}>
        {over ? (c.status[status] ?? c.timeUp) : known && left < LOW_MS ? c.lastMinute : ''}
      </p>
      {known && !over && path && <Link className="assistant-link" to={path}>{c.pay}</Link>}
      {over && <Link className="assistant-link" to="/bookings">{c.bookings}</Link>}
    </div>
  );
}

function BookingCard({ booking, received, c }: { booking: Data; received: number; c: Copy }) {
  const trip = object(booking.trip);
  const from = object(trip.from).departureTime;
  const status = text(booking.status);
  const refund = c.refundStatus[text(booking.refundStatus)];
  return (
    <div className="assistant-card">
      <h3>{c.booking} <bdi>#{text(booking.id)}</bdi></h3>
      <p>{c.status[status] ?? status}</p>
      {refund && <p>{c.refund}: {refund}</p>}
      {Boolean(from) && <p><bdi>{day(from, c)} · {times(from, object(trip.to).arrivalTime)}</bdi></p>}
      {booking.amount !== undefined && <p><bdi>{amount(booking.amount, booking.currency)}</bdi></p>}
      {status === 'PENDING_PAYMENT' && <Hold data={booking} received={received} c={c} />}
    </div>
  );
}

function TripCard({ trip, c }: { trip: Data; c: Copy }) {
  const path = seatPath(trip.href);
  const left = object(object(trip.availability).seatsLeft);
  return (
    <div className="assistant-card">
      <h3><bdi>{times(trip.departureTime, trip.arrivalTime)}</bdi></h3>
      <p>{c.train} <bdi>{[text(trip.trainNumber), text(trip.trainName)].filter(Boolean).join(' · ')}</bdi></p>
      <p><bdi>{day(trip.departureTime, c)}</bdi></p>
      <ul>
        {list(trip.fares).map((fare) => (
          <li key={text(fare.class)}>
            {c.classes[text(fare.class)] ?? text(fare.class)}: <bdi>{amount(fare.amount, fare.currency)}</bdi>
            {left[text(fare.class)] !== undefined && <> · <bdi>{text(left[text(fare.class)])}</bdi> {c.seatsLeft}</>}
          </li>
        ))}
      </ul>
      {!trip.availability && <p>{c.unknownSeats}</p>}
      {path && <Link className="assistant-link" to={path}>{c.seats}</Link>}
    </div>
  );
}

/** One trip in detail: its class fares (trip details) or its coaches with the free seats (seat map). */
function JourneyCard({ data, received, c }: { data: Data; received: number; c: Copy }) {
  const journey = object(data.journey);
  const hold = object(data.myHold);
  const path = seatPath(data.href);
  const coaches = list(data.coaches);
  return (
    <div className="assistant-card">
      <h3><bdi>{times(journey.departureTime, journey.arrivalTime)}</bdi></h3>
      <p>{c.trip} <bdi>#{text(data.tripId)} · {day(journey.departureTime, c)}</bdi></p>
      <ul>
        {coaches.length === 0 && Object.entries(object(data.fares)).map(([name, fare]) => (
          <li key={name}>{c.classes[name] ?? name}: <bdi>{amount(fare, 'EGP')}</bdi></li>
        ))}
        {coaches.map((coach) => {
          const free = list(coach.seats).filter((seat) => seat.state === 'AVAILABLE').map((seat) => text(seat.seatNumber));
          const standing = object(coach.standing).remaining;
          return (
            <li key={text(coach.id)}>
              {c.coach} <bdi>{text(coach.code)}</bdi>, {c.classes[text(coach.class)] ?? text(coach.class)}.{' '}
              {free.length > 0 ? <>{c.free}: <bdi>{free.join(', ')}</bdi></> : c.noneFree}
              {typeof standing === 'number' && standing > 0 && <>. {c.standing}: <bdi>{standing}</bdi></>}
            </li>
          );
        })}
      </ul>
      {coaches.some((coach) => coach.truncated === true) && <p>{c.partial}</p>}
      {hold.status === 'PENDING_PAYMENT' && <Hold data={hold} received={received} c={c} />}
      {path && <Link className="assistant-link" to={path}>{c.seats}</Link>}
    </div>
  );
}

/** The seat's coach and number, read from a seat map already shown in this chat: a proposal carries only the ids. */
function seatName(entries: Entry[], seatId: unknown, c: Copy): string {
  for (const entry of entries) {
    if (entry.type !== 'seat_map') continue;
    for (const coach of list(entry.data.coaches)) {
      const seat = list(coach.seats).find((row) => row.id === seatId);
      if (seat) return `${text(seat.seatNumber)} · ${c.coach} ${text(coach.code)}`;
    }
  }
  return `#${text(seatId)}`;
}

interface CardProps {
  entry: Entry;
  entries: Entry[];
  c: Copy;
  act: (entry: Entry, confirm: boolean) => void;
}

/** Nothing is changed by the chat itself: this card is the only place where the passenger lets an action happen. */
function ProposalCard({ entry, entries, c, act }: CardProps) {
  const { data } = entry;
  const booking = object(data.booking);
  const terms = object(data.terms);
  const journey = object(terms.journey);
  const working = entry.state === 'working';
  const open = !entry.state && !entry.restored;
  const left = Math.max(0, entry.received + PROPOSAL_MS - useNow(open));
  const outcome = entry.restored && !entry.state ? 'history' : open && left === 0 ? 'proposal_expired' : entry.state;
  const from = journey.departureTime ?? object(object(booking.trip).from).departureTime;
  const to = journey.arrivalTime ?? object(object(booking.trip).to).arrivalTime;
  const title = `proposal-${entry.id}`;
  return (
    <div className="assistant-card assistant-proposal" role="group" aria-labelledby={title} tabIndex={-1} data-entry={entry.id}>
      <h3 id={title}>{c.proposal[text(data.action)] ?? text(data.summary)}</h3>
      <p>
        {data.bookingId ? c.booking : c.trip} <bdi>#{text(data.bookingId || data.tripId)}</bdi>
        {Boolean(from) && <> · <bdi>{day(from, c)}, {times(from, to)}</bdi></>}
      </p>
      {data.seatId !== undefined && (
        <p>{c.seat} <bdi>{seatName(entries, data.seatId, c)}</bdi>{Boolean(terms.class) && <> · {c.classes[text(terms.class)]}</>}</p>
      )}
      {data.qty !== undefined && (
        <p>{c.standing}: <bdi>{text(data.qty)}</bdi>{Boolean(terms.class) && <> · {c.classes[text(terms.class)]}</>}</p>
      )}
      {terms.total !== undefined && <p>{c.total}: <bdi>{amount(terms.total, terms.currency)}</bdi></p>}
      {data.fullRefund === true && <p>{c.fullRefund}: <bdi>{amount(booking.amount, booking.currency)}</bdi></p>}
      {data.recipient === 'on_file' && <p>{c.onFile}</p>}
      {data.holdSeconds === 300 && <p>{c.hold}</p>}
      {outcome && !working ? (
        <p role="status"><strong>{c.outcome[outcome] ?? c.outcome.failed}</strong></p>
      ) : (
        <>
          <p className="assistant-small">{c.cancelHint}</p>
          {/* Both buttons go dead with the first click: the server also accepts a card only once. */}
          <div className="assistant-actions">
            <button type="button" className="button button-primary button-compact" disabled={working} onClick={() => act(entry, true)}>{c.confirm}</button>
            <button type="button" className="button" disabled={working} onClick={() => act(entry, false)}>{c.cancel}</button>
          </div>
          <p className="assistant-small" role={working ? 'status' : undefined}>
            {working ? c.working : <>{c.confirmWithin} <bdi className="tabular">{formatRemaining(left)}</bdi></>}
          </p>
        </>
      )}
    </div>
  );
}

function CalendarCard({ bookingId, c }: { bookingId: number; c: Copy }) {
  const [failed, setFailed] = useState(false);
  const save = async () => {
    setFailed(false);
    const result = await gatewayGet(`/bookings/${bookingId}`).catch(() => null);
    const booking = result?.status === 200 ? (result.body as Booking) : null;
    const file = booking && calendarFile(booking);
    if (booking && file) saveFile(`train-${booking.reference}.ics`, 'text/calendar', file);
    else setFailed(true);
  };
  return (
    <div className="assistant-card">
      <button type="button" className="button" onClick={() => void save()}>{c.calendar}</button>
      {failed && <p role="status">{c.error}</p>}
    </div>
  );
}

function FareCard({ data, c }: { data: Data; c: Copy }) {
  const priced = typeof data.unitPrice === 'number';
  return (
    <div className="assistant-card">
      <h3>{c.classes[text(data.class)] ?? text(data.class)}</h3>
      {priced ? (
        <p>
          <bdi>{amount(data.unitPrice, data.currency)} × {text(data.quantity)}</bdi>. {c.total}: <strong><bdi>{amount(data.total, data.currency)}</bdi></strong>
        </p>
      ) : <p>{c.unknownPrice}</p>}
      {seatPath(data.href) && <Link className="assistant-link" to={seatPath(data.href)}>{c.seats}</Link>}
    </div>
  );
}

function Message({ children, body }: { children?: ReactNode; body: string }) {
  return <div className="assistant-message" dir="auto" lang={langOf(body)}>{body}{children}</div>;
}

/** Draws one block of the transcript. An event this version does not know is skipped. */
export function AssistantCard(props: CardProps) {
  const { entry, c } = props;
  const { data, received } = entry;
  switch (entry.type) {
    case 'user':
      return <div className="assistant-message is-user" dir="auto" lang={langOf(text(data.text))}>{text(data.text)}</div>;
    case 'text':
    case 'error':
      return (
        <Message body={text(data.text || data.message)}>
          {data.href === '/contact' && <Link className="assistant-link" to="/contact">{c.contact}</Link>}
          {data.searchHref === '/search' && <Link className="assistant-link" to="/search">{c.search}</Link>}
          {data.bookingsHref === '/bookings' && <Link className="assistant-link" to="/bookings">{c.bookings}</Link>}
        </Message>
      );
    case 'proposal':
      return <ProposalCard {...props} />;
    case 'payment':
      return (
        <div className="assistant-card">
          <h3>{c.booking} <bdi>#{text(data.bookingId)}</bdi></h3>
          <Hold data={data} received={received} c={c} />
        </div>
      );
    case 'stations':
      return (
        <div className="assistant-card">
          <ul>
            {list(data.stations).map((station) => (
              <li key={text(station.code)}><bdi>{text(station.name)}, {text(station.city)} ({text(station.code)})</bdi></li>
            ))}
          </ul>
        </div>
      );
    case 'trip':
      if (!Array.isArray(data.trips)) return <JourneyCard data={data} received={received} c={c} />;
      if (data.trips.length === 0) {
        return (
          <div className="assistant-card">
            <p>{c.noTrips}</p>
            {Boolean(day(data.nextAvailableDate, c)) && <p>{c.nextDate} <bdi>{day(data.nextAvailableDate, c)}</bdi></p>}
            <Link className="assistant-link" to="/search">{c.search}</Link>
          </div>
        );
      }
      return (
        <>
          {list(data.trips).map((trip) => <TripCard key={text(trip.tripId)} trip={trip} c={c} />)}
          {data.truncated === true && <p className="assistant-small">{c.partial} <Link to="/search">{c.search}</Link></p>}
        </>
      );
    case 'seat_map':
      return <JourneyCard data={data} received={received} c={c} />;
    case 'fare':
      return <FareCard data={data} c={c} />;
    case 'connection': {
      const legs = [object(data.first), object(data.second)];
      return (
        <div className="assistant-card">
          <h3>{c.transfer} <bdi>{text(data.transfer)}</bdi></h3>
          {legs.map((leg) => (
            <p key={text(leg.tripId)}>
              <bdi>{day(leg.departureTime, c)}, {times(leg.departureTime, leg.arrivalTime)}</bdi>{' '}
              {seatPath(leg.href) && <Link className="assistant-link" to={seatPath(leg.href)}>{c.seats}</Link>}
            </p>
          ))}
          <p className="assistant-small">{c.separate}</p>
        </div>
      );
    }
    case 'booking': {
      const bookings = Array.isArray(data.bookings) ? list(data.bookings) : [data];
      if (bookings.length === 0) return <div className="assistant-card"><p>{c.noBookings}</p></div>;
      return (
        <>
          {bookings.map((booking) => <BookingCard key={text(booking.id)} booking={booking} received={received} c={c} />)}
          {data.truncated === true && <p className="assistant-small">{c.partial} <Link to="/bookings">{c.bookings}</Link></p>}
        </>
      );
    }
    case 'ticket':
      return ticketPath(data.href) ? <div className="assistant-card"><Link className="assistant-link" to={ticketPath(data.href)}>{c.ticket}</Link></div> : null;
    case 'calendar':
      return Number.isSafeInteger(data.bookingId) ? <CalendarCard bookingId={data.bookingId as number} c={c} /> : null;
    case 'navigation':
      return data.href === '/bookings' ? <div className="assistant-card"><Link className="assistant-link" to="/bookings">{c.bookings}</Link></div> : null;
    default:
      return null;
  }
}
