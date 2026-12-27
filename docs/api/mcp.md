# MCP endpoint

wp-app exposes a [Model Context Protocol](https://modelcontextprotocol.io/) server so AI agents can browse ontologies and propose writes. Write tools create a change proposal; they never apply the change themselves.

## Endpoint and authentication

- URL: `POST` / Streamable HTTP at `/mcp` (same host as the REST API).
- Authentication: request header `X-API-Key` only. Session cookies and bearer tokens are ignored on `/mcp`.
- `Origin`: if the client sends an `Origin` header, it must be listed in `wp.cors.allowed-origins`. Clients that omit `Origin` (typical non-browser MCP clients) are allowed.

Issue an API key in the Web app under **Personal settings** (same keys as `POST /api/me/api-keys`).

### Client configuration example

```json
{
  "mcpServers": {
    "wp-ontology": {
      "url": "https://example.invalid/mcp",
      "headers": {
        "X-API-Key": "YOUR_API_KEY"
      }
    }
  }
}
```

Replace the URL and key with your deployment. Do not commit real hostnames or keys.

## Result envelope

Every successful `tools/call` returns one text content item whose JSON shape is:

```json
{
  "result": {},
  "truncated": false,
  "hint": null
}
```

`result` matches the corresponding REST response body. When the serialized payload exceeds `wp.mcp.max-result-bytes` (default 262144), array or paged list results keep as many complete entries as fit, set `truncated` to `true`, and put a short next-step hint in `hint`. Non-list objects that still exceed the limit return `isError: true` with `code = RESULT_TOO_LARGE`.

Application failures use `isError: true` and a `{ "code", "message" }` body (for example `PERMISSION_DENIED`, `VALIDATION_FAILED`, `NOT_FOUND`). Cluster routing failures also include `retryAfterSeconds`: `PROJECT_OWNED_ELSEWHERE` when another instance holds the project, and `PROJECT_MOVING` when a write fence rejects the call.

## Tools

| Tool | Purpose | Parameters | REST | Permission |
|---|---|---|---|---|
| `search_entities` | Search entities by display or local name | `projectId`, `query`, optional `types`, optional `limit` (default 20) | `GET /api/projects/{id}/search` (`searchEntities`) | `VIEW_PROJECT` |
| `list_projects` | List projects the caller can access | _(none)_ | `GET /api/projects` (`listProjects`) | _(caller’s project membership)_ |
| `get_hierarchy_roots` | List hierarchy roots | `projectId`, `kind` | `GET /api/projects/{id}/hierarchies/{kind}/roots` (`getHierarchyRoots`) | `VIEW_PROJECT` |
| `get_hierarchy_children` | List direct children of one node | `projectId`, `kind`, `parent` | `GET /api/projects/{id}/hierarchies/{kind}/children` (`getHierarchyChildren`) | `VIEW_PROJECT` |
| `get_hierarchy_paths` | Paths from roots to one entity | `projectId`, `kind`, `entity` | `GET /api/projects/{id}/hierarchies/{kind}/paths` (`getHierarchyPaths`) | `VIEW_PROJECT` |
| `get_entity_frame` | Read one entity frame | `projectId`, `entityType`, `iri` | `GET /api/projects/{id}/frames/...` (`getClassFrame` and siblings) | `VIEW_PROJECT` |
| `list_individuals` | Page direct individuals of a class | `projectId`, `cls`, optional `page` (default 0), optional `size` (default 50, max 200) | `GET /api/projects/{id}/individuals` (`listIndividualsByType`) | `VIEW_PROJECT` |
| `list_revisions` | Page project revisions (newest first) | `projectId`, optional `page` (default 0), optional `size` (default 20, max 200) | `GET /api/projects/{id}/revisions` (`listRevisions`) | `VIEW_CHANGES` |
| `get_revision_diff` | Axiom changes in one revision | `projectId`, `revision`, optional `limit` (default 200, max 200) | `GET /api/projects/{id}/revisions/{rev}` (`getRevisionDiff`) | `VIEW_CHANGES` |
| `list_entity_revisions` | Revisions that mention one entity | `projectId`, `iri`, optional `page` (default 0), optional `size` (default 50, max 200) | `GET /api/projects/{id}/entities/history` (`listEntityRevisions`) | `VIEW_CHANGES` |
| `propose_create_entities` | Propose creating entities (not applied until a person approves) | `projectId`, `entityType`, `names` (1–50), optional `lang`, optional `parents`, optional `description` (≤ 500 characters) | `POST /api/projects/{id}/entities` (`createEntities`) after approval | `VIEW_PROJECT` to propose; the original `CREATE_*` action to approve |
| `propose_update_entity_frame` | Propose updating one class, object-property, data-property, annotation-property, or named-individual frame (`from` / `to`) | `projectId`, `entityType` (`class`, `object-property`, `data-property`, `annotation-property`, `named-individual`), `from`, `to` (each one frame, same shape as REST `Update*Frame.Request.from` / `.to`), optional `description` (≤ 500 characters) | `PUT /api/projects/{id}/frames/...` after approval | `VIEW_PROJECT` to propose; `EDIT_ONTOLOGY` to approve. Stale `from` → 409 `FRAME_CHANGED` |
| `propose_delete_entities` | Propose deleting entities (not applied until a person approves) | `projectId`, `iris` (1–100 absolute IRIs), optional `description` (≤ 500 characters) | `DELETE /api/projects/{id}/entities` (`deleteEntities`) after approval | `VIEW_PROJECT` to propose; original `DELETE_*` actions (by entity type found at approval) to approve. Missing IRIs are counted in the summary and do not block creating the proposal |
| `list_change_proposals` | List proposals created with the current API key (newest 50) | `projectId`, optional `state` | `GET /api/projects/{id}/proposals` (`listChangeProposals`) for this key only | `VIEW_PROJECT` |
| `get_change_proposal` | Get one proposal created with the current API key | `projectId`, `proposalId` | `GET /api/projects/{id}/proposals/{proposalId}` (`getChangeProposal`) for this key only | `VIEW_PROJECT` |

`kind` values: `class`, `object-property`, `data-property`, `annotation-property`.  
`entityType` values: `class`, `object-property`, `data-property`, `annotation-property`, `named-individual`.  
IRIs must be absolute.

## Write proposals

MCP write tools only create a **change proposal**. A person signed in to the Web app must call `POST /api/projects/{id}/proposals/{proposalId}/approve` before the original command runs. That approve endpoint rejects API keys (`403 API_KEY_NOT_ALLOWED`) and requires `{expectedHead}` (the head the approver is looking at). MCP does not expose approve, reject, withdraw, or resolve tools.

The `summary` returned with a proposal is generated on the server from the validated arguments (quoted names, truncated to 60 characters; frame updates list per-field add/remove/change counts; delete proposals list display name, type, and IRI for up to 20 entities, then “另 N 个”, plus “N 个不存在” for IRIs not in the project, and “提议基于修订 N”). Agent-supplied `description` is stored as plain text and is not used in the summary. For `propose_update_entity_frame`, copy `get_entity_frame`'s `result` object as `from` (not the `{result, truncated, hint}` envelope) and send the edited frame as `to`. Approval reuses the original frame handler: if the stored frame no longer matches `from`, the HTTP status is 409 `FRAME_CHANGED` and the proposal is `FAILED`. Approval of a delete proposal does not require the head to still equal the listed revision; a member with only `CAN_COMMENT` (no `DELETE_*`) receives 403 `PERMISSION_DENIED` and the proposal stays `PENDING`.

Stored status is `PENDING` / `EXECUTING` / `APPLIED` / `FAILED` / `REJECTED`. Reads add two computed states (database `now()`, never written back):

- **EXPIRED** — still `PENDING` in the table, but `expires_at` has passed. It cannot be approved or rejected. The proposer may still withdraw it.
- **UNKNOWN** — still `EXECUTING`, but `claimed_at` is older than `wp.mcp.proposals.executing-timeout` (default 15 minutes). A member with `EDIT_ONTOLOGY` can resolve it as `APPLIED` (with a revision number) or `ABANDONED` after checking history.

A member with `EDIT_ONTOLOGY` can **reject** a pending, unexpired proposal. The proposer can **withdraw** their own pending proposal (even if they only have `CAN_VIEW`); that stores `REJECTED` with `failure_code = WITHDRAWN`.

## Limits and usage tips

- Read-only tools never write. Proposal tools (`propose_*`) create a pending proposal only; they do not apply the change.
- Cap large results with pagination (`page` / `size`) or a smaller `limit` on search and diffs.
- Expand hierarchies one level at a time with `get_hierarchy_children` instead of requesting deep trees.
- Result size is capped by `wp.mcp.max-result-bytes` (default 262144). Prefer smaller pages when `truncated` is `true`.
- `/mcp` request bodies larger than `wp.mcp.max-request-bytes` (default **262144**) are rejected with **413** before authentication. Check `Content-Length` first; if it is absent, the body is counted while being read.
- Proposal arguments after canonical JSON serialization may not exceed `wp.mcp.proposals.max-argument-bytes` (default **65536**); excess returns `VALIDATION_FAILED` and is not stored.
- Arguments and `description` may not contain Unicode `Cc` (except `\n` and `\t`), `Cf`, U+2028, or U+2029; those requests return `VALIDATION_FAILED`.
- Each proposer may create at most `wp.mcp.proposals.rate-per-minute` proposals per minute across all projects (default **30**). Excess returns `isError` with `code = PROPOSAL_RATE_LIMITED`.
- Each proposer may have at most `wp.mcp.proposals.max-pending` unexpired `PENDING` proposals in one project (default **50**). `EXECUTING`, `UNKNOWN`, and expired rows do not count. Excess is `409 PROPOSAL_PENDING_LIMIT`.
- Proposals expire after `wp.mcp.proposals.ttl` (default **24h**). An `EXECUTING` proposal older than `wp.mcp.proposals.executing-timeout` (default **15m**) is read as `UNKNOWN`.
- `list_change_proposals` and `get_change_proposal` only return proposals created with the calling API key. Another key of the same user, or another user, sees them as missing. Results omit arguments and the agent description.

## Security

Each API key has a **scope** chosen when it is created (`POST /api/me/api-keys`). The scope cannot be changed later; issue a new key if you need a different one.

| Scope | REST `/api/**` | MCP read tools | MCP write tools (create a proposal) |
|---|---|---|---|
| `READ` | Safe methods only (GET, HEAD) | Yes | No (`API_KEY_SCOPE`) |
| `PROPOSE` | Safe methods only | Yes | Yes |
| `FULL` | All methods (existing behaviour) | Yes | Yes |

Create keys for agents with **`PROPOSE`**. Keys created without `scope`, and keys that existed before this change, are `FULL`: they can still call REST write endpoints directly and skip the human-approval step. Replace those agent keys with `PROPOSE` keys.

Any API key is rejected on proposal action endpoints (`POST /api/projects/{id}/proposals/{proposalId}/approve`, `.../reject`, `.../withdraw`, `.../resolve`) with `403 API_KEY_NOT_ALLOWED`, including `FULL`.

Revoking a key (including when the owning user is deleted) voids its pending proposals: approving them returns `409 PROPOSAL_KEY_REVOKED` and stores `REJECTED` / `KEY_REVOKED`.

Recommendations:

- Create a dedicated account for agents.
- Grant that account only `CAN_VIEW` (or the minimum needed) on the projects it should see.
- Issue a `PROPOSE` key for that account; do not reuse a `FULL` key.
- Revoke leaked keys under **Personal settings**.
