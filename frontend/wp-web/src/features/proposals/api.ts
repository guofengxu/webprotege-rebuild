import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import type {
  ApproveProposalResponse,
  ChangeProposalDetail,
  ChangeProposalItem,
  ChangeProposalPage,
  ResolveProposalRequest,
} from "@wp/api-types";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { useApiClient, type ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";

export type ChangeProposalState = ChangeProposalItem["state"];

export const PROPOSALS_POLL_INTERVAL_MS = 30_000;
export const PROPOSALS_PAGE_SIZE = 20;

export const PROPOSAL_STATES = [
  "PENDING",
  "EXECUTING",
  "APPLIED",
  "FAILED",
  "REJECTED",
  "EXPIRED",
  "UNKNOWN",
] as const satisfies readonly ChangeProposalState[];

export async function listProposals(
  client: ApiClient,
  projectId: string,
  state: ChangeProposalState | undefined,
  page: number,
  size: number,
): Promise<ChangeProposalPage> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/proposals", {
      params: {
        path: { projectId },
        query:
          state === undefined
            ? { page, size }
            : { state, page, size },
      },
    }),
  );
}

export async function getProposal(
  client: ApiClient,
  projectId: string,
  proposalId: string,
): Promise<ChangeProposalDetail> {
  return unwrap(
    await client.GET("/api/projects/{projectId}/proposals/{proposalId}", {
      params: {
        path: { projectId, proposalId },
      },
    }),
  );
}

export async function approveProposal(
  client: ApiClient,
  projectId: string,
  proposalId: string,
  expectedHead: number,
): Promise<ApproveProposalResponse> {
  return unwrap(
    await client.POST(
      "/api/projects/{projectId}/proposals/{proposalId}/approve",
      {
        params: { path: { projectId, proposalId } },
        body: { expectedHead },
      },
    ),
  );
}

export async function rejectProposal(
  client: ApiClient,
  projectId: string,
  proposalId: string,
): Promise<void> {
  await emptyResponse(
    await client.POST(
      "/api/projects/{projectId}/proposals/{proposalId}/reject",
      { params: { path: { projectId, proposalId } } },
    ),
  );
}

export async function withdrawProposal(
  client: ApiClient,
  projectId: string,
  proposalId: string,
): Promise<void> {
  await emptyResponse(
    await client.POST(
      "/api/projects/{projectId}/proposals/{proposalId}/withdraw",
      { params: { path: { projectId, proposalId } } },
    ),
  );
}

export async function resolveProposal(
  client: ApiClient,
  projectId: string,
  proposalId: string,
  body: ResolveProposalRequest,
): Promise<void> {
  await emptyResponse(
    await client.POST(
      "/api/projects/{projectId}/proposals/{proposalId}/resolve",
      { params: { path: { projectId, proposalId } }, body },
    ),
  );
}

async function emptyResponse(result: {
  error?: unknown;
  response: Response;
}): Promise<void> {
  if (!result.response.ok) {
    unwrap(result);
  }
}

export function usePendingProposals(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.proposals(
        projectIdValue.value,
        "PENDING",
        0,
        PROPOSALS_PAGE_SIZE,
      ),
    ),
    enabled: computed(() => projectIdValue.value.length > 0),
    queryFn: () =>
      listProposals(
        client,
        projectIdValue.value,
        "PENDING",
        0,
        PROPOSALS_PAGE_SIZE,
      ),
    refetchInterval: PROPOSALS_POLL_INTERVAL_MS,
    refetchOnWindowFocus: "always",
  });
}

export function useProposals(
  projectId: MaybeRefOrGetter<string>,
  state: MaybeRefOrGetter<ChangeProposalState>,
  enabled: MaybeRefOrGetter<boolean> = true,
) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));
  const stateValue = computed(() => toValue(state));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.proposals(
        projectIdValue.value,
        stateValue.value,
        0,
        PROPOSALS_PAGE_SIZE,
      ),
    ),
    enabled: computed(
      () => toValue(enabled) && projectIdValue.value.length > 0,
    ),
    queryFn: () =>
      listProposals(
        client,
        projectIdValue.value,
        stateValue.value,
        0,
        PROPOSALS_PAGE_SIZE,
      ),
  });
}

export function useProposal(
  projectId: MaybeRefOrGetter<string>,
  proposalId: MaybeRefOrGetter<string>,
  enabled: MaybeRefOrGetter<boolean> = true,
) {
  const client = useApiClient();
  const projectIdValue = computed(() => toValue(projectId));
  const proposalIdValue = computed(() => toValue(proposalId));

  return useQuery({
    queryKey: computed(() =>
      queryKeys.proposal(projectIdValue.value, proposalIdValue.value),
    ),
    enabled: computed(
      () =>
        toValue(enabled) &&
        projectIdValue.value.length > 0 &&
        proposalIdValue.value.length > 0,
    ),
    queryFn: () =>
      getProposal(client, projectIdValue.value, proposalIdValue.value),
  });
}

export function useProposalActions(projectId: MaybeRefOrGetter<string>) {
  const client = useApiClient();
  const queryClient = useQueryClient();
  const projectIdValue = computed(() => toValue(projectId));

  async function invalidateRelatedQueries(): Promise<void> {
    const id = projectIdValue.value;
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.proposalsAll(id) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.revisionsAll(id) }),
      queryClient.invalidateQueries({
        queryKey: [...queryKeys.project(id), "hierarchy"],
      }),
    ]);
  }

  const approve = useMutation({
    mutationFn: (input: { proposalId: string; expectedHead: number }) =>
      approveProposal(
        client,
        projectIdValue.value,
        input.proposalId,
        input.expectedHead,
      ),
    onSuccess: invalidateRelatedQueries,
  });
  const reject = useMutation({
    mutationFn: (proposalId: string) =>
      rejectProposal(client, projectIdValue.value, proposalId),
    onSuccess: invalidateRelatedQueries,
  });
  const withdraw = useMutation({
    mutationFn: (proposalId: string) =>
      withdrawProposal(client, projectIdValue.value, proposalId),
    onSuccess: invalidateRelatedQueries,
  });
  const resolve = useMutation({
    mutationFn: (input: {
      proposalId: string;
      body: ResolveProposalRequest;
    }) =>
      resolveProposal(
        client,
        projectIdValue.value,
        input.proposalId,
        input.body,
      ),
    onSuccess: invalidateRelatedQueries,
  });

  return { approve, reject, withdraw, resolve };
}
