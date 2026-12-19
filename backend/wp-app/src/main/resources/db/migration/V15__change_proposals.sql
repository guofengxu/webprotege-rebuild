-- MCP change proposals (ADR-015 / P8-01). api_key_id has no FK: key revocation is a hard
-- delete and the id must remain for P8-02.

create table change_proposal (
    proposal_id   uuid primary key,
    project_id    uuid not null references projects,
    proposer_id   text not null,
    api_key_id    uuid null,
    tool          text not null,
    arguments     jsonb not null,
    summary       text not null,
    description   text not null default '',
    base_revision bigint not null,
    status        text not null check (status in ('PENDING', 'EXECUTING', 'APPLIED', 'FAILED', 'REJECTED')),
    created_at    timestamptz not null default now(),
    expires_at    timestamptz not null,
    claimed_at    timestamptz null,
    decided_by    text null,
    decided_at    timestamptz null,
    rev_no        bigint null,
    failure_code  text null
);

create index change_proposal_project_status_created
    on change_proposal (project_id, status, created_at desc);

create index change_proposal_proposer_project_status
    on change_proposal (proposer_id, project_id, status);

create index change_proposal_proposer_created
    on change_proposal (proposer_id, created_at);
