import {
  useMutation,
  useQuery,
  useQueryClient,
} from "@tanstack/vue-query";
import type { components } from "@wp/api-types";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { useApiClient, type ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";

export type DiscussionThreadResponse =
  components["schemas"]["DiscussionThreadResponse"];
export type DiscussionCommentResponse =
  components["schemas"]["DiscussionCommentResponse"];
export type CommentedEntityPageResponse =
  components["schemas"]["CommentedEntityPageResponse"];
export type CreateDiscussionThreadRequest =
  components["schemas"]["CreateDiscussionThreadRequest"];
export type AddDiscussionCommentRequest =
  components["schemas"]["AddDiscussionCommentRequest"];
export type EditDiscussionCommentRequest =
  components["schemas"]["EditDiscussionCommentRequest"];
export type SetDiscussionThreadStatusRequest =
  components["schemas"]["SetDiscussionThreadStatusRequest"];

export const COMMENTED_ENTITIES_PAGE_SIZE = 20;

export async function listEntityThreads(
  client: ApiClient,
  projectId: string,
  entity: string,
  entityType: string,
): Promise<DiscussionThreadResponse[]> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/discussions/threads", {
      params: {
        path: { projectId },
        query: { entity, entityType },
      },
    }),
  );
}

export async function createEntityThread(
  client: ApiClient,
  projectId: string,
  body: CreateDiscussionThreadRequest,
): Promise<DiscussionThreadResponse[]> {
  return unwrap(
    await client.POST("/api/projects/{projectId}/discussions/threads", {
      params: { path: { projectId } },
      body,
    }),
  );
}

export async function addThreadComment(
  client: ApiClient,
  projectId: string,
  threadId: string,
  body: AddDiscussionCommentRequest,
): Promise<DiscussionCommentResponse> {
  return unwrap(
    await client.POST(
      "/api/projects/{projectId}/discussions/threads/{threadId}/comments",
      {
        params: { path: { projectId, threadId } },
        body,
      },
    ),
  );
}

export async function editThreadComment(
  client: ApiClient,
  projectId: string,
  threadId: string,
  commentId: string,
  body: EditDiscussionCommentRequest,
): Promise<DiscussionCommentResponse> {
  return unwrap(
    await client.PUT(
      "/api/projects/{projectId}/discussions/threads/{threadId}/comments/{commentId}",
      {
        params: { path: { projectId, threadId, commentId } },
        body,
      },
    ),
  );
}

export async function deleteThreadComment(
  client: ApiClient,
  projectId: string,
  threadId: string,
  commentId: string,
): Promise<void> {
  unwrap(
    await client.DELETE(
      "/api/projects/{projectId}/discussions/threads/{threadId}/comments/{commentId}",
      {
        params: { path: { projectId, threadId, commentId } },
      },
    ),
  );
}

export async function setThreadStatus(
  client: ApiClient,
  projectId: string,
  threadId: string,
  body: SetDiscussionThreadStatusRequest,
): Promise<DiscussionThreadResponse> {
  return unwrap(
    await client.PUT(
      "/api/projects/{projectId}/discussions/threads/{threadId}/status",
      {
        params: { path: { projectId, threadId } },
        body,
      },
    ),
  );
}

export async function listCommentedEntities(
  client: ApiClient,
  projectId: string,
  page: number,
  size: number,
): Promise<CommentedEntityPageResponse> {
  return unwrap(
    await client.GET(
      "/api/projects/{projectId}/discussions/commented-entities",
      {
        params: {
          path: { projectId },
          query: { page, size },
        },
      },
    ),
  );
}

export function useEntityThreads(
  projectId: MaybeRefOrGetter<string>,
  entity: MaybeRefOrGetter<string>,
  entityType: MaybeRefOrGetter<string>,
) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));
  const entityValue = computed(() => toValue(entity));
  const entityTypeValue = computed(() => toValue(entityType));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.entityThreads(
        projectIdValue.value,
        entityValue.value,
        entityTypeValue.value,
      ),
    ),
    enabled: computed(
      () =>
        projectIdValue.value.length > 0 &&
        entityValue.value.length > 0 &&
        entityTypeValue.value.length > 0,
    ),
    queryFn: () =>
      listEntityThreads(
        client,
        projectIdValue.value,
        entityValue.value,
        entityTypeValue.value,
      ),
  });
}

export function useCommentedEntities(
  projectId: MaybeRefOrGetter<string>,
  page: MaybeRefOrGetter<number>,
  size: MaybeRefOrGetter<number> = COMMENTED_ENTITIES_PAGE_SIZE,
) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));
  const pageValue = computed(() => toValue(page));
  const sizeValue = computed(() => toValue(size));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.commentedEntities(
        projectIdValue.value,
        pageValue.value,
        sizeValue.value,
      ),
    ),
    enabled: computed(() => projectIdValue.value.length > 0),
    queryFn: () =>
      listCommentedEntities(
        client,
        projectIdValue.value,
        pageValue.value,
        sizeValue.value,
      ),
  });
}

export function useDiscussionMutations(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const queryClient = useQueryClient();
  const projectIdValue = computed(() => toValue(projectId));

  async function invalidateDiscussions(): Promise<void> {
    await queryClient.invalidateQueries({
      queryKey: queryKeys.discussionsAll(projectIdValue.value),
    });
  }

  const createThread = useMutation({
    mutationFn: (body: CreateDiscussionThreadRequest) =>
      createEntityThread(client, projectIdValue.value, body),
    onSuccess: invalidateDiscussions,
  });

  const addComment = useMutation({
    mutationFn: (input: {
      threadId: string;
      body: AddDiscussionCommentRequest;
    }) =>
      addThreadComment(
        client,
        projectIdValue.value,
        input.threadId,
        input.body,
      ),
    onSuccess: invalidateDiscussions,
  });

  const editComment = useMutation({
    mutationFn: (input: {
      threadId: string;
      commentId: string;
      body: EditDiscussionCommentRequest;
    }) =>
      editThreadComment(
        client,
        projectIdValue.value,
        input.threadId,
        input.commentId,
        input.body,
      ),
    onSuccess: invalidateDiscussions,
  });

  const deleteComment = useMutation({
    mutationFn: (input: { threadId: string; commentId: string }) =>
      deleteThreadComment(
        client,
        projectIdValue.value,
        input.threadId,
        input.commentId,
      ),
    onSuccess: invalidateDiscussions,
  });

  const setStatus = useMutation({
    mutationFn: (input: {
      threadId: string;
      body: SetDiscussionThreadStatusRequest;
    }) =>
      setThreadStatus(
        client,
        projectIdValue.value,
        input.threadId,
        input.body,
      ),
    onSuccess: invalidateDiscussions,
  });

  return {
    createThread,
    addComment,
    editComment,
    deleteComment,
    setStatus,
  };
}
