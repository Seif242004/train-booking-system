// Measures live chat latency and the number of model calls per request, for one language:
//
//   node services/assistant/scripts/phase3-latency.mjs en|ar
//
// Needs the dev stack, `./gradlew :services:assistant:bootJar` and the three ASSISTANT_* settings in the root .env. It starts its own
// assistant and Gateway on free ports with higher limits, so the running containers and their quotas are not touched, and sends ten
// questions one after the other (greeting, policy, trip search, price). It only reads: nothing is held, paid or cancelled. The two languages may run
// at the same time, each with its own user. Uses the provider's quota.
import { spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { parseEnv } from 'node:util';

const language = process.argv[2];
if (!['en', 'ar'].includes(language)) throw new Error('usage: phase3-latency.mjs en|ar');
const env = parseEnv(readFileSync('.env', 'utf8'));
const KC = 'http://localhost:8180';
const PORT = language === 'en' ? 18086 : 18087;
const day = (n) => new Date(Date.now() + n * 86_400_000).toLocaleDateString('en-CA', { timeZone: 'Africa/Cairo' });
const QUESTIONS = {
  en: ['Hello', 'Is the refund full when I cancel?', 'When does the 300-second hold start?', 'How do I download the ticket PDF?', 'Where do I pay?',
    `Trains from Cairo to Banha on ${day(1)}`, `Trains from Cairo to Aswan on ${day(2)}`, `Trains from Cairo to Tanta on ${day(3)}`,
    `What does a train from Cairo to Banha cost on ${day(2)}?`, 'Show my bookings'],
  ar: ['مرحبا', 'هل يتم رد المبلغ بالكامل عند الإلغاء؟', 'متى تبدأ مهلة الحجز؟', 'كيف أنزّل ملف التذكرة؟', 'أين أدفع؟',
    `قطارات من القاهرة إلى بنها يوم ${day(1)}`, `قطارات من القاهرة إلى أسوان يوم ${day(2)}`, `قطارات من القاهرة إلى طنطا يوم ${day(3)}`,
    `كم سعر القطار من القاهرة إلى بنها يوم ${day(2)}؟`, 'اعرض حجوزاتي'],
}[language];

// The login helper of the smoke test (authorization code with PKCE, as the browser does it), taken from its source to keep one copy.
const smoke = readFileSync('scripts/smoke-test.mjs', 'utf8');
const login = new Function('KC', 'randomBytes', 'createHash',
  `${smoke.slice(smoke.indexOf('async function login('), smoke.indexOf('// One call through the Gateway'))}\nreturn login;`)(KC, randomBytes, createHash);

const java = spawn('java', ['-jar', 'services/assistant/build/libs/assistant-0.0.1-SNAPSHOT.jar'], {
  env: {
    ...process.env, SERVER_PORT: String(PORT),
    ASSISTANT_BASE_URL: env.ASSISTANT_BASE_URL, ASSISTANT_MODEL: env.ASSISTANT_MODEL, ASSISTANT_API_KEY: env.ASSISTANT_API_KEY,
    ASSISTANT_MESSAGES_PER_MINUTE: '100', ASSISTANT_PROVIDER_CALLS_PER_MINUTE: '100', ASSISTANT_TOKEN_BUDGET_PER_DAY: '1000000',
  },
  windowsHide: true,
  stdio: ['ignore', 'pipe', 'ignore'],
});
let output = '';
java.stdout.on('data', (chunk) => { output += chunk; });
let server;
try {
  process.env.ASSISTANT_UPSTREAM_URL = `http://localhost:${PORT}`;
  const { createApp } = await import('../../../gateway/src/app.js');
  server = createServer(createApp());
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const origin = `http://127.0.0.1:${server.address().port}`;
  const token = language === 'en' ? await login('dev.user@example.com', env.KEYCLOAK_DEV_USER_PASSWORD)
    : await login('dev.admin@example.com', env.KEYCLOAK_DEV_ADMIN_PASSWORD);
  // Up as soon as it refuses a request without a token.
  for (let i = 0; ; i++) {
    if (await fetch(`http://localhost:${PORT}/assistant/status`).then((r) => r.status === 401).catch(() => false)) break;
    if (java.exitCode !== null || i > 80) throw new Error('the assistant did not start');
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  const rows = [];
  for (const message of QUESTIONS) {
    const mark = output.length;
    const start = performance.now();
    let first = 0;
    let body = '';
    const response = await fetch(`${origin}/assistant/chat`, {
      method: 'POST', headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' }, body: JSON.stringify({ message }), signal: AbortSignal.timeout(65_000),
    });
    for await (const chunk of response.body.pipeThrough(new TextDecoderStream())) {
      body += chunk;
      // The first event that shows something; `status` events only say that work goes on.
      if (!first && /^event:\s*(?!status|done)/m.test(body)) first = performance.now() - start;
    }
    const ms = performance.now() - start;
    await new Promise((resolve) => setTimeout(resolve, 100)); // the log line of the last call
    const lines = output.slice(mark).split('\n').filter((line) => line.includes('"message":"assistant_provider"'));
    const calls = lines.length;
    // The status and time of every provider call, so that a slow or failed answer can be told from a fault of our own.
    const provider = lines.map((line) => { const entry = JSON.parse(line); return `${entry.status}/${entry.ms}ms`; }).join(' ');
    const events = [...new Set([...body.matchAll(/^event:\s*(\w+)/gm)].map((m) => m[1]).filter((name) => !['status', 'done'].includes(name)))];
    rows.push({ ms: Math.round(ms), first: Math.round(first), calls, ok: response.ok && events.length > 0 && !events.includes('error'), events: events.join('+'), provider });
  }
  const median = (values) => { const s = values.toSorted((a, b) => a - b); return Math.round((s[(s.length - 1) >> 1] + s[s.length >> 1]) / 2); };
  rows.forEach((row, i) => console.log(language, String(i + 1).padStart(2), `${row.ms} ms`, `first ${row.first} ms`, `calls ${row.calls}`, row.ok ? 'ok' : 'FAILED', row.events, `[${row.provider}]`));
  console.log(language, `median ${median(rows.map((r) => r.ms))} ms, worst ${Math.max(...rows.map((r) => r.ms))} ms, model calls median ${median(rows.map((r) => r.calls))}, max ${Math.max(...rows.map((r) => r.calls))}, answered ${rows.filter((r) => r.ok).length}/${rows.length}`);
} finally {
  server?.closeAllConnections();
  server?.close();
  java.kill();
}
