<script setup lang="ts">
import { useQuery } from "@tanstack/vue-query";
import { ElMessageBox } from "element-plus";
import { computed, ref } from "vue";
import { useI18n } from "vue-i18n";
import { useCurrentUser } from "@/features/auth/useAuth";
import { fetchRevisions } from "@/features/history/api";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import { useApiClient } from "@/shared/api/client";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";
import {
  useProposal,
  useProposalActions,
  type ChangeProposalState,
} from "./api";

const VIEW_STALE = "PROPOSAL_VIEW_STALE";

const props = defineProps<{
  projectId: string;
  proposalId: string;
}>();

const { t, te, locale } = useI18n();
const client = useApiClient();
const currentUser = useCurrentUser();
const { permission } = useProjectPermissions(() => props.projectId);
const editPermission = permission("EDIT_ONTOLOGY");
const actions = useProposalActions(() => props.projectId);
const detailQuery = useProposal(
  () => props.projectId,
  () => props.proposalId,
);
const revisionsQuery = useQuery({
  queryKey: computed(() => queryKeys.revisions(props.projectId, 0, 1)),
  queryFn: () => fetchRevisions(client, props.projectId, 0, 1),
  enabled: computed(() => props.projectId.length > 0),
});

const actionError = ref("");
const resolveOpen = ref(false);
const resolveOutcome = ref<"APPLIED" | "ABANDONED">("APPLIED");
const openSections = ref<string[]>([]);
const actionLocked = ref(false);

const detail = computed(() => detailQuery.data.value);
const currentRevision = computed((): number | null => {
  if (!revisionsQuery.isSuccess.value) {
    return null;
  }
  return revisionsQuery.data.value?.revisions[0]?.revNo ?? 0;
});
const loadError = computed(() => {
  if (!detailQuery.isError.value) {
    return "";
  }
  return problemMessage(detailQuery.error.value, t);
});
const revisionError = computed(() => {
  if (!revisionsQuery.isError.value) {
    return "";
  }
  return problemMessage(revisionsQuery.error.value, t);
});
const currentUserId = computed(() => currentUser.data.value?.userId ?? null);
const userReady = computed(
  () => currentUser.isSuccess.value || currentUser.isError.value,
);
const isProposer = computed(
  () =>
    currentUserId.value !== null &&
    detail.value !== undefined &&
    detail.value.proposerId === currentUserId.value,
);
const canEdit = computed(() => editPermission.value === "allowed");
const isPendingLive = computed(() => {
  const row = detail.value;
  if (row === undefined || row.state !== "PENDING") {
    return false;
  }
  const expires = Date.parse(row.expiresAt);
  return !Number.isNaN(expires) && expires > Date.now();
});
const showApprove = computed(
  () =>
    isPendingLive.value &&
    detail.value !== undefined &&
    !detail.value.keyRevoked &&
    canEdit.value &&
    currentRevision.value !== null,
);
const showReject = computed(
  () => isPendingLive.value && canEdit.value && userReady.value && !isProposer.value,
);
const showWithdraw = computed(
  () => isPendingLive.value && userReady.value && isProposer.value,
);
const showResolve = computed(
  () => detail.value?.state === "UNKNOWN" && canEdit.value,
);
const formattedArguments = computed(() =>
  JSON.stringify(detail.value?.arguments ?? {}, null, 2),
);
const dateFormatter = computed(
  () =>
    new Intl.DateTimeFormat(locale.value, {
      dateStyle: "medium",
      timeStyle: "short",
    }),
);
const actionBusy = computed(
  () =>
    actionLocked.value ||
    actions.approve.isPending.value ||
    actions.reject.isPending.value ||
    actions.withdraw.isPending.value ||
    actions.resolve.isPending.value,
);
const canConfirmApplied = computed(
  () =>
    resolveOutcome.value !== "APPLIED" || currentRevision.value !== null,
);

function toolLabel(tool: string): string {
  const key = `proposals.tools.${tool}`;
  return te(key) ? t(key) : tool;
}

function stateLabel(state: ChangeProposalState): string {
  return t(`proposals.states.${state}`);
}

function formatDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return dateFormatter.value.format(date);
}

function actionErrorMessage(error: unknown): string {
  if (error instanceof ApiError && error.code !== undefined) {
    const key = `proposals.errors.${error.code}`;
    if (te(key)) {
      return t(key);
    }
  }
  return problemMessage(error, t);
}

async function runAction(work: () => Promise<unknown>): Promise<boolean> {
  if (actionLocked.value) {
    return false;
  }
  actionLocked.value = true;
  actionError.value = "";
  try {
    await work();
    return true;
  } catch (error) {
    actionError.value = actionErrorMessage(error);
    if (error instanceof ApiError && error.code === VIEW_STALE) {
      await Promise.all([detailQuery.refetch(), revisionsQuery.refetch()]);
    }
    return false;
  } finally {
    actionLocked.value = false;
  }
}

async function approve(): Promise<void> {
  const row = detail.value;
  const head = currentRevision.value;
  if (
    row === undefined ||
    head === null ||
    !showApprove.value ||
    actionLocked.value
  ) {
    return;
  }
  actionLocked.value = true;
  try {
    await ElMessageBox.confirm(
      t("proposals.approveConfirm", { summary: row.summary }),
      t("proposals.approve"),
      { type: "warning" },
    );
  } catch {
    return;
  } finally {
    actionLocked.value = false;
  }
  await runAction(() =>
    actions.approve.mutateAsync({
      proposalId: props.proposalId,
      expectedHead: head,
    }),
  );
}

async function reject(): Promise<void> {
  if (!showReject.value) {
    return;
  }
  await runAction(() => actions.reject.mutateAsync(props.proposalId));
}

async function withdraw(): Promise<void> {
  if (!showWithdraw.value) {
    return;
  }
  await runAction(() => actions.withdraw.mutateAsync(props.proposalId));
}

function openResolve(): void {
  if (!showResolve.value) {
    return;
  }
  resolveOutcome.value = "APPLIED";
  actionError.value = "";
  resolveOpen.value = true;
}

async function confirmResolve(): Promise<void> {
  if (!showResolve.value || !canConfirmApplied.value) {
    return;
  }
  const head = currentRevision.value;
  const body =
    resolveOutcome.value === "APPLIED" && head !== null
      ? { outcome: "APPLIED" as const, revision: head }
      : { outcome: "ABANDONED" as const };
  const succeeded = await runAction(() =>
    actions.resolve.mutateAsync({
      proposalId: props.proposalId,
      body,
    }),
  );
  if (succeeded) {
    resolveOpen.value = false;
  }
}
</script>

