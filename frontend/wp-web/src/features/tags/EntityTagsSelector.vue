<script setup lang="ts">
import type { ProjectTagResponse } from "@wp/api-types";
import { ElMessage } from "element-plus";
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import { ApiError, problemMessage } from "@/shared/api/problem";
import {
  useEntityTags,
  useProjectTags,
  useUpdateEntityTags,
} from "./api";

const props = defineProps<{
  projectId: string;
  entity: string;
  entityType: string;
  displayName: string;
}>();

const emit = defineEmits<{
  updated: [tags: readonly ProjectTagResponse[]];
}>();

const visible = defineModel<boolean>({ default: false });

const { t } = useI18n();
const { permission } = useProjectPermissions(() => props.projectId);
const editPermission = permission("EDIT_ENTITY_TAGS");
const selectedIds = ref<string[]>([]);
const fromIds = ref<string[]>([]);
const submitError = ref("");
let submitLock = false;

const canEdit = computed(() => editPermission.value === "allowed");
const permissionDenied = computed(() => editPermission.value === "denied");

const catalogueQuery = useProjectTags(() => props.projectId, {
  enabled: () => visible.value,
});
const entityQuery = useEntityTags(
  () => props.projectId,
  () => props.entity,
  () => props.entityType,
  { enabled: () => visible.value },
);
const updateTags = useUpdateEntityTags(() => props.projectId);

const catalogue = computed(() => catalogueQuery.data.value ?? []);
const saving = computed(() => updateTags.isPending.value);
const pending = computed(
  () =>
    catalogueQuery.isFetching.value ||
    entityQuery.isFetching.value ||
    saving.value,
);
const loadError = computed(() => {
  if (catalogueQuery.isError.value) {
    return problemMessage(catalogueQuery.error.value, t);
  }
  if (entityQuery.isError.value) {
    return problemMessage(entityQuery.error.value, t);
  }
  return "";
});
const queriesReady = computed(
  () =>
    catalogueQuery.isSuccess.value &&
    entityQuery.isSuccess.value &&
    loadError.value.length === 0,
);
const canApply = computed(
  () => canEdit.value && queriesReady.value && !pending.value,
);

watch(
  () => entityQuery.data.value,
  (data) => {
    if (!visible.value || data === undefined) {
      return;
    }
    const ids = data.tags.map((tag) => tag.tagId);
    selectedIds.value = [...ids];
    fromIds.value = [...ids];
  },
  { immediate: true },
);

watch(visible, (open) => {
  submitError.value = "";
  if (!open) {
    return;
  }
  const data = entityQuery.data.value;
  if (data === undefined) {
    return;
  }
  const ids = data.tags.map((tag) => tag.tagId);
  selectedIds.value = [...ids];
  fromIds.value = [...ids];
});

async function onApply(): Promise<void> {
  if (!canApply.value || submitLock) {
    return;
  }
  submitLock = true;
  submitError.value = "";
  try {
    const saved = await updateTags.mutateAsync({
      entity: props.entity,
      entityType: props.entityType,
      from: [...fromIds.value],
      to: [...selectedIds.value],
    });
    fromIds.value = saved.tags.map((tag) => tag.tagId);
    selectedIds.value = [...fromIds.value];
    emit("updated", saved.tags);
    ElMessage.success(t("tags.selectorSuccess"));
    visible.value = false;
  } catch (error) {
    if (error instanceof ApiError && error.code === "PERMISSION_DENIED") {
      submitError.value = problemMessage(error, t);
      return;
    }
    submitError.value = problemMessage(error, t);
  } finally {
    submitLock = false;
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="t('tags.selectorTitle', { name: displayName })"
    width="28rem"
    destroy-on-close
  >
    <p class="entity-tags-selector__hint">
      {{ t("tags.selectorHint") }}
    </p>
    <el-alert
      v-if="permissionDenied"
      :title="t('tags.menuForbidden')"
      type="info"
      show-icon
      :closable="false"
      role="status"
    />
    <el-alert
      v-else-if="submitError || loadError"
      :title="submitError || loadError || t('tags.selectorLoadError')"
      type="error"
      show-icon
      :closable="false"
      role="alert"
    />
    <p
      v-else-if="pending && catalogue.length === 0"
      role="status"
    >
      {{ t("tags.selectorLoading") }}
    </p>
    <el-checkbox-group
      v-else
      v-model="selectedIds"
      class="entity-tags-selector__list"
      :disabled="!canEdit || pending"
      :aria-label="t('tags.selectorTitle', { name: displayName })"
    >
      <el-checkbox
        v-for="tag in catalogue"
        :key="tag.tagId"
        :value="tag.tagId"
        :label="tag.tagId"
        :data-testid="`entity-tag-${tag.tagId}`"
      >
        {{ tag.label }}
      </el-checkbox>
    </el-checkbox-group>

    <template #footer>
      <el-button @click="visible = false">
        {{ t("tags.selectorCancel") }}
      </el-button>
      <el-button
        type="primary"
        :disabled="!canApply"
        :loading="saving"
        @click="onApply"
      >
        {{ saving ? t("tags.selectorSaving") : t("tags.selectorSave") }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.entity-tags-selector__hint {
  margin: 0 0 var(--wp-space-3, 0.75rem);
  color: var(--wp-color-text-secondary, #667085);
  font-size: var(--wp-font-size-sm, 0.875rem);
}

.entity-tags-selector__list {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-2, 0.5rem);
}
</style>
