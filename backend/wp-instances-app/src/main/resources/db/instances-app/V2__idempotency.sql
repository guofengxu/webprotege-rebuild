-- Batch-write idempotency keys (P6-64). Scoped by API key, not shared across callers.
-- Retention: rows older than wp.instances.idempotency-ttl (default 24h) are deleted lazily
-- on the next keyed POST /batch (no background job).
-- response_status 0 = in-flight claim (inserted before the batch runs).
create table idempotency_keys (
    api_key_id uuid not null,
    idem_key text not null,
    request_hash text not null,
    response_status int not null,
    response_body jsonb,
    created_at timestamptz not null,
    primary key (api_key_id, idem_key)
);

create index idempotency_keys_created_at_idx on idempotency_keys (created_at);
