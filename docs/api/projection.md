# Ontology projection tables (SQL access)

Derived, rebuildable tables for BI tools and AI agents (ADR-013). They mirror a subset of the in-memory ontology and are **not** the source of truth — the revision log is.

## Enable

Set `wp.projection.enabled=true` (default `false`). When enabled, the outbox consumer keeps tables up to date. On first run after enabling, every project that already has revisions gets a full rebuild, at most one project per outbox batch (P6-12).

## Consistency

- Projection is **eventually consistent**. Trust `projection.project_state.rev_no` against the project's revision head.
- Tables are **read-only** for external clients. The application writes under a per-project advisory lock; revision numbers only move forward.
- A full rebuild may replace every row for a project at any time. Do not rely on physical row order, and do not hold long-running transactions against these tables.

## Schema (`V5__projection_schema.sql`, `V9__projection_contract_version.sql`, `V17__projection_constraints.sql`)

Schema name: `projection`.

### `project_state`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` PK | Project id |
| `rev_no` | `bigint` | Last applied revision number |
| `rebuilt_at` | `timestamptz` | Last full rebuild time |
| `updated_at` | `timestamptz` | Last write (full or incremental) |
| `contract_version` | `integer` not null | Projection contract version for consumers (see below); default / current value `1` |

### Contract version

`project_state.contract_version` is the version of the column set that the instance store (and other projection consumers) depend on. The editor writes the current value from `ProjectionContract.VERSION` on every full rebuild and incremental update; existing rows receive `1` via the V9 column default.

**Current value:** `1`.

**When to bump:**

- Must increment (and update `wp-instances` expected version in lockstep) for breaking changes: dropped columns, changed column meaning, changed `entity_type` / `hierarchy` / `range_kind` enum values, or other shape changes that make old readers wrong.
- Need not increment for non-breaking additive columns that older readers can ignore.

Consumers should refuse to load rules when the stored version does not match their expected version, rather than silently reading an incompatible projection shape.

### `entities`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `iri` | `text` | Entity IRI |
| `entity_type` | `text` | One of `CLASS`, `OBJECT_PROPERTY`, `DATA_PROPERTY`, `ANNOTATION_PROPERTY`, `NAMED_INDIVIDUAL`, `DATATYPE` |
| `deprecated` | `boolean` | Whether the entity is deprecated |

Primary key: `(project_id, iri, entity_type)`.

### `labels`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `iri` | `text` | Subject entity IRI |
| `property_iri` | `text` | Annotation property IRI (e.g. `rdfs:label`) |
| `lang` | `text` | Language tag; empty string when none |
| `value` | `text` | Literal value |

Indexes: `(project_id, iri)`, `(project_id, lower(value) text_pattern_ops)`.

### `hierarchy_edges`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `hierarchy` | `text` | One of `CLASS`, `OBJECT_PROPERTY`, `DATA_PROPERTY`, `ANNOTATION_PROPERTY` |
| `child_iri` | `text` | Child entity IRI |
| `parent_iri` | `text` | Parent entity IRI |

Primary key: `(project_id, hierarchy, child_iri, parent_iri)`. Index on `(project_id, hierarchy, parent_iri)`.

### `property_domains`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `property_iri` | `text` | Property IRI |
| `class_iri` | `text` | Declared domain class IRI |

Primary key: `(project_id, property_iri, class_iri)`.

### `property_ranges`

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `property_iri` | `text` | Property IRI |
| `range_iri` | `text` | Declared range IRI |
| `range_kind` | `text` | `CLASS` or `DATATYPE` |

Primary key: `(project_id, property_iri, range_iri)`.

### `class_restrictions`

Cardinality restrictions declared as `SubClassOf` of a named class (ADR-016 §3). One row per matching axiom (identical rows are de-duplicated); `exactly n` is a single row with `min_count = max_count = n`.

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `class_iri` | `text` | Named class that carries the restriction |
| `property_iri` | `text` | Named property in the restriction |
| `property_kind` | `text` | `OBJECT_PROPERTY` or `DATA_PROPERTY` |
| `min_count` | `integer` | Minimum cardinality when present (`>= 1`); null when the axiom only states a maximum |
| `max_count` | `integer` | Maximum cardinality when present (`>= 0`); null when the axiom only states a minimum |
| `filler_iri` | `text` | Named class or datatype filler; null when the filler is omitted, `owl:Thing`, or `rdfs:Literal` |

