<script setup lang="ts">
import { useQueryClient } from "@tanstack/vue-query";
import type { FreshEntityRequestBody } from "@wp/api-types";
import { ElMessage } from "element-plus";
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import FrameSaveBar from "@/features/frames/FrameSaveBar.vue";
import { useFrameEditor } from "@/features/frames/useFrameEditor";
import { useUnsavedGuard } from "@/features/frames/useUnsavedGuard";
import {
  kindToEntityType,
  type EntityTypeName,
} from "@/features/workspace/hierarchyKinds";
import { useWorkspaceRoute } from "@/features/workspace/useWorkspaceRoute";
import { useApiClient } from "@/shared/api/client";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";
import {
  getManchesterFrame,
  saveManchesterFrame,
} from "./api";
import ManchesterErrorPanel from "./ManchesterErrorPanel.vue";
import {
  errorModelFromCheck,
  errorModelFromProblem,
  upsertFreshEntity,
  type CreateAsType,
  type ManchesterErrorModel,
} from "./manchesterError";
import { useManchesterCheck } from "./useManchesterCheck";

const COMMIT_MESSAGE_MAX = 1000;

const MANCHESTER_SUBJECT_TYPES = new Set<EntityTypeName>([
  "CLASS",
  "OBJECT_PROPERTY",
  "DATA_PROPERTY",
  "ANNOTATION_PROPERTY",
  "NAMED_INDIVIDUAL",
]);

const props = defineProps<{
  projectId: string;
  iri: string;
  entityType?: EntityTypeName;
}>();

const { t } = useI18n();
const client = useApiClient();
const queryClient = useQueryClient();
const { kind } = useWorkspaceRoute();

const entityType = computed(
  () => props.entityType ?? kindToEntityType(kind.value),
);
const supported = computed(() =>
  MANCHESTER_SUBJECT_TYPES.has(entityType.value),
);

const tooLarge = ref(false);
const commitMessage = ref("");
const saveErrorModel = ref<ManchesterErrorModel | undefined>();
const freshEntities = ref<FreshEntityRequestBody[]>([]);
const textInput = ref<{ textarea?: HTMLTextAreaElement } | null>(null);

const frameKey = computed(() =>
  queryKeys.manchesterFrame(props.projectId, entityType.value, props.iri),
);

const editor = useFrameEditor<string>({
  projectId: () => props.projectId,
  queryKey: frameKey,
  load: async () => {
    if (!supported.value) {
      return "";
    }
    const result = await getManchesterFrame(
      client,
      props.projectId,
      entityType.value,
      props.iri,
    );
    tooLarge.value = result.tooLarge;
    return result.text;
  },
  save: async ({ from, to }) => {
    const message = commitMessage.value.trim().slice(0, COMMIT_MESSAGE_MAX);
    const result = await saveManchesterFrame(
      client,
      props.projectId,
      entityType.value,
      props.iri,
      {
        from,
        to,
        freshEntities: [...freshEntities.value],
        ...(message.length > 0 ? { message } : {}),
      },
    );
    tooLarge.value = result.tooLarge;
    return { frame: result.text, revision: result.revision };
  },
  onSaved: async (result) => {
    saveErrorModel.value = undefined;
    ElMessage.success(
      t("manchester.saveSuccess", { revision: String(result.revision) }),
    );
    await queryClient.invalidateQueries({
      queryKey: queryKeys.frame(props.projectId, entityType.value, props.iri),
    });
  },
});

const {
  result: checkResult,
  checking,
  recheckNow,
} = useManchesterCheck({
  projectId: () => props.projectId,
  entityType,
  iri: () => props.iri,
  draft: editor.draft,
  serverText: editor.server,
  freshEntities,
  enabled: computed(
    () =>
      supported.value &&
      !tooLarge.value &&
      editor.draft.value !== undefined,
  ),
});

const readOnly = computed(() => editor.readOnly.value || tooLarge.value);
const panelModel = computed(
  () => saveErrorModel.value ?? errorModelFromCheck(checkResult.value),
);
const editorDescribedBy = computed(() => {
  const ids: string[] = [];
  if (tooLarge.value) {
    ids.push("manchester-too-large");
  }
  if (panelModel.value !== undefined) {
    ids.push("manchester-error-panel");
  }
  return ids.length > 0 ? ids.join(" ") : undefined;
});

useUnsavedGuard(editor.isDirty, readOnly);

watch(frameKey, async () => {
  tooLarge.value = false;
  commitMessage.value = "";
  saveErrorModel.value = undefined;
  freshEntities.value = [];
  await editor.reloadFromServer();
});

const {
  draft,
  isDirty,
  isSaving,
  conflict,
  serverChanged,
  editPermission,
  save,
  reset,
  reloadFromServer,
} = editor;

