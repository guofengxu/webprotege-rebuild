import { expect, test } from "vitest";
import { queryKeys } from "./queryKeys";

const id = "project-1";
const kind = "class";
const iri = "http://example.org/Child";

function expectPrefix(key: readonly unknown[], prefix: readonly unknown[]): void {
  expect(key.slice(0, prefix.length)).toEqual([...prefix]);
}

test("named roots match the stable tuples", () => {
  expect(queryKeys.me()).toEqual(["auth", "me"]);
  expect(queryKeys.auth.providers()).toEqual(["auth", "providers"]);
  expect(queryKeys.projects()).toEqual(["projects", "active"]);
  expect(queryKeys.trashedProjects()).toEqual(["projects", "trash"]);
  expect(queryKeys.project(id)).toEqual(["project", id]);
});

test("project data keys start with project(id)", () => {
  const prefix = queryKeys.project(id);
  const keys = [
    queryKeys.project(id),
    queryKeys.projectDetails(id),
    queryKeys.hierarchy(id, kind),
    queryKeys.hierarchyRoots(id, kind),
    queryKeys.hierarchyChildren(id, kind, "http://example.org/Parent"),
    queryKeys.hierarchyPathsAll(id, kind),
    queryKeys.hierarchyPaths(id, kind, iri),
    queryKeys.frames(id),
    queryKeys.frame(id, "CLASS", iri),
    queryKeys.manchesterFrame(id, "CLASS", iri),
    queryKeys.individualsAll(id),
    queryKeys.individuals(id, iri, 0, 50),
    queryKeys.searchAll(id),
    queryKeys.search(id, "owl", ["CLASS"], 50),
    queryKeys.revisionsAll(id),
    queryKeys.revisions(id, 0, 20),
    queryKeys.revisionDiff(id, 3, 100),
    queryKeys.entityHistoryAll(id, iri),
    queryKeys.entityHistory(id, iri, 0, 20),
    queryKeys.discussionsAll(id),
    queryKeys.entityThreads(id, iri, "CLASS"),
    queryKeys.commentedEntitiesAll(id),
    queryKeys.commentedEntities(id, 0, 20),
    queryKeys.watchesAll(id),
    queryKeys.myWatches(id),
    queryKeys.entityWatch(id, "CLASS", iri),
    queryKeys.settings(id, "prefixes"),
    queryKeys.members(id),
    queryKeys.memberCandidates(id, "ada"),
    queryKeys.myPermissions(id),
    queryKeys.proposalsAll(id),
    queryKeys.proposals(id, "PENDING", 0, 20),
    queryKeys.proposal(id, "11111111-1111-1111-1111-111111111111"),
    queryKeys.webhooks.list(id),
    queryKeys.webhooks.deliveries(id, "wh-1"),
    queryKeys.projects.ontologies(id),
  ];
  for (const key of keys) {
    expectPrefix(key, prefix);
  }
});

test("discussion keys nest under discussionsAll", () => {
  expect(queryKeys.discussionsAll(id)).toEqual([
    ...queryKeys.project(id),
    "discussions",
  ]);
  expectPrefix(queryKeys.entityThreads(id, iri, "CLASS"), queryKeys.discussionsAll(id));
  expect(queryKeys.entityThreads(id, iri, "CLASS")).toEqual([
    ...queryKeys.discussionsAll(id),
    "threads",
    "CLASS",
    iri,
  ]);
  expectPrefix(
    queryKeys.commentedEntities(id, 0, 20),
    queryKeys.commentedEntitiesAll(id),
  );
  expect(queryKeys.commentedEntities(id, 0, 20)).toEqual([
    ...queryKeys.commentedEntitiesAll(id),
    0,
    20,
  ]);
  expect(queryKeys.entityThreads(id, iri, "CLASS")).not.toEqual(
    queryKeys.entityThreads(id, "http://example.org/Other", "CLASS"),
  );
  expect(queryKeys.entityThreads(id, iri, "CLASS")).not.toEqual(
    queryKeys.entityThreads(id, iri, "NAMED_INDIVIDUAL"),
  );
  expect(queryKeys.commentedEntities(id, 0, 20)).not.toEqual(
    queryKeys.commentedEntities(id, 1, 20),
  );
});