Check: `min_count is not null or max_count is not null`. Index: `(project_id, class_iri)`. Incremental updates delete by `class_iri`.

### `functional_properties`

Properties declared functional (`FunctionalObjectProperty` / `FunctionalDataProperty`). Implies `max = 1` for any subject.

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `property_iri` | `text` | Named property IRI |
| `property_kind` | `text` | `OBJECT_PROPERTY` or `DATA_PROPERTY` |

Primary key: `(project_id, property_iri, property_kind)`. Incremental updates delete by `property_iri`.

### `enumeration_members`

Members of enumeration axioms (ADR-016 §3). `enumeration_no` is the 1-based, stable index of each enumeration axiom for one owner (`owner_iri` + `owner_kind`), assigned after sorting members, so the instance store can intersect multiple enumerations on the same owner.

| Column | Type | Meaning |
|---|---|---|
| `project_id` | `uuid` | Project id |
| `owner_iri` | `text` | Class, data property, or datatype IRI that owns the enumeration |
| `owner_kind` | `text` | `CLASS`, `DATA_PROPERTY`, or `DATATYPE` |
| `enumeration_no` | `integer` | 1-based axiom index for that owner (`>= 1`) |
| `member_kind` | `text` | `INDIVIDUAL` or `LITERAL` |
| `member` | `text` | Individual IRI, or the lexical form of a literal |
| `datatype_iri` | `text` | Filled only for literals (language tags are ignored) |

Index: `(project_id, owner_iri)`. Incremental updates delete by `owner_iri`.

## Constraint extraction

The editor writes only the axiom shapes in ADR-016 §2. Other shapes are skipped as a whole (no error).

**Class cardinality:** `SubClassOf(C, R)` where `C` is a named class other than `owl:Thing`, and `R` is one of:

| Restriction `R` | Extracted row |
|---|---|
| `ObjectSomeValuesFrom(p, F)` / `DataSomeValuesFrom(p, F)` | `min_count = 1` |
| `ObjectMinCardinality(n, p[, F])` / `DataMinCardinality(n, p[, F])` | `min_count = n` (`n = 0` is skipped) |
| `ObjectMaxCardinality(n, p[, F])` / `DataMaxCardinality(n, p[, F])` | `max_count = n` |
| `ObjectExactCardinality(n, p[, F])` / `DataExactCardinality(n, p[, F])` | `min_count = n` and `max_count = n` (`n = 0` yields only `max_count = 0`) |

- `p` must be a named property (`ObjectInverseOf` is skipped).
- Filler `F`: omitted, `owl:Thing`, or `rdfs:Literal` → unrestricted (`filler_iri` null); a named class (object property) or named datatype (data property) → restricted (`filler_iri` set); any other anonymous expression → the whole axiom is skipped.
- Intersections, unions, and restrictions nested inside `EquivalentClasses` are not unfolded.

**Functional properties:** `FunctionalObjectProperty(p)` and `FunctionalDataProperty(p)` produce one `functional_properties` row each (inverse properties are skipped).

**Enumerations:**

| Axiom | Owner | Members |
|---|---|---|
| `DataPropertyRange(p, DataOneOf(l1 … ln))` | data property `p` | literals |
| `DatatypeDefinition(D, DataOneOf(l1 … ln))` | datatype `D` | literals |
| `EquivalentClasses(C, ObjectOneOf(i1 … in))` (exactly two operands) or `SubClassOf(C, ObjectOneOf(i1 … in))` | class `C` | named individuals (an axiom that mentions an anonymous individual is skipped) |

Several enumeration axioms on the same owner are numbered independently (`enumeration_no`) so consumers can take the intersection. Removing one individual from `ObjectOneOf` replaces the whole axiom; if a revision leaves the class with no enumeration axiom, that class is open for that revision.

**Skipped shapes (ADR-016 §7):** datatype facets (`DatatypeRestriction`); `only` (universal) and `value` (`hasValue`) restrictions; restrictions inside intersections, unions, or `EquivalentClasses` definitions; inverse properties and property chains; incoming cardinality; `HasKey`. Extraction does not reason.

## Example SQL

Replace `:project_id` with the project UUID.

### All descendants of a class (recursive CTE)

