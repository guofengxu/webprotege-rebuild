-- ADR-016 §3: class restrictions, functional properties, and enumeration members.

create table projection.class_restrictions (
    project_id    uuid not null,
    class_iri     text not null,
    property_iri  text not null,
    property_kind text not null check (property_kind in ('OBJECT_PROPERTY', 'DATA_PROPERTY')),
    min_count     integer check (min_count >= 1),
    max_count     integer check (max_count >= 0),
    filler_iri    text,
    check (min_count is not null or max_count is not null)
);
create index class_restrictions_class on projection.class_restrictions (project_id, class_iri);

create table projection.functional_properties (
    project_id    uuid not null,
    property_iri  text not null,
    property_kind text not null check (property_kind in ('OBJECT_PROPERTY', 'DATA_PROPERTY')),
    primary key (project_id, property_iri, property_kind)
);

create table projection.enumeration_members (
    project_id     uuid not null,
    owner_iri      text not null,
    owner_kind     text not null check (owner_kind in ('CLASS', 'DATA_PROPERTY', 'DATATYPE')),
    enumeration_no integer not null check (enumeration_no >= 1),
    member_kind    text not null check (member_kind in ('INDIVIDUAL', 'LITERAL')),
    member         text not null,
    datatype_iri   text
);
create index enumeration_members_owner on projection.enumeration_members (project_id, owner_iri);
