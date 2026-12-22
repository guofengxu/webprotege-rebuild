<script setup lang="ts">
import { computed, ref } from "vue";
import { useI18n } from "vue-i18n";
import { usePendingProposals } from "./api";
import ProposalsDrawer from "./ProposalsDrawer.vue";

const props = defineProps<{
  projectId: string;
}>();

const { t } = useI18n();
const drawerOpen = ref(false);
const query = usePendingProposals(() => props.projectId);
const pendingCount = computed(() => query.data.value?.total ?? 0);

function onOpen(): void {
  drawerOpen.value = true;
}
</script>

<template>
  <div class="proposals-button">
    <el-badge
      :value="pendingCount"
      :max="99"
      :show-zero="true"
    >
      <el-button
        size="small"
        aria-haspopup="dialog"
        aria-controls="project-proposals-drawer"
        :aria-expanded="drawerOpen"
        :aria-label="t('proposals.buttonAria', { count: pendingCount })"
        :aria-busy="query.isFetching.value ? 'true' : 'false'"
        @click="onOpen"
      >
        {{ t("proposals.button") }}
      </el-button>
    </el-badge>
    <ProposalsDrawer
      v-model="drawerOpen"
      :project-id="projectId"
    />
  </div>
</template>

<style scoped>
.proposals-button {
  display: inline-flex;
  align-items: center;
}

.proposals-button :deep(.el-button) {
  min-width: 24px;
  min-height: 24px;
}
</style>
