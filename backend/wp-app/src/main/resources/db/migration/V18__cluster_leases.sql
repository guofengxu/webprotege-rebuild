-- ADR-017 §1: instance registry and per-project leases (epoch is the fence token).

create table cluster_instances (
    instance_id  text primary key,
    base_url     text not null,
    started_at   timestamptz not null default now(),
    heartbeat_at timestamptz not null default now(),
    draining     boolean not null default false
);

create table project_leases (
    project_id  uuid primary key,
    instance_id text not null,
    epoch       bigint not null check (epoch >= 1),
    acquired_at timestamptz not null,
    expires_at  timestamptz not null
);
create index project_leases_instance on project_leases (instance_id);
