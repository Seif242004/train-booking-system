import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { generateKeyPairSync, sign } from 'node:crypto';
import { after, before, test } from 'node:test';

const iss = 'http://keycloak.test/assistant';
const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const jwk = { ...publicKey.export({ format: 'jwk' }), kid: 'assistant-test', alg: 'RS256', use: 'sig' };
const signIn = () => {
  const payload = [
    { alg: 'RS256', kid: jwk.kid },
    { iss, sub: 'passenger', exp: Math.floor(Date.now() / 1000) + 60, realm_access: { roles: ['USER', 'ADMIN'] } },
  ].map(part => Buffer.from(JSON.stringify(part)).toString('base64url')).join('.');
  return payload + '.' + sign('RSA-SHA256', Buffer.from(payload), privateKey).toString('base64url');
};
const listen = server => new Promise(resolve => server.listen(0, '127.0.0.1', () => resolve('http://127.0.0.1:' + server.address().port)));
const calls = [];
let server, upstream, gateway, origin, token, finish, connected;
before(async () => {
  server = createServer((_req, res) => res.setHeader('Content-Type', 'application/json').end(JSON.stringify({ keys: [jwk] })));
  process.env.KEYCLOAK_JWKS_URI = await listen(server);
  process.env.KEYCLOAK_ISSUER = iss;
  upstream = createServer((req, res) => {
    calls.push({ method: req.method, path: req.url, token: req.headers.authorization });
    if (req.url === '/assistant/status') {
      res.setHeader('Content-Type', 'application/json').end('{"available":true}');
      return;
    }
    if (req.url.startsWith('/assistant/proposals/')) {
      let bytes = '';
      req.on('data', chunk => { bytes += chunk; });
      req.on('end', () => {
        assert.equal(bytes, '{"proposalId":"opaque"}');
        res.setHeader('Content-Type', 'application/json').end('{"outcome":"completed"}');
      });
      return;
    }
    req.resume();
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    res.write('event: status\ndata: {"state":"working"}\n\n');
    finish = () => res.end('event: done\ndata: {}\n\n');
    if (connected) res.on('close', connected);
  });
  process.env.ASSISTANT_UPSTREAM_URL = await listen(upstream);
  const { createApp } = await import('../../../gateway/src/app.js');
  gateway = createServer(createApp());
  origin = await listen(gateway);
  token = signIn();
});
after(() => {
  for (const item of [upstream, gateway, server]) {
    item?.closeAllConnections();
    item?.close();
  }
});
const request = (path, options = {}) => fetch(origin + path, {
  signal: AbortSignal.timeout(5_000), ...options,
});
const headers = () => ({ authorization: 'Bearer ' + token, 'content-type': 'application/json' });

test('rejects anonymous callers, unregistered actions, and oversized chat bodies before forwarding', async () => {
  assert.equal((await request('/assistant/status')).status, 401);
  assert.equal((await request('/assistant/proposals/confirm', { method: 'POST', body: '{}' })).status, 401);
  assert.equal((await request('/assistant/chat', { method: 'POST', headers: headers(), body: 'a'.repeat(32769) })).status, 413);
  assert.equal(calls.length, 0);
});

test('passes the passenger token and streams an event before upstream completion', async () => {
  const status = await request('/assistant/status', { headers: headers() });
  assert.deepEqual(await status.json(), { available: true });
  const response = await request('/assistant/chat', { method: 'POST', headers: headers(), body: '{"message":"hello"}' });
  assert.equal(response.headers.get('x-accel-buffering'), 'no');
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  assert.match((await reader.read()).value, /event: status/);
  finish();
  assert.match((await reader.read()).value, /event: done/);
  assert.equal((await reader.read()).done, true);
  assert.deepEqual(calls.map(call => call.path), ['/assistant/status', '/assistant/chat']);
  assert.equal(calls.at(-1).token, 'Bearer ' + token);
});

test('confirmation and dismissal forward their exact method, token and bounded body', async () => {
  for (const action of ['confirm', 'dismiss']) {
    const result = await request('/assistant/proposals/' + action, {
      method: 'POST', headers: headers(), body: '{"proposalId":"opaque"}',
    });
    assert.equal(result.status, 200);
    assert.deepEqual(await result.json(), { outcome: 'completed' });
    assert.equal(calls.at(-1).token, 'Bearer ' + token);
    assert.equal(calls.at(-1).method, 'POST');
    assert.equal(calls.at(-1).path, '/assistant/proposals/' + action);
  }
});

test('disconnect cancels upstream work and failure stays local to the assistant', async () => {
  const closed = new Promise(resolve => { connected = resolve; });
  const response = await request('/assistant/chat', { method: 'POST', headers: headers(), body: '{"message":"hello"}' });
  await response.body.cancel();
  let deadline;
  try {
    await Promise.race([closed, new Promise((_, reject) => { deadline = setTimeout(() => reject(new Error('upstream stayed open')), 4000); })]);
  } finally {
    clearTimeout(deadline);
  }
  upstream.close();
  upstream.closeAllConnections();
  assert.deepEqual(await (await request('/assistant/status', { headers: headers() })).json(), { available: false });
  assert.equal((await request('/health')).status, 200);
});

// Looking up the name of a stopped container takes seconds, and Node resolves names on a few shared threads: a lookup per page view
// kept the Gateway from reaching Booking (504). So one failed attempt answers for everybody for a while.
test('an unreachable assistant is not contacted again for every page view', async () => {
  let attempts = 0;
  const dead = createServer();
  dead.on('connection', socket => { attempts++; setTimeout(() => socket.destroy(), 100); });
  process.env.ASSISTANT_UPSTREAM_URL = await listen(dead);
  const { createApp } = await import('../../../gateway/src/app.js');
  const other = createServer(createApp());
  const address = await listen(other);
  try {
    const status = () => fetch(address + '/assistant/status', { headers: headers() }).then(response => response.json());
    const answers = await Promise.all(Array.from({ length: 8 }, status));
    answers.push(await status());
    assert.ok(answers.every(answer => answer.available === false));
    assert.equal((await fetch(address + '/assistant/chat', { method: 'POST', headers: headers(), body: '{"message":"hello"}' })).status, 503);
    assert.equal(attempts, 1);
  } finally {
    for (const item of [dead, other]) {
      item.closeAllConnections();
      item.close();
    }
  }
});
