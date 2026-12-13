// Shared helpers of the load-test tools (prepare, tokens, cleanup, run). Node built-ins only; nothing here is a dependency of the
// application. The tools are DEV-ONLY: every entry point calls requireLocalDevStack() first, which refuses anything but localhost.
//
// Logins use the same method as scripts/smoke-test.mjs: the real authorization code flow with PKCE against the public client `web-app`,
// without a browser. The realm is NOT changed (direct access grants stay off). Passwords come from the repository's .env and are never printed.
import { createHash, randomBytes } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
// Everything the tools write (tokens, fixture ids, reports) goes to .local/ of the repository, which is git-ignored.
export const STATE_DIR = process.env.LOAD_STATE_DIR ?? resolve(ROOT, '.local', 'gatling', 'run');
export const REPORT_DIR = resolve(ROOT, '.local', 'gatling', 'reports');
export const TOKEN_FILE = resolve(STATE_DIR, 'tokens.csv');
export const FIXTURE_FILE = resolve(STATE_DIR, 'fixture.json');
mkdirSync(STATE_DIR, { recursive: true });

// .env parser: KEY=VALUE lines, split at the first "=". Values stay in memory.
const dotEnv = existsSync(`${ROOT}/.env`) ? readFileSync(`${ROOT}/.env`, 'utf8') : '';
export const env = { ...Object.fromEntries(dotEnv.split(/\r?\n/).filter((l) => /^[A-Z_0-9]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)])), ...process.env };

export const BASE_URL = process.env.BASE_URL ?? 'http://localhost:8080';
export const KC = process.env.KEYCLOAK_URL ?? 'http://localhost:8180';
const ORACLE_CONTAINER = process.env.ORACLE_CONTAINER ?? 'tbs-oracle';
export const LOAD_USERS = 50;
export const loadName = (n) => `LOAD-${n}`;
export const loadEmail = (n) => `load-${n}@example.invalid`;

/** Dev-only guard: the Gateway and Keycloak must be on this machine, and Stripe (if configured) must be in test mode. */
export function requireLocalDevStack() {
  for (const [name, url] of [['BASE_URL', BASE_URL], ['KEYCLOAK_URL', KC]]) {
    if (!['localhost', '127.0.0.1'].includes(new URL(url).hostname)) throw new Error(`Refusing to run: ${name} must be localhost, got ${new URL(url).hostname}`);
  }
  if (env.STRIPE_SECRET_KEY && !env.STRIPE_SECRET_KEY.startsWith('sk_test_')) throw new Error('Refusing to run: the Stripe key in .env is not a test key');
}

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export const log = (...a) => console.log(...a);

// ---- Keycloak: PKCE login (same steps as scripts/smoke-test.mjs) ----------------------------------------------------------------------
export async function login(username, password) {
  const b64url = (b) => Buffer.from(b).toString('base64url');
  const verifier = b64url(randomBytes(48));
  const challenge = b64url(createHash('sha256').update(verifier).digest());
  const cookies = new Map();
  const absorb = (r) => r.headers.getSetCookie().forEach((c) => { const [kv] = c.split(';'); const i = kv.indexOf('='); cookies.set(kv.slice(0, i), kv.slice(i + 1)); });
  const jar = () => [...cookies].map(([k, v]) => `${k}=${v}`).join('; ');
  const page = await fetch(`${KC}/realms/train-booking/protocol/openid-connect/auth?${new URLSearchParams({
    client_id: 'web-app', redirect_uri: 'http://localhost:5173/', response_type: 'code', scope: 'openid', code_challenge: challenge, code_challenge_method: 'S256' })}`, { redirect: 'manual' });
  absorb(page);
  const html = await page.text();
  const action = html.match(/<form[^>]*id="kc-form-login"[^>]*>/)[0].match(/action="([^"]+)"/)[1].replaceAll('&amp;', '&');
  const loginUrl = `${KC}${new URL(action).pathname}${new URL(action).search}`;
  const post = await fetch(loginUrl, { method: 'POST', redirect: 'manual', headers: { 'content-type': 'application/x-www-form-urlencoded', cookie: jar() }, body: new URLSearchParams({ username, password, credentialId: '' }) });
  const code = new URL(post.headers.get('location')).searchParams.get('code');
  const token = await (await fetch(`${KC}/realms/train-booking/protocol/openid-connect/token`, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'authorization_code', client_id: 'web-app', code, redirect_uri: 'http://localhost:5173/', code_verifier: verifier }) })).json();
  if (!token.access_token) throw new Error(`login failed for ${username}`);
  return token.access_token;
}

