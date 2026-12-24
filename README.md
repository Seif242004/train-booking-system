# train-booking-system

A microservices train booking system (e& SSP internship). Passengers search trips, pick seats on a live seat map, hold them for five minutes, pay with Stripe, and get a PDF ticket by email; admins manage the timetable and cancel bookings or whole trips. The architecture and the eight flows are in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md); the diagram is [docs/architecture.png](docs/architecture.png).

| Part | Technology | Port | Folder |
|---|---|---|---|
| Web app | React, Vite (served by nginx in Compose) | 5173 | [frontend/](frontend/) |
| API Gateway | Express (Node.js) | 8080 | [gateway/](gateway/) |
| Authentication | Keycloak (on Oracle) | 8180 | [infra/keycloak/](infra/keycloak/) |
| Train & Schedule | Spring Boot, Java 21 | 8081 | [services/train-schedule/](services/train-schedule/) |
| Booking & Seat | Spring Boot, Java 21 | 8082 | [services/booking-seat/](services/booking-seat/) |
| Payment | Spring Boot, Stripe (test mode) | 8083 | [services/payment/](services/payment/) |
| Ticket | Spring Boot, PDF and QR code | 8084 | [services/ticket/](services/ticket/) |
| Notification | Spring Boot, SMTP | 8085 | [services/notification/](services/notification/) |
| Passenger assistant (optional, profile `dev`) | Spring Boot, a hosted language model | 8086 | [services/assistant/](services/assistant/) |
| Database | Oracle, one schema per service | 1521 | [infra/oracle/](infra/oracle/) |
| Logs, traces, audit | OpenObserve | 5080 | [infra/docker/](infra/docker/) |
| Dev only (profile `dev`) | Mailpit (catches emails, UI on 8025), Stripe CLI (forwards webhooks) | 8025, 1025 | |

Only the web app (5173), the Gateway (8080), Keycloak (8180), OpenObserve (5080) and, in the dev profile, Mailpit (8025) are meant to be opened; all ports are bound to `127.0.0.1`. The services other than the Gateway are not reachable from outside the Compose network.

## Run the whole stack

Prerequisites: Docker. Everything else (Java, Node, Gradle) is inside the images.

1. Copy `.env.example` to `.env` and fill in every value (database passwords, Keycloak admin and dev-user passwords, `INTERNAL_API_KEY`, `TICKET_SIGNING_KEY`, the OpenObserve login, the Stripe **test** keys). `.env` is git-ignored. Generate the random values with any password generator.
2. `docker compose --profile dev up -d --build`. The first start creates the database schemas and imports the Keycloak realm; the images take a few minutes to build.
3. For the Stripe webhook secret: `docker compose logs stripe-cli` prints a `whsec_...`; put it in `.env` as `STRIPE_WEBHOOK_SECRET` and run `docker compose up -d payment`.
4. Open http://localhost:5173 and sign in as `dev.user@example.com` (passenger) or `dev.admin@example.com` (admin), with the passwords from `.env`. Emails land in Mailpit at http://localhost:8025, logs and traces in OpenObserve at http://localhost:5080 (the login from `.env`).

The web app has help and policy pages (Help and FAQ, Cancellations and refunds, Terms of use, Privacy notice, Contact). The Terms and the Privacy notice are drafts for supervisor review. The Contact page shows `VITE_SUPPORT_EMAIL` (a build argument of the web app image; the default is a marked placeholder, `support@example.invalid`): set the real address before real use. The ticket PDF can be downloaded in the browser through the Gateway (`GET /bookings/{id}/ticket`), which therefore also needs `INTERNAL_API_KEY` (Compose passes it).

**Passenger assistant (optional).** Signed-in passengers can ask about trains, prices and their bookings in English or Arabic, and prepare a hold, release, cancellation or ticket email that they confirm themselves. It cannot pay. It starts with the dev profile and needs `ASSISTANT_BASE_URL`, `ASSISTANT_MODEL` and `ASSISTANT_API_KEY` in `.env`; without them, or when it is stopped (`docker compose --profile dev stop assistant`), the site shows a short message and everything else works. Questions are sent to the configured provider: see [services/assistant/README.md](services/assistant/README.md) for the limits and [docs/design/ASSISTANT.md](docs/design/ASSISTANT.md) for the design.

