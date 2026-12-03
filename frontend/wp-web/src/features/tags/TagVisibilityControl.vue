<script setup lang="ts">
import { computed } from "vue";
import { useI18n } from "vue-i18n";
import type { WorkspaceKind } from "@/features/workspace/hierarchyKinds";
import { useProjectTags } from "./api";
import { useTagVisibilityStore } from "./tagVisibilityStore";

const props = defineProps<{
  projectId: string;
  kind: WorkspaceKind;
}>();

void props.kind;

const { t } = useI18n();
const store = useTagVisibilityStore();
const tagsQuery = useProjectTags(() => props.projectId);
const tags = computed(() => tagsQuery.data.value ?? []);
const summary = computed(() =>
  tags.value.length === 0
    ? t("tags.visibilityEmpty")
    : store.hiddenCount === 0
      ? t("tags.visibilityAll")
      : t("tags.visibility"),
);
</script>

<template>
  <el-dropdown trigger="click">
    <el-button
      size="small"
      data-testid="tag-visibility-button"
      :aria-label="t('tags.visibility')"
    >
      {{ summary }}
    </el-button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item
          v-if="tags.length === 0"
          disabled
        >
          {{ t("tags.visibilityEmpty") }}
        </el-dropdown-item>
        <el-dropdown-item
          v-for="tag in tags"
          :key="tag.tagId"
        >
          <el-checkbox
            :model-value="!store.isHidden(tag.tagId)"
            @change="store.setHidden(tag.tagId, $event !== true)"
            @click.stop
          >
            {{ tag.label }}
          </el-checkbox>
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>
