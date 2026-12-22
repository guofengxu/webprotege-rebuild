import { useQuery } from "@tanstack/vue-query";
import type {
  ChangeProposalDetail,
  ChangeProposalItem,
  ChangeProposalPage,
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
