<script setup lang="ts">
import type { ManchesterSyntaxErrorBody } from "@wp/api-types";
import { computed } from "vue";
import { useI18n } from "vue-i18n";
import {
  createAsTypes,
  formatManchesterError,
  freshEntityName,
  type CreateAsType,
} from "./manchesterError";

const props = withDefaults(
  defineProps<{
    error?: ManchesterSyntaxErrorBody;
    foreignAxiom?: string;
    canEdit?: boolean;
  }>(),
  {
    error: undefined,
    foreignAxiom: undefined,
    canEdit: false,
  },
);

const emit = defineEmits<{
  locate: [offset: number];
  createAs: [name: string, entityType: CreateAsType];
}>();

const { t } = useI18n();

const message = computed(() =>
  formatManchesterError(t, {
    error: props.error,
    foreignAxiom: props.foreignAxiom,
  }),
);

const types = computed(() => createAsTypes(props.error, props.canEdit));

const canLocate = computed(
  () => props.error !== undefined && props.foreignAxiom === undefined,
);

function onLocate(): void {
  if (props.error === undefined) {
    return;
  }
  emit("locate", props.error.offset);
}

function onCreateAs(entityType: CreateAsType): void {
  if (props.error === undefined) {
    return;
  }
  emit("createAs", freshEntityName(props.error.token ?? ""), entityType);
}
</script>

<template>
  <div class="manchester-error-panel">
    <p
      id="manchester-error-panel"
      class="manchester-error-panel__message"
      data-testid="manchester-error-panel"
      role="status"
      aria-live="polite"
      aria-atomic="true"
    >
      {{ message }}
    </p>
    <div
      v-if="canLocate || types.length > 0"
      class="manchester-error-panel__actions"
      role="group"
      :aria-label="t('manchester.error.panelLabel')"
    >
      <el-button
        v-if="canLocate"
        data-testid="manchester-locate"
        :aria-label="t('manchester.error.locate')"
        @click="onLocate"
      >
        {{ t("manchester.error.locate") }}
      </el-button>
      <el-button
        v-for="entityType in types"
        :key="entityType"
        :data-testid="`manchester-create-as-${entityType}`"
        :aria-label="t(`manchester.error.createAs.${entityType}`)"
        @click="onCreateAs(entityType)"
      >
        {{ t(`manchester.error.createAs.${entityType}`) }}
      </el-button>
    </div>
  </div>
</template>

<style scoped>
.manchester-error-panel {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-2, 0.5rem);
  color: var(--el-color-danger);
  font-size: 0.875rem;
}

.manchester-error-panel__message {
  margin: 0;
}

.manchester-error-panel__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--wp-space-2, 0.5rem);
}

.manchester-error-panel :deep(.el-button) {
  min-width: 24px;
  min-height: 24px;
}

.manchester-error-panel :deep(.el-button:focus-visible) {
  outline: 2px solid var(--wp-color-brand, var(--el-color-primary));
  outline-offset: 2px;
}
</style>
