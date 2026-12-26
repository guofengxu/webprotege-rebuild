# Instance-store HTTP API (`wp-instances-app`)

Independent Spring Boot service for the ontology instance store (ADR-013 / P6-57+). Default port **8082**. Authentication is P6-58; batch write is P6-59; read and trace are P6-60; idempotency keys and the OpenAPI snapshot are P6-64 (`instances-openapi.json`).

## Authentication

- Request header: `X-API-Key: <plaintext>`
- Keys live only in the **instance-store** database (`wp_instances`), table `api_keys`.
- The service stores **HMAC-SHA256** digests (lowercase hex) keyed by `wp.instances.api-key-pepper`. Plaintext is never persisted.
- Missing, wrong, or revoked keys → **401** on `/api/**`.
- Actuator **liveness** (`/actuator/health/liveness`) remains anonymous for orchestrators. Readiness is also anonymous so probes work; it still requires both databases.

There is **no** user login, session cookie, or editor Bearer token on this service.

### Not the editor API key

| | Editor (`wp-app` / `access`) | Instance store (`wp-instances-app`) |
|---|---|---|
| Header | `X-API-Key` | `X-API-Key` (same name, different keys) |
| Database | Editor catalog (`api_keys` next to `users`) | Instance DB (`api_keys` via app Flyway `db/instances-app`) |
| Hash | SHA-256 of plaintext (no pepper) | HMAC-SHA256 with `wp.instances.api-key-pepper` |
| Issuance | User/admin REST in the web app | Bootstrap property or ops SQL only (no management REST in this phase) |

Editor keys **cannot** call the instance service, and instance keys **cannot** call the editor.

## Single tenant

Configure exactly one ontology project:

```yaml
wp:
  instances:
    project-id: 11111111-2222-3333-4444-555555555555
```

Path `{projectId}` on `/api/v1/projects/{projectId}/...` must equal that UUID; otherwise **403** (after authentication).

Placeholder for auth checks:

```http
GET /api/v1/projects/{projectId}/ping
X-API-Key: <plaintext>
```

- Matching project + valid key → **200**
- Valid key + other project id → **403**
- No/invalid key → **401**

## Batch write

```http
POST /api/v1/projects/{projectId}/batch
X-API-Key: <plaintext>
Idempotency-Key: <optional caller-chosen key>
Content-Type: application/json
```

`{projectId}` must equal `wp.instances.project-id` (else **403** after auth). The body supplies the business clock; the server never uses `Instant.now()` as `at`.

```json
{
  "at": "2026-03-01T10:00:00Z",
  "source": "wcs",
  "ops": [
    {
      "op": "upsert",
      "iri": "http://example.org/p1",
      "classIri": "http://example.org/Pallet",
      "attributesJson": "{}"
    },
    {
      "op": "link",
      "subjectIri": "http://example.org/p1",
      "propertyIri": "http://example.org/storedAt",
      "objectIri": "http://example.org/loc1",
      "subjectClassIri": "http://example.org/Pallet",
      "objectClassIri": "http://example.org/StorageLocation"
    },
    {
      "op": "unlink",
      "subjectIri": "http://example.org/p1",
      "propertyIri": "http://example.org/storedAt",
      "objectIri": "http://example.org/loc1"
    },
    {
      "op": "retire",
      "iri": "http://example.org/p1"
    }
  ]
}
```

| Field | Notes |
|---|---|
| `at` | Required ISO-8601 instant (caller-supplied). Must not be more than `wp.instances.max-future-skew` (default **PT5M**) ahead of server UTC time → **400**. Rewriting history (`at` before the current version’s `valid_from`) → **400**; nothing from the batch is kept. |
| `source` | Optional when the API key has a non-blank `name` (used as `source`). Otherwise required and non-blank. Applied to every upsert in the batch. |
| `ops` | Array of `upsert` / `link` / `unlink` / `retire`. Max length `wp.instances.max-batch-ops` (default **1000**) → **413**. One shared `at` cannot close or re-version a row created in the **same** batch (`valid_from` must be strictly before `at`). |
| upsert `attributesJson` | JSON object of data-property values (see below); `ontology_rev` is stamped from projection rules, not from the client. |
| link | Needs `subjectClassIri` and `objectClassIri` for closed-world validation. |

Behaviour:

- The whole batch is one JDBC transaction. Any rule `Violation` → **422** with `{ "violations": [ … ] }` and **no** durable writes.
- Success → **200** with `{ "applied", "at", "ontologyRev", "source" }`.
- Projection `contract_version` mismatch or missing projection → **503** (ERROR log from `CachedRuleSource`).
- Request `Content-Length` above `wp.instances.max-request-bytes` (default **1048576** / 1 MiB) → **413**.
- Missing/invalid API key → **401**. Wrong project → **403**.
- A PostgreSQL deadlock (`40P01`) during the batch-end lock is not retried by the service; the batch fails with **5xx** and the caller may retry.

### Violation codes (422)

