# Load tests (Gatling)

Gatling load tests for the Train Booking System, run against the local Compose stack through the Gateway. They reproduce the method of the
earlier hand-written measurements (the same 26 read routes, 200 requests per route at concurrency 10, the 50-user same-seat race, real
Keycloak PKCE tokens, a fixture trip) so the numbers can be compared, and add an open-model run that does not suffer from coordinated omission.

This is a **separate Gradle build**. It is not in the root `settings.gradle`, so `./gradlew test` and the CI pipeline never see it and never
download Gatling. Dev only: every entry point refuses a `BASE_URL` that is not `localhost`.

Versions (pinned, both published 2026-11-16): Gatling 3.16.1, Gradle plugin `io.gatling.gradle` 3.16.1, Gradle 9.8.1 (own wrapper), Java 21.

## How to run

Prerequisite: the stack is up (`docker compose --profile dev up -d`), `.env` at the repository root is filled in, Node.js is installed.
Commands run from `load-tests/`.

```
node tools/prepare.mjs                       # fixture trip + 50 temporary Keycloak users + token file
node tools/run.mjs ReadLoad readload-1       # fresh tokens, then one simulation; report copied to .local/gatling/reports/readload-1/
node tools/run.mjs ReadLoadOpen open-1
node tools/run.mjs SeatRace race-1
node tools/run.mjs PassengerJourney journey-1
node tools/cleanup.mjs                       # removes everything again and prints the leftover counts (all must be 0)
```

The plain Gradle form works too, after `node tools/tokens.mjs` (Keycloak tokens last 5 minutes; the simulations refuse to start when the
tokens would run out before the run ends):

```
node tools/tokens.mjs
./gradlew gatlingRun --simulation loadtests.ReadLoad        # PowerShell: .\gradlew.bat gatlingRun --simulation loadtests.ReadLoad
```

The Gatling HTML report is in `build/reports/gatling/<simulation>-<timestamp>/index.html` (git-ignored); `tools/run.mjs` also copies it to
`.local/gatling/reports/<label>/`. `node tools/summarize.mjs <report dir>` prints the per-request table (Gatling 3.16 has no `stats.json`).

## Environment variables

| Variable | Default | Meaning |
|---|---|---|
| `BASE_URL` | `http://localhost:8080` | The Gateway. Anything but localhost / 127.0.0.1 is refused. |
| `TOKEN_FILE` | `../.local/gatling/run/tokens.csv` | CSV `role,username,token,exp`, written by `tools/tokens.mjs` (git-ignored, never printed). |
| `FIXTURE_FILE` | `../.local/gatling/run/fixture.properties` | Ids of the fixture trip, written by `tools/prepare.mjs`. |
| `RUN_LABEL` | `adhoc` | Free text for the run (set by `tools/run.mjs`). |
| `OPEN_RATE` | `4` | ReadLoadOpen only: arrivals per second at the plateau (1 to 6). |
| `KEYCLOAK_URL` | `http://localhost:8180` | Tools only (token login and temporary users). Must be localhost too. |

## Simulations (`src/gatling/java/loadtests/`)

| Class | Model | What it does | Assertions |
|---|---|---|---|
| `ReadLoad` | closed | The 26 read routes of the old runs, one after the other: 10 users start together and each sends 20 requests back to back = 200 requests per route at concurrency 10. | 0 failed requests; global p95 < 300 ms |
| `ReadLoadOpen` | open | The same 26 routes, one user per arrival calls each once. Arrivals: ramp 1 to 4/s in 30 s, hold 4/s for 90 s, ramp back to 1/s in 30 s. Slow answers do not slow the arrivals. 4 arrivals/s = 4 requests/s per route = 104 requests/s in total at the plateau. | 0 failed requests; global p95 < 300 ms |
| `SeatRace` | burst | 50 users (`atOnceUsers(50)`) pick the same seat of the fixture trip, 3 rounds with a different seat each (1A, 1B, 1C). After the burst the winner releases its hold. | per round exactly 1 x 201, 49 x 409 `seats_unavailable`, 0 x 5xx (see below); 0 failed requests |
| `PassengerJourney` | open | 20 users ramped over 30 s: search trips, seat map, pick a seat (starts the hold), read the booking, release the seat. One second of think time between steps. Each user has its own token and its own seat. | 0 failed requests; global p95 < 400 ms |

**Thresholds.** The p95 limits come from the earlier results ("after virtual threads" table), not from a Gatling run: weighting the 26
routes equally, about 5 % of the 5,200 requests were slower than roughly 150 ms (an estimate from the per-route p50/p95 values), so the
earlier global p95 was about 150 ms; 300 ms is that with a factor 2 margin. For the journey, its slowest steps had a p95 of about 180 ms (search)
and 150 ms (seat map); 400 ms leaves more than a factor 2.

**Race rule as an assertion.** Gatling cannot count status codes in an assertion, so `SeatRace` counts the 50 answers of a round in memory and
sends one extra `GET /health` named `race rule round N` whose check is only satisfied when the round had exactly 1 x 201, 49 x 409 with error
code `seats_unavailable` and nothing else. A pick answer other than 201 or 409 (a 5xx, a 401) is a failed request by itself.

**Caching.** Gatling's HTTP cache is switched off, as the old scripts were plain `fetch()` clients; with the cache on, repeated GETs became
conditional requests answered `304`.

## Test data and cleanup

`tools/prepare.mjs` creates, through the Gateway like the smoke test: 3 stations, train `SM<hex>` (one SECOND coach, 24 seats, 10 standing
places), a route with fares and a trip 4 days ahead (names that `scripts/demo-data.mjs reset-test-data` knows); one CONFIRMED booking with a
ticket PDF (the admin holds a seat and issues it as a complimentary booking, so no Stripe call is needed; it belongs to `dev.admin`, so the two
booking-by-id routes are called with the admin token); and 50 Keycloak users `load-1..load-50@example.invalid` (display name `LOAD`; this
realm uses the email as the username) through the Keycloak admin API. The realm itself is not changed (direct access grants stay off); tokens come
from the real authorization-code + PKCE login, as in `scripts/smoke-test.mjs`.

`tools/cleanup.mjs` deletes the LOAD bookings (children first, no constraint disabled), runs `node scripts/demo-data.mjs reset-test-data` for the
fixture, deletes the LOAD users, removes the token and fixture files, and counts what is left: LOAD users, LOAD bookings, fixture trips, routes,
stations and trip copies in Booking & Seat. It exits non-zero unless all are 0. Audit rows and OpenObserve telemetry written by the runs stay (an
audit trail is not deleted), as does Booking's per-trip event counter. Nothing in `.local/gatling/` is committed.

## What is not tested

- Write paths other than a seat pick and release: payment (Stripe), cancellation, refunds, ticket and email creation under load, admin writes.
- The 5-minute hold timeout and the sweeper under load (covered by the unit and database tests).
- WebSocket live updates (the STOMP connection).
- Load above the earlier levels: ReadLoad is capped at 10 concurrent users and ReadLoadOpen at 6 arrivals per second.
- Anything but the local Compose stack on one machine: the load generator, the Docker VM and Oracle share the same CPUs, so the numbers are
  not production figures.
- Correctness of response bodies beyond the status code (and `seats_unavailable` in the race).
- `GET /bookings` for a passenger with many bookings: the dev passenger has none at the moment, so that route answers an empty list.
