import type {
  CheckManchesterFrameRequest,
  CheckManchesterFrameResult,
  ManchesterFrameResult,
  components,
} from "@wp/api-types";
import type { ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";

export type UpdateManchesterFrameRequest =
  components["schemas"]["UpdateManchesterFrameRequest"];

export async function getManchesterFrame(
  client: ApiClient,
  projectId: string,
  entityType: string,
  iri: string,
): Promise<ManchesterFrameResult> {
  return unwrap(
    await client.GET("/api/projects/{id}/frames/manchester", {
      params: {
        path: { id: projectId },
        query: { type: entityType, iri },
      },
    }),
  );
}

export async function saveManchesterFrame(
  client: ApiClient,
  projectId: string,
  entityType: string,
  iri: string,
  body: UpdateManchesterFrameRequest,
): Promise<ManchesterFrameResult> {
  return unwrap(
    await client.PUT("/api/projects/{id}/frames/manchester", {
      params: {
        path: { id: projectId },
        query: { type: entityType, iri },
      },
      body,
    }),
  );
}

export async function checkManchesterFrame(
  client: ApiClient,
  projectId: string,
  entityType: string,
  iri: string,
  body: CheckManchesterFrameRequest,
): Promise<CheckManchesterFrameResult> {
  return unwrap(
    await client.POST("/api/projects/{id}/frames/manchester/check", {
      params: {
        path: { id: projectId },
        query: { type: entityType, iri },
      },
      body,
    }),
  );
}
