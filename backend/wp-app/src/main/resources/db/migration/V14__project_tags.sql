-- Project tag catalogue and explicit entity tags (BS-23 / P6-92).
-- criteria is stored as jsonb and not evaluated in this card.

create table project_tag (
    tag_id           uuid primary key,
    project_id       uuid not null references projects,
    label            text not null check (label <> ''),
    description      text not null default '',
    color            text,
    background_color text,
    criteria         jsonb not null default '[]',
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    unique (project_id, label)
);

create index project_tag_project on project_tag (project_id);

-- entity_tag.tag_id is not a foreign key: catalogue replace deletes and re-inserts
-- definitions while keeping explicit rows for retained tag ids (BS-23).
create table entity_tag (
    project_id  uuid not null references projects,
    entity_iri  text not null,
    entity_type text not null
        check (entity_type in (
            'Class',
            'ObjectProperty',
            'DataProperty',
            'AnnotationProperty',
            'NamedIndividual',
            'Datatype'
        )),
    tag_id      uuid not null,
    created_at  timestamptz not null default now(),
    primary key (project_id, entity_iri, entity_type, tag_id)
);

create index entity_tag_project_tag on entity_tag (project_id, tag_id);

create index entity_tag_project_entity on entity_tag (project_id, entity_iri, entity_type);
