# API contract

`openapi.json` is the committed OpenAPI snapshot of wp-app. `OpenApiContractTest` starts the application, fetches `/v3/api-docs`, and fails unless the live document matches this file (after JSON canonicalization). Errors are RFC 9457 `ProblemDetail`.

MCP (Model Context Protocol) read-only tools are documented in [`mcp.md`](mcp.md).

Ontology projection tables for external SQL (BI / agents) are documented in [`projection.md`](projection.md).

Project webhook delivery (payload, headers, signatures, retries) is documented in [`webhook.md`](webhook.md).

Outbox → Kafka revision publishing (topic, message format, at-least-once) is documented in [`kafka.md`](kafka.md).

Instance-store HTTP service (`wp-instances-app`) authentication and ops notes are in [`instances.md`](instances.md).

Multi-instance editor deployment (two backends, nginx project hash, rolling publish) is in [`docs/ops/multi-instance.md`](../ops/multi-instance.md).

## Cluster routing errors

RFC 9457 `ProblemDetail` with a top-level `code`. Clients must not retry `PROJECT_OWNER_RESULT_UNKNOWN` as if it were a clean failure.

| Code | HTTP | Client |
|---|---|---|
| `PROJECT_OWNED_ELSEWHERE` | 503 | Another instance holds the project. Wait `Retry-After` (≥ 1s) and retry |
| `PROJECT_MOVING` | 503 | Write fence rejected the append (ownership is moving). Wait `Retry-After: 1` and retry |
| `PROJECT_OWNER_UNAVAILABLE` | 503 | Forward never left this instance. Wait `Retry-After` (remaining lease seconds, or 1) and retry |
| `PROJECT_OWNER_RESULT_UNKNOWN` | 502 | Forward was sent; no response headers. **No `Retry-After`.** The write may have committed — refresh, then redo only if missing |

## Sessions

Web login stores the servlet session in PostgreSQL (`spring_session` / `spring_session_attributes`) via Spring Session JDBC. Any application instance can authenticate the same `JSESSIONID` cookie. Sessions survive process restart.

After upgrading to this schema, every already-signed-in user must sign in once more: existing in-memory sessions are not migrated.

Cookie name, `HttpOnly`, and `SameSite` stay `JSESSIONID` / `HttpOnly` / `Lax`. CSRF remains the `XSRF-TOKEN` cookie. Bearer tokens and API keys are unchanged (database lookups, no session).

## Mail

Outbound mail is queued in `mail_deliveries` (`MailEnqueue`) and sent by `MailDispatcher` (P6-87 / BS-22). SMTP is configured only through `wp.mail.*`; `spring.mail.*` auto-configuration is disabled.

### Configuration (`wp.mail.*`)

| Property | Default | Meaning |
| --- | --- | --- |
| `enabled` | `false` | Master switch |
| `host` | — | SMTP host; blank disables sending |
| `port` | `587` | SMTP port |
| `username` | — | SMTP auth user (optional) |
| `password` | — | SMTP password from environment only; never logged or written to repository config files |
| `starttls` | `true` | Enable SMTP STARTTLS |
| `from` | — | Single envelope From |
| `link-base-url` | — | Used by business mail to build links (trailing `/` stripped) |
| `poll-interval` | `1s` | Dispatcher poll period |
| `lease` | `60s` | Claim lease; expired claims can be retried |
| `max-attempts` | `8` | Give up after this many send attempts |
| `backoff.initial` | `1s` | First retry delay |
| `backoff.max` | `1h` | Cap for exponential backoff `min(initial × 2^(attempts-1), max)` |

When `enabled=false` or `host` is empty, enqueue records `SKIPPED` (and sets `finished_at`); the send bean and dispatcher thread are not started. Outbox consumers must not block on mail being off.

### At-least-once

Each row has a single `To`. A delivery may be sent more than once if the process crashes after SMTP success but before the row is marked `SUCCEEDED`, or if the lease expires during a slow send. Failed sends retry until `max-attempts`, then become `FAILED` with `last_error`. `SKIPPED` rows are never sent. Logs and `MailProperties.toString()` omit the SMTP password.

## Generate TypeScript types

Frontend packages must not hand-write request or response types (ADR-008). Point `openapi-typescript` 7.x at this snapshot:

```bash
npx openapi-typescript docs/api/openapi.json -o schema.d.ts
```

Once `frontend/packages/api-types` exists (P3-27), generate from that package instead:

```bash
pnpm -C frontend --filter @wp/api-types run gen
```

The generator reads `../../../docs/api/openapi.json` relative to `frontend/packages/api-types`. Import `paths` and `components` from the generated module; alias models such as `EntityNode`, `ProblemDetail`, and the `Update*FrameRequest` bodies from `components["schemas"]`.

## Refresh the snapshot

After changing a controller or a public response type:

```bash
./mvnw -pl :wp-app -Dwp.openapi.update=true test -Dtest=OpenApiContractTest
```

Commit the updated `openapi.json` with the code change.
