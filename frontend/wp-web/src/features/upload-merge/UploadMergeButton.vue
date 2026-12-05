<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import UploadMergeDialog from "./UploadMergeDialog.vue";

const props = defineProps<{
  projectId: string;
}>();

const { t } = useI18n();
const { permission } = useProjectPermissions(() => props.projectId);
const mergePermission = permission("UPLOAD_AND_MERGE");
const additionsPermission = permission("UPLOAD_AND_MERGE_ADDITIONS");
const dialogOpen = ref(false);

const visible = computed(
  () =>
    mergePermission.value === "allowed" ||
    additionsPermission.value === "allowed",
);

watch(visible, (show) => {
  if (!show) {
    dialogOpen.value = false;
  }
});

function onOpen(): void {
  if (!visible.value) {
    return;
  }
  dialogOpen.value = true;
}
</script>

<template>
  <div
    v-if="visible"
    class="upload-merge-button"
  >
    <el-button
      size="small"
      aria-haspopup="dialog"
      aria-controls="upload-merge-dialog"
      :aria-expanded="dialogOpen"
      @click="onOpen"
    >
      {{ t("uploadMerge.action") }}
    </el-button>
    <UploadMergeDialog
      v-model="dialogOpen"
      :project-id="projectId"
    />
  </div>
</template>

<style scoped>
.upload-merge-button {
  display: inline-flex;
  align-items: center;
}

.upload-merge-button :deep(.el-button) {
  min-width: 24px;
  min-height: 24px;
}
</style>
