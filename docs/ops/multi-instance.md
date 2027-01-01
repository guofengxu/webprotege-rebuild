# Multi-instance editor operations

How to run two wp-app backends behind nginx with project-hash routing (ADR-017). API error codes are listed in [`docs/api/README.md`](../api/README.md). The instance-store service is unchanged; see [`instances.md`](instances.md).

Single-instance `docker compose -f compose.yaml up` needs **no cluster settings**. `wp.cluster.enabled` defaults to `false`.

## Topology

```
browser / MCP client
        │
        ▼
   frontend (nginx)     hash $wp_project consistent → backend | backend-2
        │
        ├── backend      data volume wp-app-data
        └── backend-2    data volume wp-app-data-2
                │
                ▼
            postgres     shared catalog (leases, sessions, revisions)
```

- **Lease.** Only the instance that holds a valid `project_leases` row may load that project's runtime and commit revisions (write fence). Heartbeats live in `cluster_instances`.
- **Hash.** nginx extracts a project UUID from `/api/projects/{id}/…` and `/api/admin/projections/{id}/…` and consistently hashes it. Other `/api/` paths and `/mcp` have an empty hash key.
- **Forward.** If the hashed instance is not the holder, `ProjectRoutingFilter` / `McpRoutingFilter` forward at most **one hop** (`X-WP-Cluster-Hop`) to `wp.cluster.advertised-url`. The holder authenticates. Forwarding is unsigned: backends must sit on an **internal network**.

Empty hash keys (login, project list, `/mcp`, …) were measured on `nginx:alpine` with `hash $wp_project consistent` and two servers: they **round-robin**. A given project UUID always lands on the same upstream. Application forwarding still corrects a miss, so a single `upstream wp_backends` is enough.

## Local Compose

Build the jar and Web dist on the host first (same as single-instance):

```bash
./mvnw -pl :wp-app,:wp-instances-app -am -DskipTests package
pnpm -C frontend --filter wp-web run build
docker compose -f compose.yaml -f compose.cluster.yaml up --build
```

Gateway: `http://127.0.0.1:8080`. Direct backends (diagnostics only): `127.0.0.1:8081` (`backend`), `127.0.0.1:8083` (`backend-2`).

```bash
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/actuator/health/readiness
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8083/actuator/health/readiness
```

Both must print `200` before sending traffic.

Development-only bootstrap credentials come from `WP_BOOTSTRAP_ADMIN_*` (Compose defaults are local-only). Do not commit real passwords.

## Configuration

### `wp.cluster.*`

Bound from `ClusterProperties`. All durations must be positive. When `enabled=true`, startup fails unless `advertised-url` is a URI and `renew-interval × 2 < lease-ttl − fence-margin`.

| Property | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Cluster mode. Compose overlay sets `WP_CLUSTER_ENABLED=true` |
| `advertised-url` | — | Required when enabled: internal URL other instances use to forward (`WP_CLUSTER_ADVERTISED_URL=http://<service>:8080`) |
| `lease-ttl` | `30s` | Lease length and heartbeat freshness window |
| `renew-interval` | `10s` | Batch renew + heartbeat period |
| `fence-margin` | `5s` | Local validity ends this much before database `expires_at` |
| `drain-delay` | `5s` | Wait after marking `draining` so the gateway can drop the instance |
| `forward-connect-timeout` | `2s` | Connect timeout for one-hop forward |
| `forward-response-timeout` | `120s` | Non-stream wait for response headers |
| `stream-idle-timeout` | `60s` | SSE / long-poll idle abort (event heartbeat is 25s) |

### `wp.runtime.detached-*`

Detached runtimes used by background consumers on non-owned projects (`ProjectReadAccess`). Both must be positive.

| Property | Default | Meaning |
|---|---|---|
| `detached-max` | `2` | Max detached runtimes in the side cache |
| `detached-idle` | `2m` | Idle eviction of a detached runtime |

Owned-runtime limits (`idle-timeout`, `max-loaded`, `snapshot-every`) are unchanged.

## Deployment requirements