function onTextInput(value: string): void {
  if (readOnly.value || draft.value === undefined) {
    return;
  }
  saveErrorModel.value = undefined;
  draft.value = value;
}

function onReset(): void {
  saveErrorModel.value = undefined;
  reset();
}

async function onReload(): Promise<void> {
  saveErrorModel.value = undefined;
  await reloadFromServer();
}

async function onSave(): Promise<void> {
  saveErrorModel.value = undefined;
  try {
    await save();
  } catch (error) {
    if (error instanceof ApiError) {
      const model = errorModelFromProblem(error.problem, error.code);
      if (model !== undefined) {
        saveErrorModel.value = model;
        return;
      }
    }
    ElMessage.error(problemMessage(error, t));
  }
}

function onLocate(offset: number): void {
  const native = textInput.value?.textarea;
  if (!(native instanceof HTMLTextAreaElement)) {
    return;
  }
  const token = panelModel.value?.error?.token ?? "";
  native.focus();
  native.setSelectionRange(offset, offset + token.length);
}

function onCreateAs(name: string, entityTypeToCreate: CreateAsType): void {
  freshEntities.value = upsertFreshEntity(
    freshEntities.value,
    name,
    entityTypeToCreate,
  );
  recheckNow();
}

defineExpose({
  get freshEntities() {
    return [...freshEntities.value];
  },
  set freshEntities(value: FreshEntityRequestBody[]) {
    freshEntities.value = [...value];
  },
});
</script>

<template>
  <section
    class="manchester-tab"
    data-testid="manchester-tab"
    :aria-label="t('manchester.panelLabel')"
    :aria-busy="supported && (draft === undefined || checking) ? 'true' : undefined"
  >
    <p
      v-if="!supported"
      class="manchester-tab__status"
      data-testid="manchester-unsupported"
      role="status"
    >
      {{ t("manchester.unsupported") }}
    </p>

    <p
      v-else-if="draft === undefined"
      class="manchester-tab__status"
      role="status"
    >
      {{ t("manchester.loading") }}
    </p>

    <template v-else>
      <FrameSaveBar
        :is-dirty="isDirty"
        :is-saving="isSaving"
        :conflict="conflict"
        :server-changed="serverChanged"
        :read-only="readOnly"
        :edit-permission="editPermission"
        @save="onSave"
        @reset="onReset"
        @reload="onReload"
      />

      <div
        v-if="tooLarge"
        id="manchester-too-large"
      >
        <el-alert
          type="info"
          :closable="false"
          show-icon
          role="status"
          :title="t('manchester.tooLarge')"
        />
      </div>

      <ManchesterErrorPanel
        :error="panelModel?.error"
        :foreign-axiom="panelModel?.foreignAxiom"
        :can-edit="editPermission === 'allowed'"
        @locate="onLocate"
        @create-as="onCreateAs"
      />

      <label class="manchester-tab__field">
        <span class="manchester-tab__label">{{ t("manchester.textLabel") }}</span>
        <el-input
          ref="textInput"
          class="manchester-tab__text"
          type="textarea"
          :rows="16"
          :model-value="draft"
          :readonly="readOnly"
          data-testid="manchester-text"
          :aria-invalid="panelModel !== undefined ? 'true' : undefined"
          :aria-describedby="editorDescribedBy"
          :aria-label="t('manchester.textLabel')"
          @update:model-value="onTextInput"
        />
      </label>

      <label
        v-if="!readOnly"
        class="manchester-tab__field"
      >
        <span class="manchester-tab__label">{{ t("manchester.messageLabel") }}</span>
        <el-input
          v-model="commitMessage"
          type="textarea"
          :rows="2"
          :maxlength="COMMIT_MESSAGE_MAX"
          show-word-limit
          data-testid="manchester-message"
          :aria-label="t('manchester.messageLabel')"
          :aria-describedby="'manchester-message-hint'"
        />
        <span
          id="manchester-message-hint"
          class="manchester-tab__hint"
        >
          {{ t("manchester.messageHint") }}
        </span>
      </label>
    </template>
  </section>
</template>

<style scoped>
.manchester-tab {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 0.75rem);
  padding: var(--wp-space-2, 0.5rem) 0;
}

.manchester-tab__status {
  margin: 0;
  color: var(--el-text-color-secondary);
}

.manchester-tab__field {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-1, 0.25rem);
}

.manchester-tab__label {
  font-size: 0.875rem;
  color: var(--el-text-color-regular);
}

.manchester-tab__hint {
  font-size: 0.75rem;
  color: var(--el-text-color-secondary);
}

.manchester-tab__text :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.875rem;
  line-height: 1.45;
}

.manchester-tab :deep(.el-button:focus-visible),
.manchester-tab :deep(.el-textarea__inner:focus-visible) {
  outline: 2px solid var(--wp-color-brand, var(--el-color-primary));
  outline-offset: 2px;
}
</style>