Without `--profile dev` the stack runs without Mailpit, the assistant and the Stripe CLI (point `MAIL_HOST` and the Stripe webhook at real ones).

`docker compose down` stops it; `docker compose down -v` also deletes the databases and the OpenObserve data.

### Start, stop and free memory

| Goal | Command |
|---|---|
| Start the app (everything in Compose) | `docker compose --profile dev up -d` (add `--build` after code changes) |
| Stop it and free the RAM, keep all data | `docker compose --profile dev down` (removes the containers; the databases and OpenObserve data stay in their volumes, the images stay too) |
| Delete the data as well | `docker compose --profile dev down -v` |

After a `down`, the same `up` command brings the stack back with the same data (users, trips, bookings). Oracle needs about a minute to be healthy.

## Local CI/CD (Jenkins, a registry and a kind Kubernetes cluster)

Optional. Jenkins builds the app from Git, pushes the images to a local registry and deploys the app services (Train & Schedule, Booking & Seat, Payment, Ticket, Notification, Gateway, web app) to a kind cluster; Oracle, Keycloak, OpenObserve, Mailpit and the Stripe CLI stay in Compose. Only Docker and Node are needed on the host. Use 8 GB or more of Docker memory; the cluster app uses the same ports (8080 and 5173) as the Compose app, so run one or the other.

| Goal | Command |
|---|---|
| Start everything | `node scripts/ci.mjs up` (stops the Compose app containers, starts the infra, the registry, the cluster and Jenkins; the first run builds the Jenkins image and takes several minutes) |
| Check | `node scripts/ci.mjs status` (containers, pods, last build) |
| Point the job at your GitHub repository | `node scripts/ci.mjs set-repo https://github.com/<you>/<repo>.git [branch]` |
| Stop it and free the RAM | `node scripts/ci.mjs down` (removes Jenkins, the registry and the cluster), then `docker compose --profile dev down` for the infra |
| Back to the Compose app | `node scripts/ci.mjs down`, then `docker compose --profile dev up -d` |

- **Jenkins:** http://127.0.0.1:9090, user `JENKINS_ADMIN_USER` (default `admin`), password `JENKINS_ADMIN_PASSWORD` in `.env` (generated by `up` when missing).
- **Job `train-booking`:** polls the repository every 2 minutes and builds on a change; start one by hand with "Build with Parameters". Parameters: `RUN_DB_TESTS` (Oracle database tests, default on, skipped with a log line if Oracle is not reachable) and `RUN_SMOKE` (the smoke test after the deploy, default on).
- **Stages:** Checkout, Build and test (Gradle, Gateway, web app), Build images, Push, Deploy (Secret from the Jenkins credentials, Kustomize overlay, `rollout status`, automatic `rollout undo` on failure), Smoke test.
- **Keys in `.env`:** `JENKINS_ADMIN_USER`, `JENKINS_ADMIN_PASSWORD`, `JENKINS_GIT_URL` (default: the origin remote), `JENKINS_GIT_BRANCH` (default `main`), optional `GITHUB_TOKEN` (read-only, for a private repository). The other secrets are loaded into Jenkins credentials from the same `.env`; changing one needs `node scripts/ci.mjs set-repo <url>` to reload them.
- **Files:** `Jenkinsfile`, `ci/` (Jenkins image and configuration, kind config, registry and Jenkins Compose file), `deploy/k8s/` (Kustomize base and the overlay `local`), `scripts/ci.mjs`.
- **Testing the pipeline on this folder:** `node scripts/ci.mjs set-repo /repo` (the folder is mounted read-only into Jenkins; on Git Bash run it with `MSYS_NO_PATHCONV=1`). Only committed changes are built.
- **Stripe:** `up` runs the Stripe CLI so that it forwards webhooks to the cluster Gateway. If webhooks answer 400, put the current secret (`docker run --rm -e STRIPE_API_KEY=<sk_test_key> stripe/stripe-cli listen --print-secret`) in `STRIPE_WEBHOOK_SECRET`.
- **Oracle limit:** Oracle Free allows 200 processes; each cluster service therefore keeps 5 database connections.