test("watch keys nest under watchesAll", () => {
  expect(queryKeys.watchesAll(id)).toEqual([...queryKeys.project(id), "watches"]);
  expectPrefix(queryKeys.myWatches(id), queryKeys.watchesAll(id));
  expect(queryKeys.myWatches(id)).toEqual([...queryKeys.watchesAll(id), "mine"]);
  expectPrefix(queryKeys.entityWatch(id, "CLASS", iri), queryKeys.watchesAll(id));
  expect(queryKeys.entityWatch(id, "CLASS", iri)).toEqual([
    ...queryKeys.watchesAll(id),
    "entity",
    "CLASS",
    iri,
  ]);
  expect(queryKeys.entityWatch(id, "CLASS", iri)).not.toEqual(
    queryKeys.entityWatch(id, "NAMED_INDIVIDUAL", iri),
  );
  expect(queryKeys.entityWatch(id, "CLASS", iri)).not.toEqual(
    queryKeys.entityWatch(id, "CLASS", "http://example.org/Other"),
  );
  expect(queryKeys.myWatches(id)).not.toEqual(queryKeys.myWatches("other"));
});

test("projects.ontologies nests under project(id)", () => {
  expectPrefix(queryKeys.projects.ontologies(id), queryKeys.project(id));
  expect(queryKeys.projects.ontologies(id)).toEqual([
    ...queryKeys.project(id),
    "ontologies",
  ]);
  expect(queryKeys.projects.ontologies(id)).not.toEqual(
    queryKeys.projects.ontologies("other"),
  );
  expect(queryKeys.projects()).toEqual(["projects", "active"]);
});

test("webhooks keys nest list under project and deliveries under list", () => {
  expect(queryKeys.webhooks.list(id)).toEqual([
    ...queryKeys.project(id),
    "webhooks",
  ]);
  expectPrefix(
    queryKeys.webhooks.deliveries(id, "wh-1"),
    queryKeys.webhooks.list(id),
  );
  expect(queryKeys.webhooks.deliveries(id, "wh-1")).toEqual([
    ...queryKeys.webhooks.list(id),
    "wh-1",
    "deliveries",
  ]);
  expect(queryKeys.webhooks.deliveries(id, "wh-1")).not.toEqual(
    queryKeys.webhooks.deliveries(id, "wh-2"),
  );
  expect(queryKeys.webhooks.list(id)).not.toEqual(
    queryKeys.webhooks.list("other"),
  );
});

test("memberCandidates starts with members(id) and includes the query", () => {
  expectPrefix(queryKeys.memberCandidates(id, "托"), queryKeys.members(id));
  expect(queryKeys.memberCandidates(id, "托")).toEqual([
    ...queryKeys.members(id),
    "candidates",
    "托",
  ]);
  expect(queryKeys.memberCandidates(id, "ada")).not.toEqual(
    queryKeys.memberCandidates(id, "bob"),
  );
  expect(queryKeys.memberCandidates(id, "ada")).not.toEqual(
    queryKeys.memberCandidates("other", "ada"),
  );
});

test("proposal keys nest under proposalsAll", () => {
  expect(queryKeys.proposalsAll(id)).toEqual([
    ...queryKeys.project(id),
    "proposals",
  ]);
  expectPrefix(
    queryKeys.proposals(id, "PENDING", 0, 20),
    queryKeys.proposalsAll(id),
  );
  expect(queryKeys.proposals(id, "PENDING", 0, 20)).toEqual([
    ...queryKeys.proposalsAll(id),
    "PENDING",
    0,
    20,
  ]);
  expectPrefix(
    queryKeys.proposal(id, "prop-1"),
    queryKeys.proposalsAll(id),
  );
  expect(queryKeys.proposal(id, "prop-1")).toEqual([
    ...queryKeys.proposalsAll(id),
    "item",
    "prop-1",
  ]);
  expect(queryKeys.proposals(id, "PENDING", 0, 20)).not.toEqual(
    queryKeys.proposals(id, "APPLIED", 0, 20),
  );
  expect(queryKeys.proposal(id, "prop-1")).not.toEqual(
    queryKeys.proposal(id, "prop-2"),
  );
});

test("myPermissions starts with project(id)", () => {
  expectPrefix(queryKeys.myPermissions(id), queryKeys.project(id));
  expect(queryKeys.myPermissions(id)).toEqual([
    ...queryKeys.project(id),
    "permissions",
    "me",
  ]);
});

