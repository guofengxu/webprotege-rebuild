import type { QueryClient } from "@tanstack/vue-query";
import { QueryClient as QueryClientImpl } from "@tanstack/vue-query";
import { expect, test } from "vitest";
import { applyProjectEvent } from "@/features/events/applyProjectEvent";
import { queryKeys } from "@/shared/api/queryKeys";

const projectId = "11111111-1111-1111-1111-111111111111";
const entityIri = "http://example.org/Child";
const tagId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";

test("ProjectTagsChanged invalidates project tags, entity tags, and hierarchies", () => {
  const client = seededClient();
  expect(
    applyProjectEvent(client, projectId, {
      type: "ProjectTagsChanged",
      revNo: 30,
      tags: [
        {
          tagId,
          label: "Review",
          color: "#111111",
          backgroundColor: "#eeeeee",
        },
      ],
    }),
  ).toEqual({ reconnect: false });

  expect(isInvalidated(client, queryKeys.projectTags(projectId))).toBe(true);
  expect(isInvalidated(client, queryKeys.tagsAll(projectId))).toBe(true);
  expect(
    isInvalidated(client, queryKeys.entityTags(projectId, "CLASS", entityIri)),
  ).toBe(true);
  expect(
    isInvalidated(client, queryKeys.hierarchyRoots(projectId, "class")),
  ).toBe(true);
});

test("EntityTagsChanged invalidates that entity's tags and hierarchies", () => {
  const client = seededClient();
  expect(
    applyProjectEvent(client, projectId, {
      type: "EntityTagsChanged",
      revNo: 31,
      entity: { iri: entityIri, entityType: "CLASS" },
      tags: [
        {
          tagId,
          label: "Review",
          color: "#111111",
          backgroundColor: "#eeeeee",
        },
      ],
    }),
  ).toEqual({ reconnect: false });

  expect(
    isInvalidated(client, queryKeys.entityTags(projectId, "CLASS", entityIri)),
  ).toBe(true);
  expect(isInvalidated(client, queryKeys.projectTags(projectId))).toBe(false);
  expect(
    isInvalidated(client, queryKeys.hierarchyRoots(projectId, "class")),
  ).toBe(true);
});

function seededClient(): QueryClient {
  const client = new QueryClientImpl({
    defaultOptions: { queries: { retry: false } },
  });
  client.setQueryData(queryKeys.projectTags(projectId), "seed");
  client.setQueryData(queryKeys.tagsAll(projectId), "seed");
  client.setQueryData(
    queryKeys.entityTags(projectId, "CLASS", entityIri),
    "seed",
  );
  client.setQueryData(queryKeys.hierarchyRoots(projectId, "class"), "seed");
  return client;
}

function isInvalidated(
  client: QueryClient,
  queryKey: readonly unknown[],
): boolean {
  return (
    client.getQueryCache().find({ queryKey, exact: true })?.state
      .isInvalidated === true
  );
}
