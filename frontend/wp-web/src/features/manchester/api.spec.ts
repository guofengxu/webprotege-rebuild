import { expect, test } from "vitest";
import { createApiClient } from "@/shared/api/client";
import { createMockFetch } from "@/shared/testing/mockFetch";
import {
  checkManchesterFrame,
  getManchesterFrame,
  saveManchesterFrame,
} from "./api";
import {
  COMMIT_MESSAGE,
  EDITED_TEXT,
  FRESH_ENTITY,
  INITIAL_TEXT,
  IRI,
  manchesterResult,
  PROJECT_ID,
} from "./fixtures";

test("getManchesterFrame requests type and iri", async () => {
  const { fetch, requests } = createMockFetch({
    "GET /api/projects/{id}/frames/manchester": () => ({
      json: manchesterResult(),
    }),
  });
  const client = createApiClient({ fetch, baseUrl: "http://localhost" });

  const result = await getManchesterFrame(client, PROJECT_ID, "CLASS", IRI);

  expect(result.text).toBe(INITIAL_TEXT);
  expect(requests[0]?.path).toBe("/api/projects/p1/frames/manchester");
  expect(requests[0]?.query.get("type")).toBe("CLASS");
  expect(requests[0]?.query.get("iri")).toBe(IRI);
});

test("saveManchesterFrame puts from, to, message, and fresh entities", async () => {
  const { fetch, requests } = createMockFetch({
    "PUT /api/projects/{id}/frames/manchester": () => ({
      json: manchesterResult({ revision: 4 }),
    }),
  });
  const client = createApiClient({ fetch, baseUrl: "http://localhost" });

  await saveManchesterFrame(client, PROJECT_ID, "CLASS", IRI, {
    from: INITIAL_TEXT,
    to: EDITED_TEXT,
    message: COMMIT_MESSAGE,
    freshEntities: [{ ...FRESH_ENTITY }],
  });

  expect(requests[0]?.path).toBe("/api/projects/p1/frames/manchester");
  expect(requests[0]?.query.get("type")).toBe("CLASS");
  expect(requests[0]?.body).toEqual({
    from: INITIAL_TEXT,
    to: EDITED_TEXT,
    message: COMMIT_MESSAGE,
    freshEntities: [{ ...FRESH_ENTITY }],
  });
});

test("checkManchesterFrame posts the check body for later live checking", async () => {
  const { fetch, requests } = createMockFetch({
    "POST /api/projects/{id}/frames/manchester/check": () => ({
      json: { result: "CHANGED" },
    }),
  });
  const client = createApiClient({ fetch, baseUrl: "http://localhost" });

  const result = await checkManchesterFrame(client, PROJECT_ID, "CLASS", IRI, {
    to: EDITED_TEXT,
    freshEntities: [{ ...FRESH_ENTITY }],
  });

  expect(result.result).toBe("CHANGED");
  expect(requests[0]?.method).toBe("POST");
  expect(requests[0]?.path).toBe("/api/projects/p1/frames/manchester/check");
  expect(requests[0]?.query.get("iri")).toBe(IRI);
  expect(requests[0]?.body).toEqual({
    to: EDITED_TEXT,
    freshEntities: [{ ...FRESH_ENTITY }],
  });
});
