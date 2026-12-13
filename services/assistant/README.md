# Passenger assistant

The service exposes passenger tools, a streaming chat API, confirmation endpoints and a status endpoint. The service stores no conversation or database records. The Gateway and the assistant both verify the Keycloak token. The assistant forwards it only to existing passenger endpoints.

Configure `ASSISTANT_BASE_URL`, `ASSISTANT_MODEL` and `ASSISTANT_API_KEY` in the ignored root `.env`. See the [design](../../docs/design/ASSISTANT.md#providers-and-configuration) for the documented providers. Use the dev profile to build and start the two affected containers.

```sh
docker compose --profile dev up -d --build assistant gateway
./gradlew :services:assistant:test
node --test services/assistant/scripts/gateway-assistant.test.mjs
```

Authenticated `GET /assistant/status` reports `available`. Authenticated `POST /assistant/chat` takes JSON with a `message` and optional `history` (up to six earlier passenger strings). Consume the SSE body over fetch. The server emits status events, validated text or data cards, and a terminal done event. Status and chat errors before streaming use the Gateway error envelope. Status makes no billable call. A provider outage affects assistant requests only.

The optional `node services/assistant/scripts/live-eval.mjs` reads the configured provider key in-process and sends at most two synthetic prompts. It reports tool-call validity and timings. Use of the live provider consumes its quota. The browser panel and its interactive checks belong to Phase 3.

## Known limitations

Names of other people typed in free text may reach the provider. Local screening removes detected contact details and signed-in identity names.

## Confirmation and payment handoff

Chat emits proposal cards for seat or standing picks, whole or partial hold releases, booking cancellation and ticket email. Cards contain the exact selection, displayed terms, a human-readable summary, a single-use proposal ID and an absolute expiry after 120 seconds. Only a separate authenticated browser request to POST /assistant/proposals/confirm with JSON containing proposalId executes the stored action. POST /assistant/proposals/dismiss discards it. Expiry and claimed cards fail closed. Both endpoints have a separate per-user limit of ten attempts per minute. Proposal storage is bounded and cleared on service restart.

Confirmation rechecks ownership, availability, fare and booking state. A changed view requires another review. The original booking service retains the final transaction and race checks. A transport timeout after dispatch consumes the proposal and reports an unknown outcome. The passenger should refresh My bookings. Email confirmation reports queued or already waiting and never establishes delivery.

Requests to pay on the passenger's behalf receive a local refusal and links for their active holds. Each payment card includes the original expiry, server time, the 300-second rule and the existing payment page. Checkout still requires passenger navigation. Counter and complimentary cancellations direct the passenger to the support desk.

Arabic policy and conversational strings are in src/main/resources/knowledge/. The panel privacy note is defined there for the Phase 3 UI. English proposal summaries use code-built identifiers and terms.
