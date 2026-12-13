// Prints the per-request statistics of a Gatling report as a table or JSON.
//
//   node tools/summarize.mjs <report directory> [--json]
//
// Gatling 3.16 writes the statistics straight into index.html (no stats.json), so the table rows are read from there. Columns as in the report:
// count, ok, ko, count per second (over the whole run), min, p50, p75, p95, p99, max, mean (ms). The percentiles are Gatling's own, over all
// responses of the request name.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

export function readStats(dir) {
  const html = readFileSync(resolve(dir, 'index.html'), 'utf8');
  const start = html.indexOf('<table id="container_statistics_head"');
  const rows = [...html.slice(start).matchAll(/<tr id="([^"]+)"[^>]*>([\s\S]*?)<\/tr>/g)];
  const out = [];
  for (const [, id, body] of rows) {
    const name = body.match(/class="ellipsed-name">([\s\S]*?)<\/span>/)?.[1]?.trim().replaceAll('&amp;', '&').replaceAll('&gt;', '>').replaceAll('&lt;', '<');
    const v = Object.fromEntries([...body.matchAll(/class="value [a-z]+ col-(\d+)">([^<]*)</g)].map(([, c, x]) => [Number(c), Number(x)]));
    if (!name || v[2] === undefined) continue;
    out.push({ id, name, n: v[2], ok: v[3], ko: v[4], koPct: v[5], cntPerSec: v[6], min: v[7], p50: v[8], p75: v[9], p95: v[10], p99: v[11], max: v[12], mean: v[13] });
  }
  return { global: out.find((r) => r.id === 'ROOT'), requests: out.filter((r) => r.id !== 'ROOT') };
}

if (process.argv[1]?.endsWith('summarize.mjs')) {
  const [dir, flag] = process.argv.slice(2);
  const r = readStats(dir);
  if (flag === '--json') console.log(JSON.stringify(r, null, 1));
  else for (const q of [r.global, ...r.requests]) {
    console.log(`${q.name.padEnd(46)} n=${String(q.n).padStart(5)} ko=${String(q.ko).padStart(4)} cnt/s=${String(q.cntPerSec).padStart(6)} p50=${String(q.p50).padStart(4)} p75=${String(q.p75).padStart(4)} p95=${String(q.p95).padStart(4)} p99=${String(q.p99).padStart(4)} max=${String(q.max).padStart(4)}`);
  }
}
