// Prepares everything a load run needs, through the public surface (the Gateway) like the smoke test does:
//   1. a fixture trip: 3 stations, a train SM<tag> with one SECOND coach (24 seats, 10 standing places), a route "Smoke <tag>" with fares,
//      and a trip 4 days ahead (the names match what `scripts/demo-data.mjs reset-test-data` removes);
//   2. one CONFIRMED booking of dev.admin with a ticket (issued as a complimentary booking by the admin, no Stripe) for the booking and ticket routes;
//   3. 50 temporary Keycloak users LOAD-1..LOAD-50 (created through the Keycloak admin API; the realm itself is not changed);
//   4. the token feeder file (tokens.mjs).
// It writes .local/gatling/run/fixture.json (for the tools) and fixture.properties (for Gatling). Undo everything with tools/cleanup.mjs.
//
//   node tools/prepare.mjs
import { randomBytes } from 'node:crypto';
import { existsSync, writeFileSync } from 'node:fs';
import { BASE_URL, FIXTURE_FILE, LOAD_USERS, STATE_DIR, call, env, kcCreateUser, kcFindLoadUsers, log, login, num, requireLocalDevStack, sleep } from './lib.mjs';
import { writeTokens } from './tokens.mjs';

requireLocalDevStack();
// Never touch anything this tool did not create: refuse if a previous run was not cleaned up.
if (existsSync(FIXTURE_FILE)) throw new Error('A fixture already exists (.local/gatling/run/fixture.json). Run tools/cleanup.mjs first.');
if ((await kcFindLoadUsers()).length > 0) throw new Error('LOAD- users already exist in Keycloak. Run tools/cleanup.mjs first.');
if (num('booking_seat', "select count(*) from booking where user_email like 'load-%@example.invalid'") > 0) throw new Error('LOAD bookings already exist. Run tools/cleanup.mjs first.');
if ((await fetch(`${BASE_URL}/health`).then((r) => r.status).catch(() => 0)) !== 200) throw new Error('The Gateway does not answer /health: is the stack running?');

const admin = await login('dev.admin@example.com', env.KEYCLOAK_DEV_ADMIN_PASSWORD);
const must = (label, r, ok = [200, 201, 204]) => { if (!ok.includes(r.status)) throw new Error(`${label} failed: HTTP ${r.status} ${JSON.stringify(r.body)?.slice(0, 200)}`); return r.body; };

// ---- 1. the fixture trip ----------------------------------------------------------------------------------------------------------
const tag = randomBytes(3).toString('hex').toUpperCase();
const day = new Date(Date.now() + 4 * 86400000).toISOString().slice(0, 10);
const stations = [];
for (const [code, name] of [['A', 'Alpha'], ['B', 'Beta'], ['C', 'Gamma']]) {
  stations.push(must(`station ${code}`, await call('POST', '/admin/stations', admin, { code: `S${tag}${code}`, name: `${name} ${tag}`, city: name })));
}
const train = must('train', await call('POST', '/admin/trains', admin, { number: `SM${tag}`, name: 'Load Express', type: 'Express', status: 'ACTIVE' }));
const coach = must('coach', await call('POST', `/admin/trains/${train.id}/coaches`, admin, { code: 'A1', class: 'SECOND', position: 1, standingCapacity: 10 }));
// 24 seats (6 rows of 4): 1A..6D. The race uses 1A, 1B, 1C; the journey uses 20 different seats; the paid booking takes the last one.
const seatList = Array.from({ length: 24 }, (_, i) => ({ seatNumber: `${1 + Math.floor(i / 4)}${'ABCD'[i % 4]}`, row: 1 + Math.floor(i / 4), column: 'ABCD'[i % 4] }));
const seats = must('seats', await call('POST', `/admin/coaches/${coach.id}/seats`, admin, seatList));
const seatId = Object.fromEntries(seats.map((s) => [s.seatNumber, s.id]));
const route = must('route', await call('POST', '/admin/routes', admin, { name: `Smoke ${tag}`, stops: stations.map((s) => s.id) }));
must('fares', await call('PUT', `/admin/routes/${route.id}/fares`, admin, [{ segmentIndex: 0, class: 'SECOND', amount: 100 }, { segmentIndex: 1, class: 'SECOND', amount: 130 }]));
const trip = must('trip', await call('POST', '/admin/trips', admin, { trainId: train.id, routeId: route.id, departureDate: day,
  stops: [{ arrivalTime: null, departureTime: '08:00' }, { arrivalTime: '09:00', departureTime: '09:05' }, { arrivalTime: '10:30', departureTime: null }] }));
log(`fixture trip ${trip.id} (train SM${tag}, ${seats.length} seats, 10 standing) on ${day}`);

// Written at once, so a failure further down can still be cleaned up by cleanup.mjs.
const fixture = { tag, day, tripId: trip.id, trainId: train.id, coachId: coach.id, routeId: route.id, stationId: stations[0].id, fromCode: stations[0].code, toCode: stations[2].code,
  seatIds: seatList.map((s) => seatId[s.seatNumber]), paidSeatNumber: '6D', bookingId: null };
const writeFixture = () => {
  writeFileSync(FIXTURE_FILE, JSON.stringify(fixture, null, 2));
  // The same values for Gatling (java.util.Properties format).
  writeFileSync(`${STATE_DIR}/fixture.properties`, [...Object.entries(fixture).map(([k, v]) => `${k}=${Array.isArray(v) ? v.join(',') : v ?? ''}`),
    `adminSearchEmail=dev.admin@example.com`].join('\n') + '\n');
};
writeFixture();

// ---- 2. one CONFIRMED booking of dev.user, with its ticket ------------------------------------------------------------------------------
// The admin holds the seat (the normal pick) and issues it as a COMPLIMENTARY booking through the real admin endpoint, exactly like
// scripts/demo-data.mjs does (the endpoint only accepts the admin's own hold). No Stripe call is made: the webhook path is not needed for the read routes, and the ticket PDF is still made by the
// real asynchronous Ticket flow. The booking is therefore owned by dev.admin (an ADMIN is also a USER), so the passenger routes GET /bookings/:id and its ticket are called with the admin's token.
const hold = must('pick', await call('POST', '/bookings/pick', admin, { tripId: trip.id, fromStop: 0, toStop: 2, seatId: seatId[fixture.paidSeatNumber] }));
must('issue', await call('POST', `/admin/bookings/${hold.id}/issue`, admin, { method: 'COMPLIMENTARY', reason: 'load test fixture', passenger: { mode: 'WALK_IN', name: 'Load Fixture' } }));
fixture.bookingId = hold.id;
writeFixture();
let ticket = false;
for (let i = 0; i < 90 && !ticket; i++) { ticket = (await fetch(`${BASE_URL}/bookings/${hold.id}/ticket`, { headers: { authorization: `Bearer ${admin}` } })).status === 200; if (!ticket) await sleep(700); }
if (!ticket) throw new Error(`booking ${hold.id} has no ticket PDF`);
log(`booking ${hold.id} CONFIRMED with a ticket`);

// ---- 3. the temporary users and 4. the tokens -------------------------------------------------------------------------------------------
for (let n = 1; n <= LOAD_USERS; n++) {
  const r = await kcCreateUser(n, env.KEYCLOAK_DEV_USER_PASSWORD);
  if (r.status !== 201) throw new Error(`could not create LOAD-${n}: HTTP ${r.status}`);
}
log(`${LOAD_USERS} LOAD users created`);
await writeTokens();
log('ready: fixture.json, fixture.properties and tokens.csv are in .local/gatling/run/');
