<script setup lang="ts">
import type { ProjectTagResponse, SetProjectTagRequest } from "@wp/api-types";
import { ElMessage } from "element-plus";
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import {
  useProjectPermissions,
  type PermissionState,
} from "@/features/permissions/useProjectPermissions";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { useProjectTags, useSetProjectTags } from "./api";

type TagDraft = {
  readonly id: string;
  readonly tagId: string | null;
  label: string;
  description: string;
  color: string;
  backgroundColor: string;
};

const props = defineProps<{ projectId: string }>();
const emit = defineEmits<{ "update:dirty": [value: boolean] }>();

const { t } = useI18n();
const { permission } = useProjectPermissions(() => props.projectId);
const editPermissionRaw = permission("EDIT_PROJECT_TAGS");
const forbiddenByServer = ref(false);
const rows = ref<TagDraft[]>([]);
const formError = ref("");
const seeded = ref(false);
let rowSeq = 0;
let submitLock = false;
let baseline = "";

watch(editPermissionRaw, (state) => {
  if (state === "allowed") {
    forbiddenByServer.value = false;
  }
});

const editPermission = computed((): PermissionState =>
  forbiddenByServer.value ? "denied" : editPermissionRaw.value,
);
const readOnly = computed(
  () =>
    editPermission.value === "denied" || editPermission.value === "pending",
);
const tagsQuery = useProjectTags(() => props.projectId);
const saveTags = useSetProjectTags(() => props.projectId);
const pending = computed(() => saveTags.isPending.value);
const loading = computed(
  () => tagsQuery.isPending.value && tagsQuery.data.value === undefined,
);
const loadFailed = computed(() => tagsQuery.isError.value);
const isDirty = computed(() => serialize(rows.value) !== baseline);

watch(
  isDirty,
  (dirty) => emit("update:dirty", dirty && !readOnly.value),
  { immediate: true },
);

watch(
  () => tagsQuery.data.value,
  (tags) => {
    if (tags === undefined) {
      return;
    }
    if (seeded.value && isDirty.value && !readOnly.value) {
      return;
    }
    rows.value = tags.map(toDraft);
    baseline = serialize(rows.value);
    formError.value = "";
    seeded.value = true;
  },
  { immediate: true },
);

function addRow(): void {
  if (!readOnly.value) {
    rows.value = [...rows.value, createDraft(null, "", "", "", "")];
  }
}

function removeRow(id: string): void {
  if (!readOnly.value) {
    rows.value = rows.value.filter((row) => row.id !== id);
  }
}

function patch(
  id: string,
  field: keyof Omit<TagDraft, "id" | "tagId">,
  value: string,
): void {
  rows.value = rows.value.map((row) =>
    row.id === id ? { ...row, [field]: value } : row,
  );
  formError.value = "";
}

async function onSubmit(): Promise<void> {
  if (readOnly.value || submitLock || pending.value) {
    return;
  }
  submitLock = true;
  formError.value = "";
  try {
    const error = validate(rows.value);
    if (error !== undefined) {
      formError.value = error;
      return;
    }
    try {
      const saved = await saveTags.mutateAsync(toRequests(rows.value));
      rows.value = saved.map(toDraft);
      baseline = serialize(rows.value);
      ElMessage.success(t("tags.saveSuccess"));
    } catch (caught) {
      if (caught instanceof ApiError && caught.status === 403) {
        forbiddenByServer.value = true;
        emit("update:dirty", false);
        return;
      }
      formError.value = problemMessage(caught, t);
    }
  } finally {
    submitLock = false;
  }
}

function createDraft(
  tagId: string | null,
  label: string,
  description: string,
  color: string,
  backgroundColor: string,
): TagDraft {
  rowSeq += 1;
  return {
    id: tagId ?? `new-${rowSeq}`,
    tagId,
    label,
    description,
    color,
    backgroundColor,
  };
}

function toDraft(tag: ProjectTagResponse): TagDraft {
  return createDraft(
    tag.tagId,
    tag.label,
    tag.description,
    tag.color ?? "",
    tag.backgroundColor ?? "",
  );
}

function toRequests(drafts: readonly TagDraft[]): SetProjectTagRequest[] {
  return drafts.map((row) => ({
    ...(row.tagId !== null ? { tagId: row.tagId } : {}),
    label: row.label.trim(),
    description: row.description,
    color: row.color.trim() || null,
    backgroundColor: row.backgroundColor.trim() || null,
  }));
}

