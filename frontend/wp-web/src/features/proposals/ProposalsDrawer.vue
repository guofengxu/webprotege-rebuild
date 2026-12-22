<script setup lang="ts">
import { useQuery } from "@tanstack/vue-query";
import { computed, nextTick, ref } from "vue";
import { useI18n } from "vue-i18n";
import { fetchRevisions } from "@/features/history/api";
import { useApiClient } from "@/shared/api/client";
import { problemMessage } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";
import {
  PROPOSAL_STATES,
  useProposals,
  type ChangeProposalState,
} from "./api";
import ProposalDetail from "./ProposalDetail.vue";

const visible = defineModel<boolean>({ default: false });

const props = defineProps<{
  projectId: string;
}>();

const { t, te, locale } = useI18n();
const client = useApiClient();
const stateFilter = ref<ChangeProposalState>("PENDING");
const selectedProposalId = ref<string | null>(null);
const drawerActive = computed(
  () => visible.value && props.projectId.length > 0,
);

const listQuery = useProposals(
  () => props.projectId,
  stateFilter,
  drawerActive,
);
const revisionsQuery = useQuery({
  queryKey: computed(() => queryKeys.revisions(props.projectId, 0, 1)),
  enabled: drawerActive,
  queryFn: () => fetchRevisions(client, props.projectId, 0, 1),
});

const items = computed(() => listQuery.data.value?.proposals ?? []);
const currentRevision = computed((): number | null => {
  if (!revisionsQuery.isSuccess.value) {
    return null;
  }
  return revisionsQuery.data.value?.revisions[0]?.revNo ?? 0;
});
const loadError = computed(() => {
  if (!listQuery.isError.value) {
    return "";
  }
  return problemMessage(listQuery.error.value, t);
});
const revisionError = computed(() => {
  if (!revisionsQuery.isError.value) {
    return "";
  }
  return problemMessage(revisionsQuery.error.value, t);
});

const dateFormatter = computed(
  () =>
    new Intl.DateTimeFormat(locale.value, {
      dateStyle: "medium",
      timeStyle: "short",
    }),
);

function formatDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return dateFormatter.value.format(date);
}

function toolLabel(tool: string): string {
  const key = `proposals.tools.${tool}`;
  return te(key) ? t(key) : tool;
}

function stateLabel(state: ChangeProposalState): string {
  return t(`proposals.states.${state}`);
}

async function openDetail(proposalId: string): Promise<void> {
  selectedProposalId.value = proposalId;
  await nextTick();
  document
    .querySelector<HTMLButtonElement>("[data-testid='proposals-back']")
    ?.focus();
}

async function closeDetail(): Promise<void> {
  const proposalId = selectedProposalId.value;
  selectedProposalId.value = null;
  await nextTick();
  if (proposalId !== null) {
    document
      .querySelector<HTMLButtonElement>(
        `[data-testid="proposal-open-${proposalId}"]`,
      )
      ?.focus();
  }
}

function onDrawerClosed(): void {
  selectedProposalId.value = null;
}
</script>

