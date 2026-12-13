// Runs one simulation with fresh tokens and keeps its report.
//
//   node tools/run.mjs <ReadLoad|ReadLoadOpen|SeatRace|PassengerJourney> [label]
//
// 1. refreshes the token feeder (tokens.mjs: Keycloak access tokens last 5 minutes, so they are made right before the run),
// 2. runs `./gradlew gatlingRun --simulation loadtests.<Name>` in load-tests/ (environment: BASE_URL, TOKEN_FILE, FIXTURE_FILE, RUN_LABEL),
// 3. copies the newest Gatling report to .local/gatling/reports/<label>/ (git-ignored) and prints the path of its index.html.
// The exit code is Gatling's: non-zero when an assertion failed.
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, readdirSync, rmSync, statSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BASE_URL, FIXTURE_FILE, REPORT_DIR, STATE_DIR, TOKEN_FILE, log, requireLocalDevStack } from './lib.mjs';
import { writeTokens } from './tokens.mjs';

const PROJECT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const [sim, label = `${sim}-${new Date().toISOString().replace(/[:.]/g, '-')}`] = process.argv.slice(2);
if (!['ReadLoad', 'ReadLoadOpen', 'SeatRace', 'PassengerJourney'].includes(sim)) {
  console.error('Usage: node tools/run.mjs <ReadLoad|ReadLoadOpen|SeatRace|PassengerJourney> [label]');
  process.exit(2);
}
requireLocalDevStack();
if (!existsSync(FIXTURE_FILE)) throw new Error('No fixture: run `node tools/prepare.mjs` first.');
await writeTokens();

rmSync(resolve(PROJECT, 'build', 'route-windows.csv'), { force: true });
const gradlew = process.platform === 'win32' ? 'gradlew.bat' : './gradlew';
const result = spawnSync(resolve(PROJECT, gradlew), ['gatlingRun', '--simulation', `loadtests.${sim}`, '--console=plain'], {
  cwd: PROJECT, stdio: 'inherit', shell: process.platform === 'win32',
  env: { ...process.env, BASE_URL, TOKEN_FILE, FIXTURE_FILE: `${STATE_DIR}/fixture.properties`, RUN_LABEL: label },
});

const reports = resolve(PROJECT, 'build', 'reports', 'gatling');
const newest = existsSync(reports) ? readdirSync(reports).map((d) => ({ d, t: statSync(resolve(reports, d)).mtimeMs })).sort((a, b) => b.t - a.t)[0] : null;
if (newest) {
  const target = resolve(REPORT_DIR, label);
  rmSync(target, { recursive: true, force: true });
  mkdirSync(target, { recursive: true });
  cpSync(resolve(reports, newest.d), target, { recursive: true });
  // ReadLoad also writes the first start and last end of each route's batch (for requests per second per route).
  if (existsSync(resolve(PROJECT, 'build', 'route-windows.csv')) && sim === 'ReadLoad') cpSync(resolve(PROJECT, 'build', 'route-windows.csv'), resolve(target, 'route-windows.csv'));
  log(`report: ${target}\\index.html`);
}
process.exit(result.status ?? 1);