/** The `exp` claim (seconds since the epoch) of a JWT; the signature is not checked here (the Gateway does that). */
export const jwtExp = (jwt) => JSON.parse(Buffer.from(jwt.split('.')[1], 'base64url').toString()).exp;

/** One call through the Gateway; never throws on an HTTP error. */
export async function call(method, path, token, body) {
  const headers = {};
  if (token) headers.authorization = `Bearer ${token}`;
  if (body !== undefined) headers['content-type'] = 'application/json';
  const res = await fetch(BASE_URL + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(60_000) });
  const text = await res.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch { parsed = text; }
  return { status: res.status, body: parsed };
}

// ---- Keycloak admin REST API (users only; the realm settings are never touched) -------------------------------------------------------
let adminToken;
async function kcAdmin(method, path, body) {
  if (!adminToken) {
    const r = await fetch(`${KC}/realms/master/protocol/openid-connect/token`, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'password', client_id: 'admin-cli', username: env.KEYCLOAK_ADMIN_USER, password: env.KEYCLOAK_ADMIN_PASSWORD }) });
    adminToken = (await r.json()).access_token;
    if (!adminToken) throw new Error('could not sign in to the Keycloak master realm with the bootstrap admin from .env');
  }
  const res = await fetch(`${KC}/admin/realms/train-booking${path}`, { method, headers: { authorization: `Bearer ${adminToken}`, ...(body ? { 'content-type': 'application/json' } : {}) }, body: body ? JSON.stringify(body) : undefined });
  const text = await res.text();
  return { status: res.status, body: text ? JSON.parse(text) : null, location: res.headers.get('location') };
}
export const kcFindLoadUsers = async () => (await kcAdmin('GET', '/users?search=load-&max=500')).body.filter((u) => /^load-\d+@example\.invalid$/i.test(u.email ?? ''));
export const kcCreateUser = (n, password) => kcAdmin('POST', '/users', { username: loadName(n), email: loadEmail(n), firstName: 'LOAD', lastName: `User ${n}`, enabled: true, emailVerified: true,
  credentials: [{ type: 'password', value: password, temporary: false }] });
export const kcDeleteUser = (id) => kcAdmin('DELETE', `/users/${id}`);

// ---- Oracle through sqlplus in the container (as the schema's own user; the password goes in through stdin) --------------------------------
const SCHEMAS = { train_schedule: 'TRAIN_SCHEDULE_DB_PASSWORD', booking_seat: 'BOOKING_SEAT_DB_PASSWORD', payment: 'PAYMENT_DB_PASSWORD', ticket: 'TICKET_DB_PASSWORD', notification: 'NOTIFICATION_DB_PASSWORD' };
export function sql(schema, script) {
  const password = env[SCHEMAS[schema]];
  if (!password) throw new Error(`No password for the ${schema} schema in .env`);
  const input = `whenever sqlerror exit failure rollback\nset define off\nset sqlblanklines on\nconnect ${schema}/"${password}"@//localhost:1521/FREEPDB1\n`
    + `set pagesize 0 feedback off heading off linesize 32767 trimspool on\n${script}\nexit\n`;
  // MSYS_NO_PATHCONV stops Git Bash from rewriting "/nolog" into a Windows path when this runs under bash.
  const r = spawnSync('docker', ['exec', '-i', ORACLE_CONTAINER, 'sqlplus', '-s', '/nolog'], { input, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
  const out = `${r.stdout ?? ''}${r.stderr ?? ''}`;
  if (r.status !== 0 || /ORA-\d{5}|SP2-\d{4}/.test(out)) throw new Error(`SQL failed in ${schema}: ${out.replaceAll(password, '***').slice(0, 600)}`);
  return out;
}
export const rows = (schema, select) => sql(schema, `${select};`).split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
export const num = (schema, select) => Number(rows(schema, select)[0] ?? 0);
