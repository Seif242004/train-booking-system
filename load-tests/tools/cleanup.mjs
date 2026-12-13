// Removes everything prepare.mjs and the simulations created, then counts what is left (all counts must be 0).
//
//   node tools/cleanup.mjs
//
// Order matters:
//   1. LOAD bookings (holds ended by the simulations are ABANDONED rows) are deleted from the service schemas, children before parents, the same way
//      scripts/demo-data.mjs does it; `reset-test-data` would otherwise refuse the fixture trip because it carries bookings of other users.
//   2. `node scripts/demo-data.mjs reset-test-data` (the project's own command; it is only run, never changed) removes the fixture trip, train,
//      route, stations and the dev.user booking on it.
//   3. The LOAD users are deleted from Keycloak (admin API; the realm settings are not touched).
//   4. The state files in .local/gatling/run/ are deleted and the leftovers are counted.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { FIXTURE_FILE, ROOT, STATE_DIR, kcDeleteUser, kcFindLoadUsers, log, num, requireLocalDevStack, rows, sql } from './lib.mjs';

requireLocalDevStack();
const fixture = existsSync(FIXTURE_FILE) ? JSON.parse(readFileSync(FIXTURE_FILE, 'utf8')) : null;
const NL = String.fromCharCode(10);
const chunks = (ids, size = 300) => Array.from({ length: Math.ceil(ids.length / size) }, (_, i) => ids.slice(i * size, i * size + size));
const del = (table, column, ids) => chunks(ids).map((c) => `DELETE FROM ${table} WHERE ${column} IN (${c.join(`,${NL}`)});`).join(NL);
const LOAD_EMAIL = "user_email like 'load-%@example.invalid'";

// 1. LOAD bookings
const bookingRows = rows('booking_seat', `select id||'|'||reference from booking where ${LOAD_EMAIL}`).map((l) => l.split('|'));
const ids = bookingRows.map((r) => Number(r[0]));
const refs = bookingRows.map((r) => r[1]);
log(`LOAD bookings found: ${ids.length}`);
if (ids.length) {
  // Payment, Ticket and Notification hold the booking id as a plain value (a LOAD hold never reaches them, so these normally delete 0 rows).
  sql('payment', [del('refund', 'booking_id', ids), del('payment', 'booking_id', ids), del('outbox', 'booking_id', ids), 'commit;'].join(NL));
  sql('ticket', [del('ticket', 'booking_id', ids), 'commit;'].join(NL));
  sql('notification', [...chunks(refs).map((c) => `DELETE FROM email WHERE booking_ref IN (${c.map((r) => `'${r}'`).join(',')});`), 'commit;'].join(NL));
  // Booking & Seat in one transaction: children before parents, no constraint is disabled. Standing places a hold used are given back first.
  const restore = chunks(ids).map((c) => `UPDATE standing_usage u SET used = used - NVL((SELECT SUM(h.qty) FROM standing_hold h WHERE h.booking_id IN (${c.join(`,${NL}`)}) `
    + 'AND h.trip_id = u.trip_id AND h.coach_id = u.coach_id AND u.segment_index BETWEEN h.from_segment AND h.to_segment '
    + "AND EXISTS (SELECT 1 FROM booking b WHERE b.id = h.booking_id AND b.status IN ('CONFIRMED', 'PENDING_PAYMENT'))), 0);");
  sql('booking_seat', [...restore, del('seat_reservation', 'booking_id', ids), del('standing_hold', 'booking_id', ids), del('booking_item', 'booking_id', ids),
    del('outbox', 'booking_id', ids), del('booking', 'id', ids), 'commit;'].join(NL));
}

// 2. the fixture trip and the dev.user booking on it, with the project's own command
const reset = spawnSync(process.execPath, [`${ROOT}/scripts/demo-data.mjs`, 'reset-test-data'], { encoding: 'utf8' });
log((reset.stdout ?? '').split(/\r?\n/).filter((l) => /^\s+\S.*: \d+$|removed|Stopping|kept|Refusing/i.test(l)).join('\n'));
if (reset.status !== 0) throw new Error(`reset-test-data failed: ${(reset.stderr || reset.stdout).slice(0, 400)}`);

// 3. the LOAD users
const users = await kcFindLoadUsers();
for (const u of users) await kcDeleteUser(u.id);
log(`LOAD users deleted from Keycloak: ${users.length}`);

// 4. state files and the final counts
rmSync(`${STATE_DIR}/tokens.csv`, { force: true });
rmSync(`${STATE_DIR}/fixture.json`, { force: true });
rmSync(`${STATE_DIR}/fixture.properties`, { force: true });
const left = {
  'LOAD users in Keycloak': (await kcFindLoadUsers()).length,
  'LOAD bookings in Oracle': num('booking_seat', `select count(*) from booking where ${LOAD_EMAIL}`),
  'fixture trips in Train & Schedule (trains SM<hex>)': num('train_schedule', "select count(*) from trip t join train r on r.id = t.train_id where regexp_like(r.train_number, '^SM[0-9A-F]{6}$')"),
  'fixture routes / stations in Train & Schedule': num('train_schedule', "select (select count(*) from route where regexp_like(name, '^Smoke [0-9A-F]{6}$')) + (select count(*) from station where regexp_like(code, '^S[0-9A-F]{6}[ABC]$')) from dual"),
  'fixture trip copies in Booking & Seat': fixture ? num('booking_seat', `select count(*) from trip where id = ${Number(fixture.tripId)}`) : 'n/a (no fixture file)',
};
for (const [k, v] of Object.entries(left)) log(`left: ${k}: ${v}`);
const bad = Object.values(left).some((v) => typeof v === 'number' && v !== 0);
log(bad ? 'NOT CLEAN: see the counts above' : 'CLEAN: all counts are 0');
process.exitCode = bad ? 1 : 0;