```sql
with recursive descendants as (
    select child_iri as iri
    from projection.hierarchy_edges
    where project_id = :project_id
      and hierarchy = 'CLASS'
      and parent_iri = 'http://example.org/ontology#HandlingUnit'
    union
    select e.child_iri
    from projection.hierarchy_edges e
    join descendants d on e.parent_iri = d.iri
    where e.project_id = :project_id
      and e.hierarchy = 'CLASS'
)
select iri from descendants;
```

### Entities whose label starts with a prefix

```sql
select distinct l.iri, l.lang, l.value
from projection.labels l
where l.project_id = :project_id
  and lower(l.value) like lower('Pal%');
```

### Domains and ranges of a property

```sql
select 'domain' as kind, class_iri as iri, null::text as range_kind
from projection.property_domains
where project_id = :project_id
  and property_iri = 'http://example.org/ontology#storedAt'
union all
select 'range', range_iri, range_kind
from projection.property_ranges
where project_id = :project_id
  and property_iri = 'http://example.org/ontology#storedAt';
```

### Deprecated entities in a project

```sql
select iri, entity_type
from projection.entities
where project_id = :project_id
  and deprecated = true
order by entity_type, iri;
```

## Read-only database role (DBA script)

The application does **not** create this role in Flyway. A DBA can run:

```sql
create role wp_projection_reader login password 'CHANGE_ME';
grant usage on schema projection to wp_projection_reader;
grant select on all tables in schema projection to wp_projection_reader;
alter default privileges in schema projection
    grant select on tables to wp_projection_reader;
```

Replace `CHANGE_ME` with a secret managed outside the repository.

## Rebuild

1. **Admin API** (system admin only): `POST /api/admin/projections/{projectId}/rebuild` (`rebuildProjection`). Synchronous; returns the same body as status.
2. **Status**: `GET /api/admin/projections/{projectId}` (`getProjectionStatus`) returns `revNo`, `head`, `lag`, `rebuiltAt`, `updatedAt`. When no projection row exists, `revNo`, `lag`, `rebuiltAt`, and `updatedAt` are null.
3. **Manual reset**: delete the project's `projection.project_state` row (and optionally its data rows). The next outbox revision for that project triggers a full rebuild when projection is enabled.
4. **Contract version mismatch**: if the stored `project_state.contract_version` is not the editor's current `ProjectionContract.VERSION`, the next revision for that project is applied as a full rebuild (not an incremental subject replace). Incremental updates would stamp the new version while leaving unmodified subjects without constraint rows. The version constant itself is still `1` until P9-07.

Both admin endpoints require application action `EDIT_APPLICATION_SETTINGS` (only `SYSTEM_ADMIN`). Status may be read for trashed projects; rebuild returns `409 PROJECT_TRASHED`.

## How the instance store uses projection tables

The instance-store PoC (`wp-instances`, package `wprebuild.instances.rules`) reads these tables through a projection-reader datasource and builds closed-world write-gate rules. Changing the listed columns requires a coordinated change in `wp-instances`. After serviceization, `CachedRuleSource` refreshes rules when `project_state.rev_no` advances and refuses to serve rules when `contract_version` does not match `ProjectionContract.EXPECTED_VERSION`.

| Table | Columns read | Purpose |
|---|---|---|
| `projection.project_state` | `project_id`, `rev_no`, `contract_version` | Stamp successful writes with `ontology_rev`; check `contract_version` before loading rules; missing row means projection is not enabled for the project |
| `projection.entities` | `project_id`, `iri`, `entity_type`, `deprecated` | Class / object-property / data-property existence; deprecated classes |
| `projection.hierarchy_edges` | `project_id`, `hierarchy`, `child_iri`, `parent_iri` (only `hierarchy = 'CLASS'`) | Subclass ancestor closure for domain / range checks |
| `projection.property_domains` | `project_id`, `property_iri`, `class_iri` | Declared named-class domains |
| `projection.property_ranges` | `project_id`, `property_iri`, `range_iri`, `range_kind` | Declared named-class or datatype ranges |

Semantics (write gate, not OWL reasoning):

- Domain and range axioms are enforced as constraints on the written class IRIs, not used to infer types.
- Multiple domain (or class-range) rows for one property are an **intersection**: the instance class must belong to every declared class via subclass closure. No declared domain / range means that aspect is not checked.
- Only named classes declared on the property itself appear in the projection. Inherited domains / ranges from parent properties and complex class expressions are absent.
- Required properties, cardinality, and enumeration value constraints are not in the projection schema yet; extending them needs a new ADR and follow-up work (see P6-34).