## Develop one service on the host

Start only the infrastructure (`docker compose --profile dev up -d oracle keycloak mailpit stripe-cli openobserve`), stop the container of the service you work on, and run it with Gradle (`./gradlew :services:booking-seat:bootRun`) or `npm start` / `npm run dev` for the Gateway and the web app. Each service README lists its environment variables and its local `.env`. The Stripe CLI of the dev profile forwards to the Gateway container; when the Gateway runs on the host, forward with your own `stripe listen --forward-to localhost:8080/webhooks/payment`.

## Tests

- `./gradlew test` runs the Spring services' tests. The database tests need the `*_test` schemas (optional, see `.env.example`) and are reported as SKIPPED without them.
- `node --test services/assistant/scripts/gateway-assistant.test.mjs` checks the assistant routes of the Gateway (no key needed).
- `cd gateway && npm test` and `cd frontend && npm run build` (type-check and build).
- `node scripts/smoke-test.mjs` runs the whole journey against the running stack, through the Gateway, with real Keycloak logins, the Stripe sandbox's test cards, Mailpit and OpenObserve: it builds a trip, holds and pays seats (success card, declined card, 3D Secure), cancels as passenger and as admin, cancels a whole trip, issues a counter booking (existing account) and a complimentary one (walk-in) as an admin and cancels them, and checks the audit trail and traces in OpenObserve. It removes its own data at the end.

## Demo data and cleaning up test data

`node scripts/demo-data.mjs <command>` (dev stack running, `docker compose --profile dev up -d`):

| Command | What it does |
|---|---|
| `seed-demo` | Makes the demo network through the Gateway's admin endpoints: 24 stations, 6 lines (Cairo to Alexandria, Aswan, Mansoura, Port Said, Suez and a Cairo to Banha shuttle), 13 trains with First and Second class coaches (2+2 and 2+1) and standing places, fares per segment in EGP, and trips for today and the next 14 days (16 a day). It also adds a few trips that have left or arrived today, a full trip, a nearly full trip, trips with a mix of confirmed seats, one trip cancelled with the real whole-trip cancellation, and the small train `M001` (8 seats, Cairo to Banha, empty) to fill by hand. Running it again creates nothing twice. |
| `reset-demo` | Removes exactly what `seed-demo` made: the demo bookings first, then the demo trips, trains, routes and stations through the API. Anything a real booking still uses stays. |
| `reset-test-data` | Removes what the smoke test and the check and stress scripts left behind: stations `S<tag>A..C`, trains `SM<tag>`, routes `Smoke <tag>`, every cancelled trip that is not a demo trip, and the abandoned, expired and cancelled bookings of the two dev accounts, with their payments, refunds, tickets, e-mails and outbox rows. It never touches Keycloak, the accounts, other users' bookings or the audit logs. |
| `verify` | Checks by API: no duplicate stations or trips, the line stops in order, search results for each main route today and in two days, and a trip in every state on the live board. |

`--dry-run` (on `reset-test-data` and `reset-demo`) only writes the audit file. Before anything is deleted the counts and ids go to `.local/` (git-ignored). The smoke test runs `reset-test-data` at its end (`--keep` skips that).

Demo bookings for trips that have not left yet are made through the real admin endpoint (the admin holds the seats and issues a complimentary booking with the reason `DEMO data` for the walk-in passenger "Demo Passenger"; nothing touches the database). Only trips that have already left cannot be booked through the API, so for those the demo bookings (reference `DEMO-<trip>-<n>`, passenger `demo-passenger`) are written straight into the Booking & Seat tables. That database path is dev-only: it refuses to run unless the containers `tbs-oracle` and `tbs-mailpit` are up and the Stripe keys in `.env` are test keys. It uses the service's own keys and checks (one reservation per seat and segment, standing places within capacity), never disables a constraint, and the demo bookings have no payment or ticket.

## Documentation

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) is authoritative. Every service README states its responsibility, endpoints, environment variables and how to run it.
