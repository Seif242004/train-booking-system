// Writes the token feeder file for Gatling: one real Keycloak access token (PKCE login, see lib.mjs) per role/user.
//
//   node tools/tokens.mjs            (run.mjs does this right before every simulation)
//
// File: .local/gatling/run/tokens.csv  (git-ignored), header `role,username,token,exp`:
//   admin  dev.admin@example.com   (admin routes)        user  dev.user@example.com   (passenger routes)
//   load   load-1..load-50@example.invalid, display name LOAD (race and journey users, one token each)
// Keycloak access tokens last 5 minutes in this realm, so the file is regenerated before each run and the simulations refuse to start when
// the tokens would expire before the run ends. No token or password is printed.
import { writeFileSync } from 'node:fs';
import { LOAD_USERS, TOKEN_FILE, env, jwtExp, log, login, loadEmail, requireLocalDevStack } from './lib.mjs';

/** Logs in with at most `limit` logins at the same time (Keycloak is on the same machine). */
async function mapLimited(items, limit, fn) {
  const out = new Array(items.length);
  let next = 0;
  await Promise.all(Array.from({ length: limit }, async () => {
    while (next < items.length) { const i = next++; out[i] = await fn(items[i]); }
  }));
  return out;
}

export async function writeTokens({ withLoadUsers = true } = {}) {
  requireLocalDevStack();
  const wanted = [
    { role: 'admin', username: 'dev.admin@example.com', password: env.KEYCLOAK_DEV_ADMIN_PASSWORD },
    { role: 'user', username: 'dev.user@example.com', password: env.KEYCLOAK_DEV_USER_PASSWORD },
  ];
  // The temporary users share the dev passenger's password from .env (they are deleted after the run), so no new secret is stored anywhere.
  if (withLoadUsers) for (let n = 1; n <= LOAD_USERS; n++) wanted.push({ role: 'load', username: loadEmail(n), password: env.KEYCLOAK_DEV_USER_PASSWORD });
  const tokens = await mapLimited(wanted, 6, (w) => login(w.username, w.password));
  const lines = ['role,username,token,exp', ...wanted.map((w, i) => `${w.role},${w.username},${tokens[i]},${jwtExp(tokens[i])}`)];
  writeFileSync(TOKEN_FILE, `${lines.join('\n')}\n`);
  const minExp = Math.min(...tokens.map(jwtExp));
  log(`tokens written: ${wanted.length} (shortest remaining life ${minExp - Math.floor(Date.now() / 1000)} s)`);
}

if (import.meta.url === `file:///${process.argv[1].replaceAll('\\', '/')}` || process.argv[1]?.endsWith('tokens.mjs')) {
  await writeTokens();
}