1. **Exclusive `wp.data-dir`.** Each process takes `${wp.data-dir}/.instance.lock`. Sharing a volume (or overlapping locks in one JVM) aborts startup: `数据目录已被另一个进程使用，每个实例必须使用独占的 wp.data-dir`. The overlay gives `backend-2` volume `wp-app-data-2`.
2. **Reachable `advertised-url`.** Instances must be able to HTTP-call each other on that URL.
3. **Gateway headers.** nginx **clears** `X-WP-Cluster-Hop` and **overwrites** `X-Forwarded-For` with `$remote_addr` (does not append). Without that, a client can suppress forwarding or spoof the forwarded-for chain.
4. **Internal network only.** Hop forwarding is not signed and is not mTLS.
5. **`wp.migrate.package` on one instance.** Two processes with the same package will race; the loser fails with `另一个实例正在导入迁移包`. Leave it unset on the other instance.
6. **Database connections.** Plan `instances × Hikari maximum-pool-size + 1 LISTEN connection per instance`. This repo does not set `spring.datasource.hikari.maximum-pool-size` (HikariCP default **10**), so two backends need about **22** Postgres slots plus `postgres` itself and `wp-instances-app`.

## Rolling publish

Replace one named service at a time. `up --build` SIGTERMs that service’s previous container (drain) and starts the new image; the other backend keeps serving. Do not stop both holders of in-use projects together. The overlay sets `stop_grace_period: 40s` so Compose waits longer than `timeout-per-shutdown-phase` (30s) plus `drain-delay` (5s); the default 10s would SIGKILL mid-drain.

```bash
# Recreate backend; wait until the new process is ready.
docker compose -f compose.yaml -f compose.cluster.yaml up -d --no-deps --build backend
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/actuator/health/readiness

# Then recreate backend-2 (host port 8083).
docker compose -f compose.yaml -f compose.cluster.yaml up -d --no-deps --build backend-2
curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8083/actuator/health/readiness
```

SIGTERM drain order: mark `draining` (readiness DOWN) → wait `drain-delay` → `ProjectOwnershipLost` → release leases → delete this row in `cluster_instances`. To take a node out without replacing it: `docker compose -f compose.yaml -f compose.cluster.yaml stop backend` (same 40s grace).

Expected while ownership moves:

| Symptom | Why | Client |
|---|---|---|
| SSE `resync` | New holder has an empty ring buffer (BS-11) | Reconnect with `Last-Event-ID` / `after` and reload |
| `404 UPLOAD_NOT_FOUND` on merge | Staging is local to the old holder | Upload again |
| First search slower | Lucene is per data-dir; rebuild if index revision ≠ head | Wait; do not share search directories |
| `503 PROJECT_MOVING` or `409 CONCURRENT_APPEND` | Fence or WP-5 during the hand-off | Retry after `Retry-After` (or 1s) |

Error codes (RFC 9457 `code` on `ProblemDetail`):

| Code | HTTP | When | Client |
|---|---|---|---|
| `PROJECT_OWNED_ELSEWHERE` | 503 | This instance is not the holder and did not forward | Wait `Retry-After` (≥ 1s) and retry; the gateway hash should hit the holder |
| `PROJECT_MOVING` | 503 | Write fence (or a draining/corrupted runtime) rejected the append | Wait `Retry-After: 1` and retry |
| `PROJECT_OWNER_UNAVAILABLE` | 503 | Forward connect failed; request never left | Wait `Retry-After` (remaining lease seconds, or 1) and retry |
| `PROJECT_OWNER_RESULT_UNKNOWN` | 502 | Request was sent; no response headers (timeout or drop). **No `Retry-After`.** The write **may have committed** | Refresh the entity/revision; redo only if it is missing |

## Failure handling

Crash (kill / host failure) does **not** release the lease. The next authenticated request that needs the project preempts after `expires_at` (at most `lease-ttl`) and then loads. Takeover time ≈ **remaining lease + load** (`wp.runtime.load`).

P10-01 PoC ([`docs/perf/multi-instance-poc-2026-12-26.md`](../perf/multi-instance-poc-2026-12-26.md)) used `lease-ttl=6s` and measured time to the first successful write on the survivor:

