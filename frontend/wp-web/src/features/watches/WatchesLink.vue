<script setup lang="ts">
import { useI18n } from "vue-i18n";

defineProps<{
  projectId: string;
}>();

const { t } = useI18n();
</script>

<template>
  <RouterLink
    class="watches-link"
    :to="`/projects/${projectId}/watches`"
  >
    {{ t("watches.listLink") }}
  </RouterLink>
</template>

<style scoped>
.watches-link {
  color: var(--el-color-primary);
  padding: 0.25rem 0.125rem;
  min-height: 24px;
}

.watches-link:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
</style>