<template>
  <el-drawer
    id="project-proposals-drawer"
    v-model="visible"
    class="proposals-drawer-panel"
    :title="t('proposals.drawerTitle')"
    size="min(28rem, 100%)"
    @closed="onDrawerClosed"
  >
    <div
      v-if="selectedProposalId"
      class="proposals-drawer"
    >
      <el-button
        class="proposals-drawer__back"
        data-testid="proposals-back"
        @click="closeDetail"
      >
        {{ t("proposals.backToList") }}
      </el-button>
      <ProposalDetail
        :project-id="projectId"
        :proposal-id="selectedProposalId"
      />
    </div>
    <div
      v-else
      class="proposals-drawer"
    >
      <fieldset class="proposals-drawer__filter">
        <legend>{{ t("proposals.filter") }}</legend>
        <el-radio-group v-model="stateFilter">
          <el-radio
            v-for="state in PROPOSAL_STATES"
            :key="state"
            :value="state"
            :data-testid="`proposals-state-${state}`"
          >
            {{ stateLabel(state) }}
          </el-radio>
        </el-radio-group>
      </fieldset>

      <el-alert
        v-if="loadError"
        type="error"
        show-icon
        :closable="false"
        :title="loadError"
        role="alert"
      />

      <el-alert
        v-if="revisionError"
        type="error"
        show-icon
        :closable="false"
        :title="revisionError"
        role="alert"
      />

      <div
        v-if="listQuery.isPending.value && items.length === 0"
        role="status"
        aria-live="polite"
      >
        {{ t("proposals.loading") }}
      </div>

      <p
        v-else-if="!loadError && items.length === 0"
        class="proposals-drawer__empty"
        role="status"
      >
        {{ t("proposals.empty") }}
      </p>

      <ul
        v-else-if="!loadError && items.length > 0"
        class="proposals-drawer__list"
        :aria-busy="listQuery.isFetching.value ? 'true' : 'false'"
        :aria-label="t('proposals.drawerTitle')"
      >
        <li
          v-for="item in items"
          :key="item.proposalId"
          class="proposals-drawer__item"
        >
          <button
            type="button"
            class="proposals-drawer__open"
            :data-testid="`proposal-open-${item.proposalId}`"
            :aria-label="`${t('proposals.openDetail')}: ${item.summary}`"
            @click="openDetail(item.proposalId)"
          >
            <div class="proposals-drawer__tool">
              {{ toolLabel(item.tool) }}
            </div>
            <p class="proposals-drawer__summary">
              {{ item.summary }}
            </p>
            <dl class="proposals-drawer__meta">
              <div>
                <dt>{{ t("proposals.state") }}</dt>
                <dd>{{ stateLabel(item.state) }}</dd>
              </div>
              <div>
                <dt>{{ t("proposals.proposer") }}</dt>
                <dd>{{ item.proposerId }}</dd>
              </div>
              <div>
                <dt>{{ t("proposals.apiKey") }}</dt>
                <dd>
                  <span v-if="item.apiKeyName">{{ item.apiKeyName }}</span>
                  <span
                    v-if="item.keyRevoked"
                    class="proposals-drawer__revoked"
                  >{{
                    item.apiKeyName
                      ? ` · ${t("proposals.keyRevoked")}`
                      : t("proposals.keyRevoked")
                  }}</span>
                </dd>
              </div>
              <div>
                <dt>{{ t("proposals.createdAt") }}</dt>
                <dd>{{ formatDateTime(item.createdAt) }}</dd>
              </div>
              <div>
                <dt>{{ t("proposals.expiresAt") }}</dt>
                <dd>{{ formatDateTime(item.expiresAt) }}</dd>
              </div>
            </dl>
            <p
              v-if="currentRevision !== null"
              class="proposals-drawer__revision"
            >
              {{
                t("proposals.basedOnRevision", {
                  base: item.baseRevision,
                  current: currentRevision,
                })
              }}
            </p>
          </button>
        </li>
      </ul>
    </div>
  </el-drawer>
</template>

<style scoped>
.proposals-drawer {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 12px);
}

.proposals-drawer__filter {
  margin: 0;
  padding: 0;
  border: 0;
  min-width: 0;
}

.proposals-drawer__filter legend {
  padding: 0;
  margin-bottom: 0.5rem;
  font-weight: 600;
}

.proposals-drawer__filter :deep(.el-radio-group) {
  display: flex;
  flex-wrap: wrap;
  gap: 0.25rem 0.75rem;
}

.proposals-drawer__filter :deep(.el-radio) {
  min-height: 24px;
  margin-right: 0;
}

.proposals-drawer__empty {
  margin: 0;
}

.proposals-drawer__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 12px);
}

.proposals-drawer__back {
  align-self: flex-start;
  min-width: 24px;
  min-height: 24px;
}

.proposals-drawer__item {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  padding-bottom: var(--wp-space-3, 12px);
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.proposals-drawer__open {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  width: 100%;
  margin: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  min-height: 24px;
}

.proposals-drawer__open:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.proposals-drawer__item:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.proposals-drawer__tool {
  font-weight: 600;
}

.proposals-drawer__summary {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.proposals-drawer__meta {
  display: grid;
  gap: 0.25rem 1rem;
  margin: 0;
}

.proposals-drawer__meta > div {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 0.5rem;
}

.proposals-drawer__meta dt {
  color: var(--el-text-color-secondary);
}

.proposals-drawer__meta dd {
  margin: 0;
}

.proposals-drawer__revoked {
  color: var(--el-color-danger);
}

.proposals-drawer__revision {
  margin: 0;
  font-weight: 600;
}
</style>

<style>
.proposals-drawer-panel .el-drawer__close-btn {
  min-width: 24px;
  min-height: 24px;
}

.proposals-drawer-panel .el-drawer__close-btn:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
</style>
