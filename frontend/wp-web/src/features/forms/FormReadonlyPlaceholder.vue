<script setup lang="ts">
import { useI18n } from "vue-i18n";

defineProps<{
  controlType: string;
}>();

const { t } = useI18n();
</script>

<template>
  <p
    class="form-readonly-placeholder"
    role="note"
    data-testid="form-control-placeholder"
  >
    {{ t("forms.unsupportedControl", { type: controlType }) }}
  </p>
</template>

<style scoped>
.form-readonly-placeholder {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 0.875rem;
}
</style>
