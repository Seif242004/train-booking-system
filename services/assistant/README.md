# Passenger assistant

The service exposes passenger tools, a streaming chat API, confirmation endpoints and a status endpoint. The service stores no conversation or database records. The Gateway and the assistant both verify the Keycloak token. The assistant forwards it only to existing passenger endpoints.

Configure `ASSISTANT_BASE_URL`, `ASSISTANT_MODEL` and `ASSISTANT_API_KEY` in the ignored root `.env`. See the [design](../../docs/design/ASSISTANT.md#providers-and-configuration) for the documented providers. Use the dev profile to build and start the two affected containers.

```sh
docker compose --profile dev up -d --build assistant gateway
./gradlew :services:assistant:test
node --test services/assistant/scripts/gateway-assistant.test.mjs
```

Authenticated `GET /assistant/status` reports `available`. Authenticated `POST /assistant/chat` takes JSON with a `message` and optional `history` (up to six earlier passenger strings). Consume the SSE body over fetch. The server emits status events, validated text or data cards, and a terminal done event. Status and chat errors before streaming use the Gateway error envelope. Status makes no billable call. A provider outage affects assistant requests only.

The optional `node services/assistant/scripts/live-eval.mjs` reads the configured provider key in-process and sends at most two synthetic prompts. It reports tool-call validity and timings. `node services/assistant/scripts/phase3-latency.mjs en` (or `ar`) measures ten live questions through the Gateway: time, time to the first card or text, and model calls per question. It starts its own copy of the service, so it needs `./gradlew :services:assistant:bootJar` first. Use of the live provider consumes its quota.

## Web panel

The panel lives in `frontend/src/assistant/` and is mounted once, in the page shell, for signed-in users only. The launcher asks `GET /assistant/status` once per sign-in and shows "Assistant unavailable right now." when the service is stopped or has no key; every other page works without it. A crash inside the panel stays inside its own error boundary.

The panel draws typed events, never the model's words, for prices, times and booking states. Links are ordinary links that only the passenger follows. The chat is kept in the tab's `sessionStorage` under the user's subject, without proposal ids and without messages that look like contact details or passwords. New chat, sign-out and another user remove it. The control texts are in `copy.ts` (English and Arabic).

## Known limitations

- Names of other people typed in free text may reach the provider. Local screening removes detected contact details and signed-in identity names.
- One replica only. Quotas and open confirmation cards are in memory, so a second replica would not know them.
- Proposals are memory-only. A restart loses the open cards (the passenger asks again) and resets the quotas. Bookings and holds are not affected.
- Budgets are shared by all users: with the defaults, 12 model calls per minute and 250,000 tokens per day. When they are used up, questions that need the model answer "unavailable" until the minute or the UTC day is over.
- The station catalogue is in English. Arabic names work through the list `stations.ar` in `locale.properties`; a new station needs an entry there.
- Arabic policy answers are written by the model from the FAQ excerpts and can mix up neighbouring rules (for example complimentary and card bookings). An answer with an English sentence in it is replaced by the Arabic FAQ text. Prices, times and states always come from cards.
- A page that is open behind the panel is not reloaded by a confirmed card: after a cancellation in the chat, My bookings shows it when it is opened or refreshed.
- After a failed connection the Gateway reports the assistant as unavailable for 15 seconds before it tries again.
- Answers depend on a hosted model: their speed varies and a question may need to be asked again in other words.

## Confirmation and payment handoff

Chat emits proposal cards for seat or standing picks, whole or partial hold releases, booking cancellation and ticket email. Cards contain the exact selection, displayed terms, a human-readable summary, a single-use proposal ID and an absolute expiry after 120 seconds. Only a separate authenticated browser request to POST /assistant/proposals/confirm with JSON containing proposalId executes the stored action. POST /assistant/proposals/dismiss discards it. Expiry and claimed cards fail closed. Both endpoints have a separate per-user limit of ten attempts per minute. Proposal storage is bounded and cleared on service restart.

Confirmation rechecks ownership, availability, fare and booking state. A changed view requires another review. The original booking service retains the final transaction and race checks. A transport timeout after dispatch consumes the proposal and reports an unknown outcome. The passenger should refresh My bookings. Email confirmation reports queued or already waiting and never establishes delivery.

Requests to pay on the passenger's behalf receive a local refusal and links for their active holds. Each payment card includes the original expiry, server time, the 300-second rule and the existing payment page. Checkout still requires passenger navigation. Counter and complimentary cancellations direct the passenger to the support desk.

Arabic policy and conversational strings are in src/main/resources/knowledge/. The panel has its own copy of the control texts and the privacy note in `frontend/src/assistant/copy.ts`. English proposal summaries use code-built identifiers and terms.