test("hierarchy keys start with hierarchy(id, kind)", () => {
  const prefix = queryKeys.hierarchy(id, kind);
  const keys = [
    queryKeys.hierarchyRoots(id, kind),
    queryKeys.hierarchyChildren(id, kind, "http://example.org/Parent"),
    queryKeys.hierarchyPathsAll(id, kind),
    queryKeys.hierarchyPaths(id, kind, iri),
  ];
  for (const key of keys) {
    expectPrefix(key, prefix);
  }
  expectPrefix(queryKeys.hierarchy(id, "object-property"), queryKeys.project(id));
  expect(queryKeys.hierarchy(id, kind)).not.toEqual(
    queryKeys.hierarchy(id, "object-property"),
  );
});

test("parameterized keys start with their prefix and differ by parameter", () => {
  expectPrefix(
    queryKeys.hierarchyPaths(id, kind, iri),
    queryKeys.hierarchyPathsAll(id, kind),
  );
  expectPrefix(queryKeys.individuals(id, iri, 0, 50), queryKeys.individualsAll(id));
  expectPrefix(queryKeys.frame(id, "CLASS", iri), queryKeys.frames(id));
  expectPrefix(queryKeys.manchesterFrame(id, "CLASS", iri), queryKeys.frames(id));
  expectPrefix(queryKeys.search(id, "owl", ["CLASS"], 50), queryKeys.searchAll(id));
  expectPrefix(queryKeys.revisions(id, 0, 20), queryKeys.revisionsAll(id));
  expectPrefix(
    queryKeys.entityHistory(id, iri, 1, 20),
    queryKeys.entityHistoryAll(id, iri),
  );
  expectPrefix(queryKeys.adminUsers(1, 20), queryKeys.adminUsersAll());

  expect(queryKeys.individuals(id, iri, 0, 50)).not.toEqual(
    queryKeys.individuals(id, iri, 1, 50),
  );
  expect(queryKeys.frame(id, "CLASS", iri)).not.toEqual(
    queryKeys.frame(id, "OBJECT_PROPERTY", iri),
  );
  expect(queryKeys.manchesterFrame(id, "CLASS", iri)).not.toEqual(
    queryKeys.manchesterFrame(id, "OBJECT_PROPERTY", iri),
  );
  expect(queryKeys.manchesterFrame(id, "CLASS", iri)).not.toEqual(
    queryKeys.frame(id, "CLASS", iri),
  );
  expect(queryKeys.search(id, "owl", ["CLASS"], 50)).not.toEqual(
    queryKeys.search(id, "owl", ["CLASS"], 20),
  );
  expect(queryKeys.search(id, "owl", ["CLASS"], 50)).not.toEqual(
    queryKeys.search(id, "owl", ["OBJECT_PROPERTY"], 50),
  );
  expect(queryKeys.revisions(id, 0, 20)).not.toEqual(queryKeys.revisions(id, 1, 20));
  expect(queryKeys.entityHistory(id, iri, 0, 20)).not.toEqual(
    queryKeys.entityHistory(id, "http://example.org/Other", 0, 20),
  );
  expect(queryKeys.adminUsers(0, 20)).not.toEqual(queryKeys.adminUsers(1, 20));
  expect(queryKeys.revisionDiff(id, 3, 100)).not.toEqual(
    queryKeys.revisionDiff(id, 4, 100),
  );
  const types = ["CLASS"];
  const searchKey = queryKeys.search(id, "owl", types, 50);
  types.push("INDIVIDUAL");
  expect(searchKey[4]).toEqual(["CLASS"]);
});

test("manchesterFrame nests under frames(id) with a manchester segment", () => {
  expect(queryKeys.manchesterFrame(id, "CLASS", iri)).toEqual([
    ...queryKeys.frames(id),
    "manchester",
    "CLASS",
    iri,
  ]);
  expect(queryKeys.manchesterFrame(id, "CLASS", iri)).not.toEqual(
    queryKeys.manchesterFrame(id, "CLASS", "http://example.org/Other"),
  );
  expect(queryKeys.manchesterFrame(id, "CLASS", iri)).not.toEqual(
    queryKeys.manchesterFrame("other", "CLASS", iri),
  );
});