| Code | Meaning |
|---|---|
| `UNKNOWN_CLASS` | Written class (or a link's subject/object class) is not in the projection. |
| `UNKNOWN_PROPERTY` | Data or object property is not in the projection. |
| `DEPRECATED_CLASS` | The instance class is marked deprecated in the projection. |
| `DOMAIN_MISMATCH` | Instance (or link subject) class is outside a declared named-class domain. |
| `RANGE_MISMATCH` | Link object class is outside a declared named-class range. |
| `DATATYPE_MISMATCH` | A data-property value is not a scalar, or its JSON kind does not match a non-enumerated datatype range; also used when `attributesJson` is not a JSON object. |
| `MIN_CARDINALITY` | Too few values for a required / min-cardinality restriction (or `some`). |
| `MAX_CARDINALITY` | Too many values for a max-cardinality restriction or a functional property. |
| `NOT_IN_ENUMERATION` | Value or individual is outside a closed enumeration (property, datatype, or class). |

### `attributesJson` values

- A JSON **array** is multiple values; each element must be a scalar (string, number, or boolean). Nested arrays, objects, and `null` elements are `DATATYPE_MISMATCH`.
- A property absent from the object, or present with JSON `null`, counts as **zero** values. `null` no longer yields `DATATYPE_MISMATCH` when a datatype range is declared (behaviour change).
- Numeric XSD types (`xsd:int`, `xsd:long`, `xsd:double`, `xsd:float`, and the other integer family types in ADR-016 §5) accept JSON numbers. Facets / range bounds are not checked.
- When the range datatype has enumeration rows, a bad value is `NOT_IN_ENUMERATION` only — not `DATATYPE_MISMATCH`.

### Object-property constraints

Object-property required / cardinality / functional checks run at **batch end**, after the writes, inside the same transaction. Every **touched** subject is fully checked against all applicable **object-property** constraints (not only the property in this op). Subjects touched only by `link` / `unlink` / incoming-link effects are not re-checked against stored `attributes`. Create an instance and its required links in the **same** batch; otherwise a min-cardinality restriction fails. Single-op methods on `ValidatingInstanceWriter` (`upsert`, `link`, …) wrap one operation as a batch and therefore run the same batch-end check. `InstanceStore` primitives themselves do not validate.

How this closed-world gate differs from OWL open-world reasoning is tabulated in `docs/api/projection.md` (How the instance store uses projection tables); this page does not repeat that table.

### Idempotency-Key

`Idempotency-Key` is optional. Omit it (or send a blank value) and behaviour is unchanged from P6-59: every request is executed, and nothing is stored in `idempotency_keys`.

When the header is present (1–256 printable characters, after trim):

| Condition | Result |
|---|---|
| Same API key + same key + same fingerprint (URI + NUL + raw body SHA-256) | **Replay** the first response (status + JSON). The batch is **not** applied again. |
| Same API key + same key + different fingerprint | **409** `{ "error": "idempotency key reused with a different request" }`; second write is not applied. |
| Same API key + same key while the first request is still in flight (`response_status = 0`) | **409** `{ "error": "idempotency key is already in progress" }`; second write is not applied. |
| Same key string on a **different** API key | Independent; both execute (keys are isolated by `api_key_id`). |
| Invalid key (empty after trim is treated as absent; longer than 256 or containing control characters) | **400** |

Request fingerprint is SHA-256 (lowercase hex) of the request URI, a NUL byte, then the raw HTTP body as received. JSON whitespace therefore counts. The service **claims** the key (insert, `response_status = 0`) before applying the batch. A concurrent retry with a different fingerprint, or the same fingerprint while the claim is still in flight, gets **409** and does not write. A 5xx response is not stored; the claim is deleted so the client may retry.

Rows live in the instance-store table `idempotency_keys` (app Flyway **V2**). Retention is `wp.instances.idempotency-ttl` (default **PT24H**). Expired rows are deleted **lazily** on the next keyed `POST /batch` (no sweeper thread). After expiry, the key may be reused with a different body.

Application-level rate limiting is out of scope (document reverse-proxy limits in P6-61).

## Read and trace

All three routes require a valid `X-API-Key`. `{projectId}` must equal `wp.instances.project-id` (else **403** after auth). Queries are read-only; they do not call `Instant.now()` as `asOf`.

### Get one instance

```http
GET /api/v1/projects/{projectId}/instances?iri=http%3A%2F%2Fexample.org%2Fp1&asOf=2026-03-01T11:00:00Z
X-API-Key: <plaintext>
```

`iri` and `asOf` are required query parameters. The IRI is **not** a path segment: OWL IRIs contain `/` and often `#`, which HTTP clients and Tomcat cannot round-trip in an origin-form path (P6-60). `asOf` is an ISO-8601 instant. Validity is the half-open interval `[valid_from, valid_to)` used by `InstanceStore.find`.

```json
{
  "iri": "http://example.org/p1",
  "classIri": "http://example.org/Pallet",
  "attributesJson": "{}",
  "source": "wcs",
  "ontologyRev": 42
}
```

| Condition | Status |
|---|---|
| Matching project, version exists at `asOf` | **200** + `InstanceRecord` |
| No version at `asOf` (never written, or already retired) | **404** |
| Wrong `{projectId}` | **403** |
| Missing/invalid API key | **401** |
| Missing `asOf` | **400** |

### Reachable (bounded hops)

```http
POST /api/v1/projects/{projectId}/trace/reachable
X-API-Key: <plaintext>
Content-Type: application/json
```

```json
{
  "startIri": "http://example.org/p1",
  "propertyIris": ["http://example.org/storedAt"],
  "direction": "FORWARD",
  "maxHops": 2,
  "asOf": "2026-03-01T11:00:00Z"
}
```

`direction` is `FORWARD` (subject → object) or `BACKWARD`. `maxHops` must be ≥ 1 and ≤ `wp.instances.max-trace-hops` (default **5**). Success: **200** `{ "iris": [ "…" ] }` (distinct reachable IRIs, not including the start). Over the hop cap, missing required fields, or `maxHops < 1` → **400**.

### Follow a fixed path

```http
POST /api/v1/projects/{projectId}/trace/follow
X-API-Key: <plaintext>
Content-Type: application/json
```

```json
{
  "startIri": "http://example.org/batch1",
  "path": [
    { "propertyIri": "http://example.org/contains", "direction": "FORWARD" },
    { "propertyIri": "http://example.org/locatedIn", "direction": "FORWARD" },
    { "propertyIri": "http://example.org/partOf", "direction": "FORWARD" }
  ],
  "asOf": "2026-03-01T11:00:00Z"
}
```

`path` length must be ≤ `wp.instances.max-trace-path-length` (default **8**). An empty `path` returns the start IRI as the only path (same as `TraceQueries.follow`). Success: **200** `{ "paths": [ ["start", "hop1", "hop2"] ] }`. Over the length cap or missing required fields → **400**.

## Creating the first key (bootstrap)

Set both pepper and a one-time bootstrap plaintext (env vars preferred):

```bash
export WP_INSTANCES_API_KEY_PEPPER='…long random…'
export WP_INSTANCES_BOOTSTRAP_API_KEY='…long random plaintext…'
```

On startup, if `api_keys` has **no** row with `revoked_at is null`, the service inserts one named `bootstrap` with the hashed plaintext. If an active key already exists, bootstrap is skipped.

After the first successful start in a real environment, **clear** `WP_INSTANCES_BOOTSTRAP_API_KEY` / `wp.instances.bootstrap-api-key` so the plaintext is not left in process config.

## Ops: rotate or revoke via SQL

Connect to the instance-store database (not the editor catalog).

### Hash algorithm

`key_hash` = lowercase hex of `HMAC-SHA256(key = UTF-8(pepper), message = UTF-8(plaintext))`.

Compute outside the database (OpenSSL example; replace pepper and plaintext):

```bash
printf '%s' 'PLAINTEXT' | openssl dgst -sha256 -hmac 'PEPPER' | awk '{print $2}'
```

### Insert a new key

```sql
insert into api_keys (id, name, key_hash, created_at, revoked_at)
values (
  gen_random_uuid(),
  'ops-rotation',
  '<64-char lowercase hex from above>',
  now(),
  null
);
```

### Revoke a key

```sql
update api_keys
set revoked_at = now()
where id = '<key-uuid>'
  and revoked_at is null;
```

Revoked keys fail authentication immediately (no session cache).

## Configuration reference

| Property | Env | Required | Notes |
|---|---|---|---|
| `wp.instances.project-id` | `WP_INSTANCES_PROJECT_ID` | yes | Single allowed project UUID |
| `wp.instances.api-key-pepper` | `WP_INSTANCES_API_KEY_PEPPER` | yes | HMAC key; changing it invalidates all hashes |
| `wp.instances.bootstrap-api-key` | `WP_INSTANCES_BOOTSTRAP_API_KEY` | no | Inserts only when no active key |
| `wp.instances.max-batch-ops` | `WP_INSTANCES_MAX_BATCH_OPS` | no | Default `1000`; excess → 413 |
| `wp.instances.max-request-bytes` | `WP_INSTANCES_MAX_REQUEST_BYTES` | no | Default `1048576`; excess Content-Length → 413 |
| `wp.instances.max-future-skew` | `WP_INSTANCES_MAX_FUTURE_SKEW` | no | Default `PT5M`; farther future `at` → 400 |
| `wp.instances.max-trace-hops` | `WP_INSTANCES_MAX_TRACE_HOPS` | no | Default `5`; larger `maxHops` → 400 |
| `wp.instances.max-trace-path-length` | `WP_INSTANCES_MAX_TRACE_PATH_LENGTH` | no | Default `8`; longer `path` → 400 |
| `wp.instances.idempotency-ttl` | `WP_INSTANCES_IDEMPOTENCY_TTL` | no | Default `PT24H`; lazy delete of `idempotency_keys` |
| `wp.instances.datasource.*` | `WP_INSTANCES_DATASOURCE_*` | yes | Instance DB |
| `wp.projection.datasource.*` | `WP_PROJECTION_DATASOURCE_*` | yes | Read-only projection DB |

## Logging

Application logs may mention key **ids** and names. They must not echo full API key plaintext or the pepper.
