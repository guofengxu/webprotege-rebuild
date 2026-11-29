import type { components } from "@wp/api-types";
import type { ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";

export type EntityFormData = components["schemas"]["EntityFormData"];
export type EntityFormsResult = components["schemas"]["EntityFormsResult"];
export type EntityFormFieldValue = components["schemas"]["EntityFormFieldValue"];
export type SetEntityFormsDataRequest =
  components["schemas"]["SetEntityFormsDataRequest"];
export type SetEntityFormsDataResult =
  components["schemas"]["SetEntityFormsDataResult"];

export async function loadEntityForms(
  client: ApiClient,
  projectId: string,
  entity: string,
): Promise<EntityFormsResult> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/entity-forms", {
      params: {
        path: { projectId },
        query: { entity },
      },
    }),
  );
}

export async function saveEntityForms(
  client: ApiClient,
  projectId: string,
  body: SetEntityFormsDataRequest,
): Promise<SetEntityFormsDataResult> {
  return unwrap(
    await client.PUT("/api/projects/{projectId}/entity-forms", {
      params: { path: { projectId } },
      body,
    }),
  );
}
