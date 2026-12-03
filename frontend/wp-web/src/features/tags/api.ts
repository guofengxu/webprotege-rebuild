import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import type {
  EntityTagsResponse,
  ProjectTagResponse,
  SetProjectTagRequest,
  UpdateEntityTagsRequest,
} from "@wp/api-types";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { useApiClient, type ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";

export type EnabledOption = {
  readonly enabled?: MaybeRefOrGetter<boolean>;
};

function enabledWhen(
  projectId: MaybeRefOrGetter<string>,
  option: MaybeRefOrGetter<boolean> | undefined,
  extraOk: () => boolean = () => true,
) {
  return computed(() => {
    if (toValue(projectId).length === 0 || !extraOk()) {
      return false;
    }
    return option === undefined ? true : toValue(option);
  });
}

export function useProjectTags(
  projectId: MaybeRefOrGetter<string>,
  options: EnabledOption = {},
) {
  const client = useApiClient();
  return useQuery({
    queryKey: computed(() => queryKeys.projectTags(toValue(projectId))),
    queryFn: () => getProjectTags(client, toValue(projectId)),
    enabled: enabledWhen(projectId, options.enabled),
  });
}

export function useEntityTags(
  projectId: MaybeRefOrGetter<string>,
  entity: MaybeRefOrGetter<string>,
  entityType: MaybeRefOrGetter<string>,
  options: EnabledOption = {},
) {
  const client = useApiClient();
  return useQuery({
    queryKey: computed(() =>
      queryKeys.entityTags(
        toValue(projectId),
        toValue(entityType),
        toValue(entity),
      ),
    ),
    queryFn: () =>
      getEntityTags(
        client,
        toValue(projectId),
        toValue(entity),
        toValue(entityType),
      ),
    enabled: enabledWhen(
      projectId,
      options.enabled,
      () => toValue(entity).length > 0 && toValue(entityType).length > 0,
    ),
  });
}

export function useSetProjectTags(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (body: readonly SetProjectTagRequest[]) =>
      setProjectTags(client, toValue(projectId), body),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: queryKeys.tagsAll(toValue(projectId)),
      });
    },
  });
}

export function useUpdateEntityTags(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (body: UpdateEntityTagsRequest) =>
      updateEntityTags(client, toValue(projectId), body),
    onSuccess: async (_data, variables) => {
      await queryClient.invalidateQueries({
        queryKey: queryKeys.entityTags(
          toValue(projectId),
          variables.entityType,
          variables.entity,
        ),
      });
      await queryClient.invalidateQueries({
        queryKey: queryKeys.tagsAll(toValue(projectId)),
      });
    },
  });
}

async function getProjectTags(
  client: ApiClient,
  projectId: string,
): Promise<ProjectTagResponse[]> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/tags", {
      params: { path: { projectId } },
    }),
  );
}

async function setProjectTags(
  client: ApiClient,
  projectId: string,
  body: readonly SetProjectTagRequest[],
): Promise<ProjectTagResponse[]> {
  return unwrap(
    await client.PUT("/api/projects/{projectId}/tags", {
      params: { path: { projectId } },
      body: [...body],
    }),
  );
}

async function getEntityTags(
  client: ApiClient,
  projectId: string,
  entity: string,
  entityType: string,
): Promise<EntityTagsResponse> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/tags/entity", {
      params: { path: { projectId }, query: { entity, entityType } },
    }),
  );
}

async function updateEntityTags(
  client: ApiClient,
  projectId: string,
  body: UpdateEntityTagsRequest,
): Promise<EntityTagsResponse> {
  return unwrap(
    await client.PUT("/api/projects/{projectId}/tags/entity", {
      params: { path: { projectId } },
      body,
    }),
  );
}