function serialize(drafts: readonly TagDraft[]): string {
  return JSON.stringify(
    drafts.map(({ tagId, label, description, color, backgroundColor }) => ({
      tagId,
      label,
      description,
      color,
      backgroundColor,
    })),
  );
}

function validate(drafts: readonly TagDraft[]): string | undefined {
  const seen = new Set<string>();
  for (const row of drafts) {
    const label = row.label.trim();
    if (label.length === 0) {
      return t("tags.labelRequired");
    }
    const key = label.toLowerCase();
    if (seen.has(key)) {
      return t("tags.labelDuplicate");
    }
    seen.add(key);
  }
  return undefined;
}
</script>

<template>
  <div class="project-tags-tab">
    <p>{{ t("tags.settingsHint") }}</p>
    <p
      v-if="loading"
      role="status"
    >
      {{ t("tags.loading") }}
    </p>
    <div
      v-else-if="loadFailed"
      role="alert"
    >
      <p>{{ t("tags.loadError") }}</p>
      <el-button
        type="primary"
        @click="tagsQuery.refetch()"
      >
        {{ t("tags.retry") }}
      </el-button>
    </div>
    <form
      v-else
      @submit.prevent="onSubmit"
    >
      <el-alert
        v-if="formError"
        :title="formError"
        type="error"
        show-icon
        :closable="false"
      />
      <el-alert
        v-else-if="editPermission === 'denied'"
        :title="t('tags.readOnlyDenied')"
        type="info"
        show-icon
        :closable="false"
        role="status"
      />
      <p v-if="rows.length === 0">
        {{ t("tags.empty") }}
      </p>
      <div
        v-for="(row, index) in rows"
        :key="row.id"
        class="project-tags-tab__row"
      >
        <div class="project-tags-tab__row-head">
          <strong>{{ row.label.trim() || t("tags.newTagRow", { n: index + 1 }) }}</strong>
          <el-button
            v-if="!readOnly"
            text
            type="danger"
            :aria-label="t('tags.removeNamed', { label: row.label || index + 1 })"
            :disabled="pending"
            @click="removeRow(row.id)"
          >
            {{ t("tags.remove") }}
          </el-button>
        </div>
        <label>
          {{ t("tags.label") }}
          <el-input
            :model-value="row.label"
            :name="`label-${row.id}`"
            :disabled="readOnly || pending"
            @update:model-value="patch(row.id, 'label', String($event))"
          />
        </label>
        <label>
          {{ t("tags.description") }}
          <el-input
            :model-value="row.description"
            type="textarea"
            :rows="2"
            :name="`description-${row.id}`"
            :disabled="readOnly || pending"
            @update:model-value="patch(row.id, 'description', String($event))"
          />
        </label>
        <div class="project-tags-tab__colors">
          <label>
            {{ t("tags.color") }}
            <el-input
              :model-value="row.color"
              :name="`color-${row.id}`"
              :disabled="readOnly || pending"
              @update:model-value="patch(row.id, 'color', String($event))"
            />
          </label>
          <label>
            {{ t("tags.backgroundColor") }}
            <el-input
              :model-value="row.backgroundColor"
              :name="`backgroundColor-${row.id}`"
              :disabled="readOnly || pending"
              @update:model-value="
                patch(row.id, 'backgroundColor', String($event))
              "
            />
          </label>
        </div>
      </div>
      <div
        v-if="!readOnly"
        class="project-tags-tab__actions"
      >
        <el-button
          :disabled="pending"
          @click="addRow"
        >
          {{ t("tags.add") }}
        </el-button>
        <el-button
          type="primary"
          native-type="submit"
          :disabled="pending || !isDirty"
          :loading="pending"
        >
          {{ pending ? t("tags.saving") : t("tags.save") }}
        </el-button>
      </div>
    </form>
  </div>
</template>

<style scoped>
.project-tags-tab {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  max-width: 40rem;
}
.project-tags-tab__row {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
  padding: 0.75rem;
  border: 1px solid var(--wp-color-border, #d0d5dd);
  border-radius: 0.5rem;
}
.project-tags-tab__row-head,
.project-tags-tab__actions {
  display: flex;
  gap: 0.5rem;
}
.project-tags-tab__row-head {
  justify-content: space-between;
}
.project-tags-tab__colors {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0.5rem;
}
.project-tags-tab label {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  font-size: 0.875rem;
}
</style>
