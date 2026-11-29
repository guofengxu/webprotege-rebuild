-- Entity discussion threads and comments (BS-19 / P6-74).

create table entity_discussion_thread (
    thread_id   uuid primary key,
    project_id  uuid not null,
    entity_iri  text not null,
    entity_type text not null,
    status      text not null check (status in ('OPEN', 'CLOSED'))
);

create index entity_discussion_thread_project_entity
    on entity_discussion_thread (project_id, entity_iri, entity_type);

create index entity_discussion_thread_project_status
    on entity_discussion_thread (project_id, status);

create table entity_discussion_comment (
    comment_id    uuid primary key,
    thread_id     uuid not null references entity_discussion_thread (thread_id) on delete cascade,
    created_by    text not null,
    created_at    timestamptz not null,
    updated_at    timestamptz null,
    body          text not null,
    rendered_body text not null,
    position      int not null,
    unique (thread_id, position)
);
