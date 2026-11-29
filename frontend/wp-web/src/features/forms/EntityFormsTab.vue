<script setup lang="ts">
import { useQueryClient } from "@tanstack/vue-query";
import { ElMessage } from "element-plus";
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import FrameSaveBar from "@/features/frames/FrameSaveBar.vue";
import { useUnsavedGuard } from "@/features/frames/useUnsavedGuard";
import { useApiClient } from "@/shared/api/client";
import { problemMessage } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";
import {
  loadEntityForms,
  saveEntityForms,
  type EntityFormData,
} from "./api";
import FormFieldList from "./FormFieldList.vue";
import { parseFormDescriptor, pickLanguage } from "./formDescriptor";
import { useEntityFormsEditor } from "./useEntityFormsEditor";

const props = defineProps<{
  projectId: string;
  iri: string;
}>();

const { t, locale } = useI18n();
const client = useApiClient();
const queryClient = useQueryClient();

const formsKey = computed(() =>
  queryKeys.entityForms(props.projectId, props.iri),
);

const editor = useEntityFormsEditor({
  projectId: () => props.projectId,
  queryKey: formsKey,
  load: () => loadEntityForms(client, props.projectId, props.iri),
  save: async ({ pristine, edited }) => {
    const result = await saveEntityForms(client, props.projectId, {
      entity: edited.entity,
      expectedHead: pristine.head,
      pristine: pristine.forms,
      edited: edited.forms,
    });
    return {
      forms: { ...edited, head: result.head },
      revision: result.head,
    };
  },
  onSaved: async (result) => {
    ElMessage.success(
      t("forms.saveSuccess", { revision: String(result.revision) }),
    );
    await Promise.all([
      queryClient.invalidateQueries({
        queryKey: queryKeys.frames(props.projectId),
      }),
      queryClient.invalidateQueries({
        queryKey: queryKeys.searchAll(props.projectId),
      }),
    ]);
  },
});

useUnsavedGuard(editor.isDirty, editor.readOnly);

const {
  draft,
  isDirty,
  isSaving,
  conflict,
  serverChanged,
  readOnly,
  editPermission,
  isLoadError,
  loadError,
  save,
  reset,
  reloadFromServer,
} = editor;

const activeFormId = ref<string>("");

const loadErrorText = computed(() => {
  if (!isLoadError.value) {
    return "";
  }
  return problemMessage(loadError.value, t) || t("forms.loadError");
});

const isLoading = computed(
  () => !isLoadError.value && draft.value === undefined,
);

watch(
  () => draft.value?.forms.map((form) => form.formId) ?? [],
  (ids) => {
    if (ids.length === 0) {
      activeFormId.value = "";
      return;
    }
    if (!ids.includes(activeFormId.value)) {
      const [first] = ids;
      if (first !== undefined) {
        activeFormId.value = first;
      }
    }
  },
  { immediate: true },
);

function formTabLabel(form: EntityFormData): string {
  const parsed = parseFormDescriptor(form.descriptor);
  if (parsed === undefined) {
    return form.formId;
  }
  const label = pickLanguage(parsed.label, locale.value);
  return label.length > 0 ? label : form.formId;
}

function replaceForm(next: EntityFormData): void {
  if (draft.value === undefined || readOnly.value) {
    return;
  }
  draft.value = {
    ...draft.value,
    forms: draft.value.forms.map((form) =>
      form.formId === next.formId ? next : form,
    ),
  };
}

async function onSave(): Promise<void> {
  try {
    await save();
  } catch (error) {
    ElMessage.error(problemMessage(error, t));
  }
}
</script>

<template>
  <section
    class="entity-forms-tab"
    data-testid="entity-forms-tab"
    :aria-label="t('forms.panelLabel')"
    :aria-busy="isLoading ? 'true' : undefined"
  >
    <div
      v-if="isLoadError"
      class="entity-forms-tab__status"
      role="alert"
    >
      <p>{{ loadErrorText }}</p>
      <el-button
        type="primary"
        @click="reloadFromServer"
      >
        {{ t("forms.retry") }}
      </el-button>
    </div>

    <p
      v-else-if="isLoading"
      class="entity-forms-tab__status"
      role="status"
    >
      {{ t("forms.loading") }}
    </p>

    <template v-else-if="draft !== undefined">
      <FrameSaveBar
        :is-dirty="isDirty"
        :is-saving="isSaving"
        :conflict="conflict"
        :server-changed="serverChanged"
        :read-only="readOnly"
        :edit-permission="editPermission"
        @save="onSave"
        @reset="reset"
        @reload="reloadFromServer"
      />

      <p
        v-if="conflict"
        class="entity-forms-tab__conflict-hint"
        role="status"
        data-testid="forms-conflict-hint"
      >
        {{ t("forms.conflictHint") }}
      </p>

      <p
        v-if="draft.forms.length === 0"
        class="entity-forms-tab__status"
        role="status"
      >
        {{ t("forms.empty") }}
      </p>

      <el-tabs
        v-else
        v-model="activeFormId"
        class="entity-forms-tab__tabs"
      >
        <el-tab-pane
          v-for="form in draft.forms"
          :key="form.formId"
          :name="form.formId"
          :label="formTabLabel(form)"
        >
          <FormFieldList
            :form="form"
            :disabled="readOnly"
            @update:form="replaceForm"
          />
        </el-tab-pane>
      </el-tabs>
    </template>
  </section>
</template>

<style scoped>
.entity-forms-tab {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 0.75rem);
  padding: var(--wp-space-2, 0.5rem) 0;
}

.entity-forms-tab__status {
  margin: 0;
  color: var(--el-text-color-secondary);
}

.entity-forms-tab__conflict-hint {
  margin: 0;
  color: var(--el-color-danger);
  font-size: 0.875rem;
}

.entity-forms-tab__tabs :deep(.el-tabs__header) {
  margin-bottom: var(--wp-space-3, 0.75rem);
}

.entity-forms-tab :deep(.el-button:focus-visible) {
  outline: 2px solid var(--wp-color-brand, var(--el-color-primary));
  outline-offset: 2px;
}
</style>
