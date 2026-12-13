import { readFileSync } from 'node:fs';
import { parseEnv } from 'node:util';
import { performance } from 'node:perf_hooks';

const env = parseEnv(readFileSync(new URL('../../../.env', import.meta.url), 'utf8'));
const { ASSISTANT_BASE_URL: base, ASSISTANT_MODEL: model, ASSISTANT_API_KEY: key } = env;
if (!key || key === 'replace-me') {
  console.log('Set ASSISTANT_API_KEY in the root .env to run this synthetic probe.');
  process.exit(0);
}
const url = base?.replace(/\/+$/, '');
if (!model || !['https://integrate.api.nvidia.com/v1', 'https://api.x.ai/v1'].includes(url)) {
  throw new Error('Configure a supported provider base and model in .env.');
}
const nvidia = url.includes('nvidia.com');
for (const thinking of nvidia ? [false, true] : [false]) {
  const start = performance.now();
  try {
    const body = {
      model, stream: true, tool_choice: 'auto',
      messages: [{ role: 'user', content: 'Call lookup_station to look up Cairo. Use the function now.' }],
      tools: [{ type: 'function', function: {
        name: 'lookup_station', description: 'Look up a synthetic station by city',
        parameters: { type: 'object', properties: { city: { type: 'string' } }, required: ['city'] },
      } }],
      ...(nvidia ? {
        max_tokens: 768, temperature: 1, top_p: 0.95,
        chat_template_kwargs: { enable_thinking: thinking }, reasoning_budget: 256,
      } : { max_completion_tokens: 768 }),
    };
    const res = await fetch(url + '/chat/completions', {
      method: 'POST', redirect: 'error', signal: AbortSignal.timeout(20_000),
      headers: { Authorization: 'Bearer ' + key, 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    });
    if (!res.ok) {
      // Never print upstream response text. Some error formats echo credentials or request data.
      console.log({ thinking, status: res.status, ms: Math.round(performance.now() - start) });
      process.exitCode = 1;
      continue;
    }
    let buffer = '';
    let name = '';
    let args = '';
    let firstMs;
    let done = false;
    for await (const chunk of res.body.pipeThrough(new TextDecoderStream())) {
      buffer += chunk;
      if (buffer.length > 262144) throw new Error('probe_stream_limit');
      const lines = buffer.split('\n');
      buffer = lines.pop();
      for (const line of lines.filter(line => line.startsWith('data: '))) {
        const data = line.slice(6).trim();
        if (data === '[DONE]') { done = true; continue; }
        firstMs ??= Math.round(performance.now() - start);
        for (const choice of JSON.parse(data).choices ?? []) {
          for (const call of choice.delta?.tool_calls ?? []) {
            name += call.function?.name ?? '';
            args += call.function?.arguments ?? '';
          }
        }
      }
    }
    const valid = done && name === 'lookup_station' && JSON.parse(args).city?.toLowerCase() === 'cairo';
    console.log({ thinking, valid, firstMs, totalMs: Math.round(performance.now() - start) });
    if (!valid) process.exitCode = 1;
  } catch (error) {
    console.log({ thinking, error: error.name, ms: Math.round(performance.now() - start) });
    process.exitCode = 1;
  }
}
