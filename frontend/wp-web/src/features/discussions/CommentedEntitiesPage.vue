<script setup lang="ts">
import type { components } from "@wp/api-types";
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useRoute } from "vue-router";
import {
  entityTypeToKind,
  type EntityTypeName,
} from "@/features/workspace/hierarchyKinds";
import { problemMessage } from "@/shared/api/problem";
import {
  COMMENTED_ENTITIES_PAGE_SIZE,
  useCommentedEntities,
} from "./api";

type CommentedEntityResponse =
  components["schemas"]["CommentedEntityResponse"];

const { t, locale } = useI18n();
const route = useRoute();

const projectId = computed(() => {
  const raw = route.params.projectId;
  return typeof raw === "string" ? raw : "";
});

const currentPage = ref(1);
const backendPage = computed(() => Math.max(0, currentPage.value - 1));
const pageSize = COMMENTED_ENTITIES_PAGE_SIZE;

const query = useCommentedEntities(projectId, backendPage, pageSize);
const rows = computed(() => query.data.value?.entities ?? []);
const total = computed(() => query.data.value?.total ?? 0);

const dateFormatter = computed(
  () =>
    new Intl.DateTimeFormat(locale.value, {
      dateStyle: "medium",
      timeStyle: "short",
    }),
);

const errorText = computed(() => {
  if (!query.isError.value) {
    return "";
  }
  return problemMessage(query.error.value, t) || t("discussions.loadError");
});

watch(projectId, () => {
  currentPage.value = 1;
});

function formatTs(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return dateFormatter.value.format(date);
}

function onPageChange(page: number): void {
  currentPage.value = page;
}

function toCommentedEntity(
  row: CommentedEntityResponse | Record<string, unknown>,
): CommentedEntityResponse {
  return row as CommentedEntityResponse;
}

function isEntityTypeName(value: string): value is EntityTypeName {
  return entityTypeToKind(value as EntityTypeName) != null;
}

function entityLink(row: CommentedEntityResponse) {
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
</script>

<template>
  <div
    class="commented-entities"
    role="region"
    :aria-label="t('discussions.pageTitle')"
  >
    <h1
      id="commented-entities-heading"
      class="commented-entities__heading"
    >
      {{ t("discussions.pageTitle") }}
    </h1>

    <section
      :aria-labelledby="'commented-entities-heading'"
      :aria-busy="query.isFetching.value ? 'true' : 'false'"
      v-loading="query.isPending.value"
    >
      <div
        v-if="query.isError.value"
        class="commented-entities__status"
        role="alert"
      >
        <p>{{ errorText }}</p>
        <el-button
          type="primary"
          @click="query.refetch()"
        >
          {{ t("discussions.retry") }}
        </el-button>
      </div>

      <el-empty
        v-else-if="!query.isFetching.value && rows.length === 0"
        :description="t('discussions.emptyCommented')"
      />

      <template v-else-if="rows.length > 0">
        <el-table
          :data="rows"
          stripe
          empty-text=""
        >
          <el-table-column
            :label="t('discussions.entity')"
            min-width="220"
          >
            <template #default="{ row }">
              <RouterLink
                v-if="entityLink(toCommentedEntity(row)) !== null"
                class="commented-entities__entity"
                :to="entityLink(toCommentedEntity(row))!"
              >
                {{ toCommentedEntity(row).entity }}
              </RouterLink>
              <span v-else>{{ toCommentedEntity(row).entity }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="entityType"
            :label="t('discussions.entityType')"
            width="140"
          />
          <el-table-column
            prop="totalThreadCount"
            :label="t('discussions.threads')"
            width="100"
          />
          <el-table-column
            prop="openThreadCount"
            :label="t('discussions.openThreads')"
            width="120"
          />
          <el-table-column
            prop="totalCommentCount"
            :label="t('discussions.comments')"
            width="100"
          />
          <el-table-column
            :label="t('discussions.lastModified')"
            width="180"
          >
            <template #default="{ row }">
              {{ formatTs(toCommentedEntity(row).lastModified) }}
            </template>
          </el-table-column>
          <el-table-column
            prop="lastModifiedBy"
            :label="t('discussions.lastModifiedBy')"
            width="140"
          />
        </el-table>

        <el-pagination
          v-if="total > pageSize"
          class="commented-entities__pager"
          layout="prev, pager, next"
          :current-page="currentPage"
          :page-size="pageSize"
          :total="total"
          @current-change="onPageChange"
        />
      </template>
    </section>
  </div>
</template>

<style scoped>
.commented-entities {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  padding: 1rem;
}

.commented-entities__heading {
  margin: 0;
  font-size: 1.25rem;
}

.commented-entities__status {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
  align-items: flex-start;
}

.commented-entities__entity {
  color: var(--el-color-primary);
  text-decoration: none;
  word-break: break-all;
  padding: 0.25rem 0.125rem;
  min-height: 24px;
  display: inline-block;
}

.commented-entities__entity:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.commented-entities__pager {
  margin-top: 1rem;
  justify-content: flex-end;
}
</style>
