-- Mail delivery queue (BS-22 / P6-83). Claim and SMTP send land in P6-87.

create table mail_deliveries (
    delivery_id      bigint generated always as identity primary key,
    idempotency_key  text not null unique,
    to_address       text not null,
    subject          text not null,
    body_html        text not null,
    status           text not null
        check (status in ('PENDING', 'SUCCEEDED', 'FAILED', 'SKIPPED')),
    attempts         integer not null default 0,
    next_attempt_at  timestamptz not null default now(),
    claim_token      uuid,
    last_error       text,
    created_at       timestamptz not null default now(),
    finished_at      timestamptz
);

create index mail_deliveries_pending_next
    on mail_deliveries (next_attempt_at)
    where status = 'PENDING';