| Project | Takeover | Load mean | Budget (`ttl + load + 2s`) |
|---|---|---|---|
| warehouse-sample | 0.076 s | 0.018 s | 8.018 s |
| synthetic ~50k axioms | 4.777 s | 2.381 s | 10.380 s |

With the default `lease-ttl=30s`, expect up to about **30s + load** (a few seconds for a 50k-axiom project on the PoC machine).

### Lookup queries

```bash
docker compose -f compose.yaml -f compose.cluster.yaml exec -T postgres \
  psql -U wp -d wp -c "select instance_id, base_url, started_at, heartbeat_at, draining, now() - heartbeat_at as heartbeat_age from cluster_instances order by heartbeat_at desc;"

docker compose -f compose.yaml -f compose.cluster.yaml exec -T postgres \
  psql -U wp -d wp -c "select l.project_id, l.instance_id, l.epoch, l.acquired_at, l.expires_at, l.expires_at > now() as valid, c.base_url, c.draining, c.heartbeat_at from project_leases l left join cluster_instances c on c.instance_id = l.instance_id order by l.expires_at desc;"
```

A crashed holder keeps a `project_leases` row until `expires_at`; its `cluster_instances` row lingers until startup GC (`heartbeat_at` older than `10 × lease-ttl`) or a clean stop. `draining=true` means a rolling stop is in progress; readiness is already DOWN.

Confirm takeover by killing the holder (`docker compose … kill backend`) then repeating a project-scoped request until `project_leases.instance_id` is the survivor and readiness on that host is 200.

### Metrics

Anonymous `GET /actuator/health/liveness` and `/actuator/health/readiness` (no details). `GET /actuator/metrics/**` is **system-admin only**. Prefix `wp.cluster.*` is registered only when clustering is on.

| Name | Type | Meaning |
|---|---|---|
| `wp.cluster.leases.held` | gauge | Projects this process currently holds |
| `wp.cluster.lease.acquire` | counter `result=acquired\|elsewhere` | Preempt outcome |
| `wp.cluster.lease.renew` | timer | Batch renew duration |
| `wp.cluster.lease.renew.failures` | counter | Renew statement failed |
| `wp.cluster.lease.release.failures` | counter | Release statement failed (lease expires naturally) |
| `wp.cluster.lease.lost` | counter `reason=` `RENEW_MISSING` / `LOCAL_EXPIRED` / `FENCED` / `DRAIN` | Ownership dropped |
| `wp.cluster.fence.rejected` | counter | Write fence denied an append |
| `wp.cluster.forward` | timer `outcome=ok\|unavailable\|unknown\|aborted\|idle_timeout` | One-hop forward |
| `wp.cluster.forward.active` | gauge | In-flight forwarded streams |
| `wp.cluster.mcp.unrouted` | counter `reason=` | `/mcp` handled locally (no project id, batch, …) |
| `wp.cluster.drain` | timer | Drain duration on stop |
| `wp.cluster.drain.unreleased` | counter | Leases still held after shutdown timeout |
| `wp.cluster.broadcast.sent` / `.received` | counter `type=` | `LISTEN`/`NOTIFY` messages |
| `wp.cluster.broadcast.send.failures` | counter | `NOTIFY` failed |
| `wp.cluster.broadcast.reconnects` | counter | Dedicated LISTEN connection reconnected |
| `wp.cluster.broadcast.handler.errors` | counter | One notification handler threw |
| `wp.runtime.load` | timer | Time to load an owned runtime (takeover budget) |
| `wp.runtime.detached.load` / `.reload` / `.retry_later` | timer / counters | Background detached runtimes |

Watch `wp.cluster.forward` `unknown`/`aborted` for stuck hops, `lease.lost` during unexpected failover, and `drain.unreleased` after a stop that exceeded `spring.lifecycle.timeout-per-shutdown-phase` (30s).

## Upgrade notes

- **Sessions** are in PostgreSQL (`spring_session`). After the P10-05 schema, every already signed-in user must sign in once more. Cookie name stays `JSESSIONID`. Details: [`docs/api/README.md`](../api/README.md) “Sessions”.
- **Single instance:** omit `compose.cluster.yaml`. No `WP_CLUSTER_*` variables are required.
