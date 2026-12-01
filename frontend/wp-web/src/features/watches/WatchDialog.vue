<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { useEntityWatch, useSetEntityWatch } from "./api";

type WatchChoice = "NONE" | "ENTITY" | "BRANCH";

const props = defineProps<{
  projectId: string;
  entity: string;
  entityType: string;
  displayName: string;
}>();

const visible = defineModel<boolean>({ default: false });

const { t } = useI18n();
const selected = ref<WatchChoice>("NONE");
const submitError = ref("");
let submitLock = false;

const query = useEntityWatch(
  () => props.projectId,
  () => props.entity,
  () => props.entityType,
  () => visible.value,
);
const setWatch = useSetEntityWatch(() => props.projectId);

const saving = computed(() => setWatch.isPending.value);
const pending = computed(() => query.isFetching.value || saving.value);
const canSubmit = computed(
  () =>
    visible.value &&
    props.entity.length > 0 &&
    props.entityType.length > 0 &&
    query.isSuccess.value &&
    !pending.value,
);

const loadError = computed(() => {
  if (!query.isError.value) {
    return "";
  }
  return problemMessage(query.error.value, t) || t("watches.loadError");
});

const typeHint = computed(() => {
  if (selected.value === "ENTITY") {
    return t("watches.entityHint");
  }
  if (selected.value === "BRANCH") {
    return t("watches.branchHint");
  }
  return t("watches.noneHint");
});

watch(
  () => query.data.value,
  (data) => {
    if (!visible.value || data === undefined) {
      return;
    }
    selected.value = toChoice(data.watchType);
  },
  { immediate: true },
);

watch(visible, (open) => {
  submitError.value = "";
  if (!open) {
    return;
  }
  const data = query.data.value;
  selected.value = data === undefined ? "NONE" : toChoice(data.watchType);
});

function toChoice(watchType: string | null | undefined): WatchChoice {
  if (watchType === "ENTITY" || watchType === "BRANCH") {
    return watchType;
  }
  return "NONE";
}

function onCancel(): void {
  visible.value = false;
}

async function submit(): Promise<void> {
  if (submitLock || !canSubmit.value) {
    return;
  }
  submitLock = true;
  submitError.value = "";
  try {
    await setWatch.mutateAsync({
      entity: props.entity,
      entityType: props.entityType,
      watchType: selected.value === "NONE" ? null : selected.value,
    });
    visible.value = false;
  } catch (error) {
    if (error instanceof ApiError) {
      submitError.value = problemMessage(error, t) || t("watches.actionError");
    } else {
      submitError.value = problemMessage(error, t);
    }
  } finally {
    submitLock = false;
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="t('watches.dialogTitle')"
    width="28rem"
    destroy-on-close
    :append-to-body="true"
    :aria-label="t('watches.dialogTitle')"
  >
    <el-alert
      v-if="loadError"
      class="watch-dialog-alert"
      role="alert"
      :title="loadError"
      type="error"
      show-icon
      :closable="false"
    />
    <el-alert
      v-if="submitError"
      class="watch-dialog-alert"
      role="alert"
      :title="submitError"
      type="error"
      show-icon
      :closable="false"
    />
    <p class="watch-dialog-entity">
      <span class="watch-dialog-entity__label">{{ displayName }}</span>
      <span class="watch-dialog-entity__iri">{{ entity }}</span>
    </p>
    <el-form
      label-position="top"
      @submit.prevent="submit"
    >
      <el-form-item :label="t('watches.typeLabel')">
        <el-radio-group
          v-model="selected"
          :disabled="pending || Boolean(loadError)"
          :aria-busy="pending ? 'true' : 'false'"
          :aria-label="t('watches.dialogLabel')"
          aria-describedby="watch-dialog-type-hint"
        >
          <el-radio value="NONE">
            {{ t("watches.none") }}
          </el-radio>
          <el-radio value="ENTITY">
            {{ t("watches.entity") }}
          </el-radio>
          <el-radio value="BRANCH">
            {{ t("watches.branch") }}
          </el-radio>
        </el-radio-group>
        <p
          id="watch-dialog-type-hint"
          class="watch-dialog-hint"
        >
          {{ typeHint }}
        </p>
      </el-form-item>
      <div class="watch-dialog-actions">
        <el-button
          :disabled="saving"
          @click="onCancel"
        >
          {{ t("watches.cancel") }}
        </el-button>
        <el-button
          data-testid="watch-dialog-submit"
          type="primary"
          native-type="submit"
          :disabled="!canSubmit"
          :loading="saving"
        >
          {{ t("watches.submit") }}
        </el-button>
      </div>
    </el-form>
  </el-dialog>
</template>

<style scoped>
.watch-dialog-alert {
  margin-bottom: 0.75rem;
}

.watch-dialog-entity {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
  margin: 0 0 0.75rem;
}

.watch-dialog-entity__label {
  font-weight: 600;
}

.watch-dialog-entity__iri {
  color: var(--wp-color-text-secondary, var(--el-text-color-secondary));
  font-size: 0.85rem;
  word-break: break-all;
}

.watch-dialog-hint {
  margin: 0.35rem 0 0;
  color: var(--wp-color-text-secondary, var(--el-text-color-secondary));
  font-size: 0.85rem;
}

.watch-dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
}
</style>
