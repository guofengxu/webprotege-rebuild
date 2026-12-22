export const queryKeys = {
  me() {
    return ["auth", "me"] as const;
  },
  auth: {
    providers() {
      return ["auth", "providers"] as const;
    },
  },
  projects: Object.assign(
    function projects() {
      return ["projects", "active"] as const;
    },
    {
      ontologies(projectId: string) {
        return [...queryKeys.project(projectId), "ontologies"] as const;
      },
    },
  ),
  trashedProjects() {
    return ["projects", "trash"] as const;
  },
  project(id: string) {
    return ["project", id] as const;
  },
  projectDetails(id: string) {
    return [...queryKeys.project(id), "details"] as const;
  },
  hierarchy(id: string, kind: string) {
    return [...queryKeys.project(id), "hierarchy", kind] as const;
  },
  hierarchyRoots(id: string, kind: string) {
    return [...queryKeys.hierarchy(id, kind), "roots"] as const;
  },
  hierarchyChildren(id: string, kind: string, parentIri: string) {
    return [...queryKeys.hierarchy(id, kind), "children", parentIri] as const;
  },
  hierarchyPathsAll(id: string, kind: string) {
    return [...queryKeys.hierarchy(id, kind), "paths"] as const;
  },
  hierarchyPaths(id: string, kind: string, entityIri: string) {
    return [...queryKeys.hierarchyPathsAll(id, kind), entityIri] as const;
  },
  frames(id: string) {
    return [...queryKeys.project(id), "frames"] as const;
  },
  frame(id: string, entityType: string, iri: string) {
    return [...queryKeys.frames(id), entityType, iri] as const;
  },
  manchesterFrame(id: string, entityType: string, iri: string) {
    return [...queryKeys.frames(id), "manchester", entityType, iri] as const;
  },
  individualsAll(id: string) {
    return [...queryKeys.project(id), "individuals"] as const;
  },
  individuals(id: string, typeIri: string, page: number, size: number) {
    return [...queryKeys.individualsAll(id), typeIri, page, size] as const;
  },
  searchAll(id: string) {
    return [...queryKeys.project(id), "search"] as const;
  },
  search(id: string, q: string, types: readonly string[], limit: number) {
    return [...queryKeys.searchAll(id), q, [...types], limit] as const;
  },
  revisionsAll(id: string) {
    return [...queryKeys.project(id), "revisions"] as const;
  },
  revisions(id: string, page: number, size: number) {
    return [...queryKeys.revisionsAll(id), page, size] as const;
  },
  revisionDiff(id: string, rev: number, limit: number) {
    return [...queryKeys.revisionsAll(id), "diff", rev, limit] as const;
  },
  entityHistoryAll(id: string, iri: string) {
    return [...queryKeys.project(id), "history", iri] as const;
  },
  entityHistory(id: string, iri: string, page: number, size: number) {
    return [...queryKeys.entityHistoryAll(id, iri), page, size] as const;
  },
  entityForms(id: string, iri: string) {
    return [...queryKeys.project(id), "entity-forms", iri] as const;
  },
  discussionsAll(id: string) {
    return [...queryKeys.project(id), "discussions"] as const;
  },
  entityThreads(id: string, iri: string, entityType: string) {
    return [...queryKeys.discussionsAll(id), "threads", entityType, iri] as const;
  },
  commentedEntitiesAll(id: string) {
    return [...queryKeys.discussionsAll(id), "commented-entities"] as const;
  },
  commentedEntities(id: string, page: number, size: number) {
    return [...queryKeys.commentedEntitiesAll(id), page, size] as const;
  },
  watchesAll(id: string) {
    return [...queryKeys.project(id), "watches"] as const;
  },
  myWatches(id: string) {
    return [...queryKeys.watchesAll(id), "mine"] as const;
  },
  entityWatch(id: string, entityType: string, iri: string) {
    return [...queryKeys.watchesAll(id), "entity", entityType, iri] as const;
  },
  settings(id: string, key: string) {
    return [...queryKeys.project(id), "settings", key] as const;
  },
  members(id: string) {
    return [...queryKeys.project(id), "members"] as const;
  },
  memberCandidates(id: string, q: string) {
    return [...queryKeys.members(id), "candidates", q] as const;
  },
  myPermissions(id: string) {
    return [...queryKeys.project(id), "permissions", "me"] as const;
  },
  proposalsAll(id: string) {
    return [...queryKeys.project(id), "proposals"] as const;
  },
  proposals(
    id: string,
    state: string,
    page: number,
    size: number,
  ) {
    return [...queryKeys.proposalsAll(id), state, page, size] as const;
  },
  proposal(id: string, proposalId: string) {
    return [...queryKeys.proposalsAll(id), "item", proposalId] as const;
  },
  tagsAll(id: string) {
    return [...queryKeys.project(id), "tags"] as const;
  },
  projectTags(id: string) {
    return [...queryKeys.tagsAll(id), "catalogue"] as const;
  },
  entityTags(id: string, entityType: string, iri: string) {
    return [...queryKeys.tagsAll(id), "entity", entityType, iri] as const;
  },
  webhooks: {
    list(projectId: string) {
      return [...queryKeys.project(projectId), "webhooks"] as const;
    },
    deliveries(projectId: string, webhookId: string) {
      return [
        ...queryKeys.webhooks.list(projectId),
        webhookId,
        "deliveries",
      ] as const;
    },
  },
  apiKeys() {
    return ["account", "apiKeys"] as const;
  },
  devices() {
    return ["account", "devices"] as const;
  },
  adminUsersAll() {
    return ["admin", "users"] as const;
  },
  adminUsers(page: number, size: number) {
    return [...queryKeys.adminUsersAll(), page, size] as const;
  },
};
