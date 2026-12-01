<script setup lang="ts">
import type { EntityWatchResponse } from "@wp/api-types";
import { ElMessage } from "element-plus";
import { computed, nextTick, ref } from "vue";
import { useI18n } from "vue-i18n";
import { useRoute } from "vue-router";
import {
  entityTypeToKind,
  type EntityTypeName,
} from "@/features/workspace/hierarchyKinds";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { useMyWatches, useSetEntityWatch } from "./api";

const { t } = useI18n();
const route = useRoute();

const projectId = computed(() => {
  const raw = route.params.projectId;
  return typeof raw === "string" ? raw : "";
});

const query = useMyWatches(projectId);
const setWatch = useSetEntityWatch(projectId);
const saving = computed(() => setWatch.isPending.value);
const rows = computed(() => query.data.value ?? []);
const liveMessage = ref("");
const headingRef = ref<HTMLElement | null>(null);

const errorText = computed(() => {
  if (!query.isError.value) {
    return "";
  }
  return problemMessage(query.error.value, t) || t("watches.loadError");
});

function toWatch(row: EntityWatchResponse | Record<string, unknown>): EntityWatchResponse {
  return row as EntityWatchResponse;
}

function isEntityTypeName(value: string): value is EntityTypeName {
  return entityTypeToKind(value as EntityTypeName) != null;
}

function entityLink(row: EntityWatchResponse) {
  if (!isEntityTypeName(row.entityType) || projectId.value === "") {
    return null;
  }
  const kind = entityTypeToKind(row.entityType);
  if (kind == null) {
    return null;
  }
  return {
    path: `/projects/${projectId.value}/${kind}`,
    query: { entity: row.entity },
  };
}

function entityTypeLabel(entityType: string): string {
  if (
    entityType === "CLASS" ||
    entityType === "OBJECT_PROPERTY" ||
    entityType === "DATA_PROPERTY" ||
    entityType === "ANNOTATION_PROPERTY" ||
    entityType === "NAMED_INDIVIDUAL"
  ) {
    return t(`watches.entityTypes.${entityType}`);
  }
  return entityType;
}

function watchTypeLabel(watchType: EntityWatchResponse["watchType"]): string {
  if (watchType === "ENTITY") {
    return t("watches.entity");
  }
  if (watchType === "BRANCH") {
    return t("watches.branch");
  }
  return t("watches.none");
}

function rowKey(row: EntityWatchResponse | Record<string, unknown>): string {
  const watch = toWatch(row);
  return `${watch.entityType}:${watch.entity}`;
}

async function unwatch(row: EntityWatchResponse): Promise<void> {
  if (saving.value) {
    return;
  }
  try {
    await setWatch.mutateAsync({
      entity: row.entity,
      entityType: row.entityType,
      watchType: null,
    });
    const message = t("watches.unwatchSuccess", { name: row.displayName });
    liveMessage.value = message;
    ElMessage.success(message);
    await nextTick();
    headingRef.value?.focus();
  } catch (error) {
    ElMessage.error(
      error instanceof ApiError
        ? problemMessage(error, t) || t("watches.actionError")
        : problemMessage(error, t),
    );
  }
}
</script>

<template>
  <div
    class="watches-page"
    role="region"
    :aria-label="t('watches.pageTitle')"
  >
    <h1
      id="watches-heading"
      ref="headingRef"
      class="watches-page__heading"
      tabindex="-1"
    >
      {{ t("watches.pageTitle") }}
    </h1>

    <p
      class="visually-hidden"
      aria-live="polite"
    >
      {{ liveMessage }}
    </p>

    <section
      v-loading="query.isPending.value"
      :aria-labelledby="'watches-heading'"
      :aria-busy="query.isFetching.value ? 'true' : 'false'"
    >
      <div
        v-if="query.isError.value"
        class="watches-page__status"
        role="alert"
      >
        <p>{{ errorText }}</p>
        <el-button
          type="primary"
          @click="query.refetch()"
        >
          {{ t("watches.retry") }}
        </el-button>
      </div>

      <el-empty
        v-else-if="!query.isFetching.value && rows.length === 0"
        :description="t('watches.empty')"
      />

      <el-table
        v-else-if="rows.length > 0"
        :data="rows"
        stripe
        empty-text=""
        :row-key="rowKey"
        :aria-label="t('watches.listLabel')"
      >
        <el-table-column
          :label="t('watches.displayName')"
          min-width="220"
        >
          <template #default="{ row }">
            <RouterLink
              v-if="entityLink(toWatch(row)) !== null"
              class="watches-page__entity"
              :to="entityLink(toWatch(row))!"
              :aria-label="t('watches.openEntityNamed', { name: toWatch(row).displayName })"
            >
              {{ toWatch(row).displayName }}
            </RouterLink>
            <span v-else>{{ toWatch(row).displayName }}</span>
          </template>
        </el-table-column>
        <el-table-column
          :label="t('watches.entityType')"
          width="140"
        >
          <template #default="{ row }">
            {{ entityTypeLabel(toWatch(row).entityType) }}
          </template>
        </el-table-column>
        <el-table-column
          :label="t('watches.watchType')"
          width="140"
        >
          <template #default="{ row }">
            {{ watchTypeLabel(toWatch(row).watchType) }}
          </template>
        </el-table-column>
        <el-table-column
          :label="t('watches.actions')"
          width="140"
        >
          <template #default="{ row }">
            <el-button
              size="small"
              :disabled="saving"
              :aria-label="t('watches.unwatchNamed', { name: toWatch(row).displayName })"
              @click="unwatch(toWatch(row))"
            >
              {{ t("watches.unwatch") }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.watches-page {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  padding: 1rem;
}

.watches-page__heading {
  margin: 0;
  font-size: 1.25rem;
}

.watches-page__heading:focus {
  outline: none;
}

.watches-page__heading:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.watches-page__status {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
  align-items: flex-start;
}

.watches-page__entity {
  color: var(--el-color-primary);
  text-decoration: none;
  word-break: break-all;
  padding: 0.25rem 0.125rem;
  min-height: 24px;
  display: inline-block;
}

.watches-page__entity:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
</style>
