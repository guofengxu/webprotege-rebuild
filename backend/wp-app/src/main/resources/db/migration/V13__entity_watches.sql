-- Entity watches (BS-21 / P6-84). Matching and REST land in later cards.

create table entity_watch (
    project_id   uuid not null references projects,
    user_id      text not null references users,
    entity_iri   text not null,
    entity_type  text not null
        check (entity_type in (
            'Class',
            'ObjectProperty',
            'DataProperty',
            'AnnotationProperty',
            'NamedIndividual',
            'Datatype'
        )),
    watch_type   text not null check (watch_type in ('ENTITY', 'BRANCH')),
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    primary key (project_id, user_id, entity_iri, entity_type)
);

create index entity_watch_project_entity
    on entity_watch (project_id, entity_iri, entity_type);

create index entity_watch_project_user
    on entity_watch (project_id, user_id);
