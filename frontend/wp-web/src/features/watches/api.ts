import {
  useMutation,
  useQuery,
  useQueryClient,
} from "@tanstack/vue-query";
import type {
  EntityWatchResponse,
  SetEntityWatchRequest,
} from "@wp/api-types";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { useApiClient, type ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";

export async function getEntityWatch(
  client: ApiClient,
  projectId: string,
  entity: string,
  entityType: string,
): Promise<EntityWatchResponse> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/watches/entity", {
      params: {
        path: { projectId },
        query: { entity, entityType },
      },
    }),
  );
}

export async function listMyWatches(
  client: ApiClient,
  projectId: string,
): Promise<EntityWatchResponse[]> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/watches", {
      params: { path: { projectId } },
    }),
  );
}

export async function setEntityWatch(
  client: ApiClient,
  projectId: string,
  body: SetEntityWatchRequest,
): Promise<EntityWatchResponse> {
  return unwrap(
    await client.PUT("/api/projects/{projectId}/watches/entity", {
      params: { path: { projectId } },
      body,
    }),
  );
}

export function useEntityWatch(
  projectId: MaybeRefOrGetter<string>,
  entity: MaybeRefOrGetter<string>,
  entityType: MaybeRefOrGetter<string>,
  enabled: MaybeRefOrGetter<boolean> = true,
) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));
  const entityValue = computed(() => toValue(entity));
  const entityTypeValue = computed(() => toValue(entityType));
  const enabledValue = computed(() => toValue(enabled));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.entityWatch(
        projectIdValue.value,
        entityTypeValue.value,
        entityValue.value,
      ),
    ),
    enabled: computed(
      () =>
        enabledValue.value &&
        projectIdValue.value.length > 0 &&
        entityValue.value.length > 0 &&
        entityTypeValue.value.length > 0,
    ),
    queryFn: () =>
      getEntityWatch(
        client,
        projectIdValue.value,
        entityValue.value,
        entityTypeValue.value,
      ),
  });
}

export function useMyWatches(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));

  return useQuery({
    queryKey: computed(() => queryKeys.myWatches(projectIdValue.value)),
    enabled: computed(() => projectIdValue.value.length > 0),
    queryFn: () => listMyWatches(client, projectIdValue.value),
  });
}

export function useSetEntityWatch(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const queryClient = useQueryClient();
  const projectIdValue = computed(() => toValue(projectId));

  return useMutation({
    mutationFn: (body: SetEntityWatchRequest) =>
      setEntityWatch(client, projectIdValue.value, body),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: queryKeys.watchesAll(projectIdValue.value),
      });
    },
  });
}
