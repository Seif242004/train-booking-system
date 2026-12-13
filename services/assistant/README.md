# Passenger assistant

Phase 1 exposes read-only passenger tools, a streaming chat API and a status endpoint. The service stores no conversation or database records. The Gateway and the assistant both verify the Keycloak token. The assistant forwards it only to existing passenger endpoints.

Configure `ASSISTANT_BASE_URL`, `ASSISTANT_MODEL` and `ASSISTANT_API_KEY` in the ignored root `.env`. See the [design](../../docs/design/ASSISTANT.md#providers-and-configuration) for the documented providers. Use the dev profile to build and start the two affected containers.

```sh
docker compose --profile dev up -d --build assistant gateway
./gradlew :services:assistant:test
node --test services/assistant/scripts/gateway-assistant.test.mjs
```

Authenticated `GET /assistant/status` reports `available`. Authenticated `POST /assistant/chat` takes JSON with a `message` and optional `history` (up to six earlier passenger strings). Consume the SSE body over fetch. The server emits status events, validated text or data cards, and a terminal done event. Status and chat errors before streaming use the Gateway error envelope. Status makes no billable call. A provider outage affects assistant requests only.

The optional `node services/assistant/scripts/live-eval.mjs` reads the configured provider key in-process and sends at most two synthetic prompts. It reports tool-call validity and timings. Use of the live provider consumes its quota. Browser confirmation, checkout handoff and the panel are later phases.

## Known limitations

Names of other people typed in free text may reach the provider. Local screening removes detected contact details and signed-in identity names.