<template>
  <div class="proposal-detail">
    <el-alert
      v-if="loadError"
      type="error"
      show-icon
      :closable="false"
      :title="loadError"
      role="alert"
    />

    <div
      v-if="detailQuery.isPending.value && !detail"
      role="status"
      aria-live="polite"
    >
      {{ t("proposals.loadingDetail") }}
    </div>

    <template v-else-if="detail">
      <dl class="proposal-detail__meta">
        <div>
          <dt>{{ t("proposals.summary") }}</dt>
          <dd class="proposal-detail__text">
            {{ detail.summary }}
          </dd>
        </div>
        <div>
          <dt>{{ t("proposals.state") }}</dt>
          <dd>{{ stateLabel(detail.state) }}</dd>
        </div>
        <div>
          <dt>{{ t("proposals.tool") }}</dt>
          <dd>{{ toolLabel(detail.tool) }}</dd>
        </div>
        <div>
          <dt>{{ t("proposals.proposer") }}</dt>
          <dd>{{ detail.proposerId }}</dd>
        </div>
        <div>
          <dt>{{ t("proposals.createdAt") }}</dt>
          <dd>{{ formatDateTime(detail.createdAt) }}</dd>
        </div>
        <div>
          <dt>{{ t("proposals.expiresAt") }}</dt>
          <dd>{{ formatDateTime(detail.expiresAt) }}</dd>
        </div>
      </dl>
      <p
        v-if="currentRevision !== null"
        class="proposal-detail__revision"
      >
        {{
          t("proposals.basedOnRevision", {
            base: detail.baseRevision,
            current: currentRevision,
          })
        }}
      </p>
      <el-alert
        v-if="revisionError"
        type="error"
        show-icon
        :closable="false"
        :title="revisionError"
        role="alert"
      />

      <section class="proposal-detail__arguments">
        <h3>{{ t("proposals.arguments") }}</h3>
        <pre>{{ formattedArguments }}</pre>
      </section>

      <el-collapse v-model="openSections">
        <el-collapse-item
          :title="t('proposals.agentDescription')"
          name="agent-description"
        >
          <p class="proposal-detail__text">
            {{ detail.description }}
          </p>
        </el-collapse-item>
      </el-collapse>

      <el-alert
        v-if="actionError && !resolveOpen"
        type="error"
        show-icon
        :closable="false"
        :title="actionError"
        role="alert"
      />

      <div class="proposal-detail__actions">
        <el-button
          v-if="showApprove"
          type="primary"
          data-testid="proposal-approve"
          :loading="actions.approve.isPending.value"
          :disabled="actionBusy"
          @click="approve"
        >
          {{ t("proposals.approve") }}
        </el-button>
        <el-button
          v-if="showReject"
          data-testid="proposal-reject"
          :loading="actions.reject.isPending.value"
          :disabled="actionBusy"
          @click="reject"
        >
          {{ t("proposals.reject") }}
        </el-button>
        <el-button
          v-if="showWithdraw"
          data-testid="proposal-withdraw"
          :loading="actions.withdraw.isPending.value"
          :disabled="actionBusy"
          @click="withdraw"
        >
          {{ t("proposals.withdraw") }}
        </el-button>
        <el-button
          v-if="showResolve"
          data-testid="proposal-resolve"
          :disabled="actionBusy"
          @click="openResolve"
        >
          {{ t("proposals.resolve") }}
        </el-button>
      </div>
    </template>

    <el-dialog
      v-model="resolveOpen"
      :title="t('proposals.resolveTitle')"
      width="28rem"
      :append-to-body="true"
      destroy-on-close
    >
      <el-alert
        v-if="actionError"
        type="error"
        show-icon
        :closable="false"
        :title="actionError"
        role="alert"
      />
      <el-radio-group
        v-model="resolveOutcome"
        :aria-label="t('proposals.resolveTitle')"
      >
        <el-radio
          value="APPLIED"
          data-testid="proposal-resolve-applied"
        >
          {{
            t("proposals.resolveApplied", {
              revision: currentRevision ?? "—",
            })
          }}
        </el-radio>
        <el-radio
          value="ABANDONED"
          data-testid="proposal-resolve-abandoned"
        >
          {{ t("proposals.resolveAbandoned") }}
        </el-radio>
      </el-radio-group>
      <template #footer>
        <el-button @click="resolveOpen = false">
          {{ t("proposals.cancel") }}
        </el-button>
        <el-button
          type="primary"
          data-testid="proposal-resolve-confirm"
          :loading="actions.resolve.isPending.value"
          :disabled="!canConfirmApplied"
          @click="confirmResolve"
        >
          {{ t("proposals.resolveConfirm") }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.proposal-detail {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 12px);
}

.proposal-detail__meta {
  display: grid;
  gap: 0.35rem 1rem;
  margin: 0;
}

.proposal-detail__meta > div {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 0.5rem;
}

.proposal-detail__meta dt {
  color: var(--el-text-color-secondary);
}

.proposal-detail__meta dd {
  margin: 0;
}

.proposal-detail__text {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.proposal-detail__revision {
  margin: 0;
  font-weight: 600;
}

.proposal-detail__arguments h3 {
  margin: 0 0 0.5rem;
  font-size: 1rem;
}

.proposal-detail__arguments pre {
  margin: 0;
  padding: 0.75rem;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

.proposal-detail__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
}

.proposal-detail__actions :deep(.el-button) {
  min-width: 24px;
  min-height: 24px;
}

.proposal-detail :deep(.el-collapse-item__header) {
  min-height: 24px;
}

.proposal-detail :deep(.el-collapse-item__header:focus-visible) {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
</style>
