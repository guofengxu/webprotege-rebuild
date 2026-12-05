<script setup lang="ts">
import { useQuery } from "@tanstack/vue-query";
import { ElMessage } from "element-plus";
import { computed, nextTick, onUnmounted, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import type { components } from "@wp/api-types";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import { useApiClient } from "@/shared/api/client";
import { ApiError, problemMessage, unwrap } from "@/shared/api/problem";
import { queryKeys } from "@/shared/api/queryKeys";
import {
  applyUploadMerge,
  discardUploadMerge,
  previewUploadMerge,
  UploadAbortedError,
  UploadNetworkError,
  type UploadMergeMode,
  type UploadMergePreview,
} from "./api";

const ACCEPT =
  ".owl,.rdf,.ttl,.owx,.omn,.ofn,.zip,application/rdf+xml,text/turtle,application/zip";

type ProjectOntologySummary = components["schemas"]["ProjectOntologySummary"];
type OntologyPatchSummary = components["schemas"]["OntologyPatchSummary"];

const props = defineProps<{
  projectId: string;
}>();

const visible = defineModel<boolean>({ default: false });

const { t } = useI18n();
const client = useApiClient();
const { permission } = useProjectPermissions(() => props.projectId);
const mergePermission = permission("UPLOAD_AND_MERGE");
const additionsPermission = permission("UPLOAD_AND_MERGE_ADDITIONS");

const showNewVersion = computed(() => mergePermission.value === "allowed");
const showAdditions = computed(() => additionsPermission.value === "allowed");

const selectedFile = ref<File | null>(null);
const mode = ref<UploadMergeMode>("NEW_VERSION");
const targetOntology = ref("");
const description = ref("");
const preview = ref<UploadMergePreview | null>(null);
const fileError = ref("");
const targetError = ref("");
const submitError = ref("");
const projectChanged = ref(false);
const progress = ref(0);
const uploading = ref(false);
const applying = ref(false);
const step = ref<"form" | "preview">("form");
const previewPane = ref<HTMLElement | null>(null);
let abortController: AbortController | null = null;
let applied = false;
let submitLock = false;

const pending = computed(() => uploading.value || applying.value);
const progressPercent = computed(() => Math.round(progress.value * 100));
const isEmptyPreview = computed(() => {
  const current = preview.value;
  if (current === null) {
    return false;
  }
  return (current.totalAdded ?? 0) === 0 && (current.totalRemoved ?? 0) === 0;
});

const ontologiesQuery = useQuery({
  queryKey: computed(() => queryKeys.projects.ontologies(props.projectId)),
  enabled: computed(() => visible.value && props.projectId.length > 0),
  queryFn: async (): Promise<ProjectOntologySummary[]> =>
    unwrap(
      await client.GET("/api/projects/{id}/ontologies", {
        params: { path: { id: props.projectId } },
      }),
    ),
});

const ontologies = computed(() =>
  (ontologiesQuery.data.value ?? []).flatMap((item) => {
    const key = item.key;
    return key === undefined || key.length === 0 ? [] : [{ ...item, key }];
  }),
);

watch(visible, (open) => {
  if (open) {
    resetForm();
    return;
  }
  abortInFlight();
  void discardIfNeeded();
});

watch([showNewVersion, showAdditions], () => {
  if (!showNewVersion.value && showAdditions.value) {
    mode.value = "ADDITIONS";
  } else if (showNewVersion.value && !showAdditions.value) {
    mode.value = "NEW_VERSION";
  }
});

watch(
  () => ontologiesQuery.data.value,
  (list) => {
    if (list === undefined || list.length !== 1) {
      return;
    }
    const key = list[0]?.key;
    if (key !== undefined && key.length > 0 && targetOntology.value.length === 0) {
      targetOntology.value = key;
    }
  },
);

watch(step, async (next) => {
  if (next !== "preview") {
    return;
  }
  await nextTick();
  previewPane.value?.focus();
});

onUnmounted(() => {
  abortInFlight();
  void discardIfNeeded();
});

function ontologyLabel(item: ProjectOntologySummary): string {
  const iri = item.ontologyIri;
  const name =
    iri !== undefined && iri !== null && iri.length > 0 ? iri : (item.key ?? "");
  return t("uploadMerge.ontologyOption", {
    name,
    count: item.axiomCount ?? 0,
  });
}

function patchLabel(patch: OntologyPatchSummary): string {
  const iri = patch.ontologyIri;
  if (iri !== undefined && iri.length > 0) {
    return iri;
  }
  return patch.key ?? "";
}

function isTruncated(
  count: number | undefined,
  texts: readonly string[] | undefined,
): boolean {
  return (count ?? 0) > (texts?.length ?? 0);
}

function onFileChange(file: File | undefined): void {
  selectedFile.value = file ?? null;
  fileError.value = "";
}

function onFileRemove(): void {
  selectedFile.value = null;
}

function validateForm(): boolean {
  fileError.value =
    selectedFile.value === null ? t("uploadMerge.fileRequired") : "";
  targetError.value =
    mode.value === "ADDITIONS" && targetOntology.value.length === 0
      ? t("uploadMerge.targetRequired")
      : "";
  return fileError.value === "" && targetError.value === "";
}

async function submitPreview(): Promise<void> {
  if (submitLock || pending.value) {
    return;
  }
  submitLock = true;
  submitError.value = "";
  try {
    if (!validateForm()) {
      return;
    }
    const file = selectedFile.value;
    if (file === null) {
      return;
    }
    const previousId = preview.value?.uploadId;
    uploading.value = true;
    progress.value = 0;
    abortController = new AbortController();
    try {
      const result = await previewUploadMerge(
        {
          projectId: props.projectId,
          file,
          mode: mode.value,
          ...(mode.value === "ADDITIONS"
            ? { targetOntology: targetOntology.value }
            : {}),
        },
        (ratio) => {
          progress.value = ratio;
        },
        abortController.signal,
      );
      preview.value = result;
      step.value = "preview";
      projectChanged.value = false;
      if (
        previousId !== undefined &&
        previousId.length > 0 &&
        previousId !== result.uploadId
      ) {
        void discardQuietly(previousId);
      }
    } catch (error) {
      handleUploadError(error);
    } finally {
      uploading.value = false;
      abortController = null;
    }
  } finally {
    submitLock = false;
  }
}

async function submitApply(): Promise<void> {
  const current = preview.value;
  const uploadId = current?.uploadId;
  const baseRevision = current?.baseRevision;
  if (
    submitLock ||
    pending.value ||
    current === null ||
    uploadId === undefined ||
    typeof baseRevision !== "number"
  ) {
    return;
  }
  submitLock = true;
  applying.value = true;
  submitError.value = "";
  try {
    const trimmed = description.value.trim();
    const result = await applyUploadMerge(client, props.projectId, uploadId, {
      baseRevision,
      ...(trimmed.length > 0 ? { description: trimmed } : {}),
    });
    applied = true;
    visible.value = false;
    const revision = result.revision;
    if (revision !== undefined && revision !== null) {
      ElMessage.success(t("uploadMerge.applySuccess", { revision }));
    }
  } catch (error) {
    if (error instanceof ApiError && error.code === "PROJECT_CHANGED_SINCE_PREVIEW") {
      projectChanged.value = true;
      submitError.value = t("uploadMerge.projectChanged");
      return;
    }
    submitError.value = problemMessage(error, t);
  } finally {
    applying.value = false;
    submitLock = false;
  }
}

function cancelUpload(): void {
  abortInFlight();
}

async function repreview(): Promise<void> {
  submitError.value = "";
  await submitPreview();
}

function closeDialog(): void {
  visible.value = false;
}

function handleUploadError(error: unknown): void {
  if (error instanceof UploadAbortedError) {
    if (visible.value) {
      submitError.value = t("uploadMerge.aborted");
    }
    return;
  }
  if (!visible.value) {
    return;
  }
  if (error instanceof UploadNetworkError) {
    submitError.value = t("errors.network");
    return;
  }
  if (error instanceof ApiError) {
    if (error.code === "UPLOAD_TOO_LARGE" || error.status === 413) {
      submitError.value = t("uploadMerge.tooLargeHint");
      return;
    }
    submitError.value = problemMessage(error, t);
    return;
  }
  submitError.value = problemMessage(error, t);
}

function resetForm(): void {
  selectedFile.value = null;
  mode.value = showNewVersion.value ? "NEW_VERSION" : "ADDITIONS";
  targetOntology.value = "";
  description.value = "";
  preview.value = null;
  fileError.value = "";
  targetError.value = "";
  submitError.value = "";
  projectChanged.value = false;
  progress.value = 0;
  uploading.value = false;
  applying.value = false;
  step.value = "form";
  applied = false;
}

function abortInFlight(): void {
  abortController?.abort();
  abortController = null;
}

async function discardIfNeeded(): Promise<void> {
  if (applied || applying.value) {
    return;
  }
  const uploadId = preview.value?.uploadId;
  if (uploadId === undefined || uploadId.length === 0) {
    return;
  }
  await discardQuietly(uploadId);
}

async function discardQuietly(uploadId: string): Promise<void> {
  try {
    await discardUploadMerge(client, props.projectId, uploadId);
  } catch {
    // Staging cleanup is best-effort; closing the dialog must still succeed.
  }
}
</script>

<template>
  <el-dialog
    id="upload-merge-dialog"
    v-model="visible"
    :title="t('uploadMerge.title')"
    width="40rem"
    destroy-on-close
    :append-to-body="true"
    :close-on-click-modal="!pending"
    :close-on-press-escape="!pending"
  >
    <el-alert
      v-if="submitError"
      class="upload-merge-alert"
      :title="submitError"
      :type="projectChanged ? 'warning' : 'error'"
      show-icon
      :closable="false"
      role="alert"
    />
    <div
      v-if="step === 'form'"
      class="upload-merge-form"
    >
      <el-form
        label-position="top"
        @submit.prevent="submitPreview"
      >
        <el-form-item :label="t('uploadMerge.file')">
          <el-upload
            :auto-upload="false"
            :limit="1"
            :accept="ACCEPT"
            :disabled="pending"
            :on-change="(uploadFile) => onFileChange(uploadFile.raw ?? undefined)"
            :on-remove="onFileRemove"
          >
            <el-button
              :disabled="pending"
              :aria-required="true"
              :aria-invalid="fileError ? 'true' : undefined"
              :aria-describedby="fileError ? 'upload-merge-file-error' : undefined"
            >
              {{ t("uploadMerge.file") }}
            </el-button>
          </el-upload>
          <p
            v-if="fileError"
            id="upload-merge-file-error"
            class="upload-merge-field-error"
            role="alert"
          >
            {{ fileError }}
          </p>
        </el-form-item>
        <el-form-item :label="t('uploadMerge.mode')">
          <el-radio-group
            v-model="mode"
            :disabled="pending"
            :aria-label="t('uploadMerge.mode')"
            aria-describedby="upload-merge-mode-hint"
          >
            <el-radio
              v-if="showNewVersion"
              value="NEW_VERSION"
            >
              {{ t("uploadMerge.modeNewVersion") }}
            </el-radio>
            <el-radio
              v-if="showAdditions"
              value="ADDITIONS"
            >
              {{ t("uploadMerge.modeAdditions") }}
            </el-radio>
          </el-radio-group>
          <p
            id="upload-merge-mode-hint"
            class="upload-merge-hint"
          >
            {{
              mode === "ADDITIONS"
                ? t("uploadMerge.modeAdditionsHint")
                : t("uploadMerge.modeNewVersionHint")
            }}
          </p>
        </el-form-item>
        <el-form-item
          v-if="mode === 'ADDITIONS'"
          :label="t('uploadMerge.targetOntology')"
        >
          <el-select
            v-model="targetOntology"
            :disabled="pending"
            :aria-invalid="targetError ? 'true' : undefined"
            :aria-describedby="targetError ? 'upload-merge-target-error' : undefined"
          >
            <el-option
              v-for="item in ontologies"
              :key="item.key"
              :label="ontologyLabel(item)"
              :value="item.key"
            />
          </el-select>
          <p
            v-if="targetError"
            id="upload-merge-target-error"
            class="upload-merge-field-error"
            role="alert"
          >
            {{ targetError }}
          </p>
        </el-form-item>
        <div
          v-if="pending"
          class="upload-merge-progress"
        >
          <p id="upload-merge-progress-label">
            {{ t("uploadMerge.uploadProgress") }}
          </p>
          <el-progress
            :percentage="progressPercent"
            aria-labelledby="upload-merge-progress-label"
          />
        </div>
        <div class="upload-merge-actions">
          <el-button
            v-if="pending"
            @click="cancelUpload"
          >
            {{ t("uploadMerge.uploadCancel") }}
          </el-button>
          <el-button
            v-else
            @click="closeDialog"
          >
            {{ t("uploadMerge.cancel") }}
          </el-button>
          <el-button
            type="primary"
            native-type="button"
            data-testid="upload-merge-preview"
            :loading="pending"
            :disabled="pending"
            @click="submitPreview"
          >
            {{ t("uploadMerge.uploadPreview") }}
          </el-button>
        </div>
      </el-form>
    </div>
    <div
      v-else
      ref="previewPane"
      class="upload-merge-preview"
      tabindex="-1"
    >
      <p
        v-if="isEmptyPreview"
        class="upload-merge-empty"
      >
        {{ t("uploadMerge.empty") }}
      </p>
      <el-form
        v-else
        label-position="top"
        @submit.prevent="submitApply"
      >
        <section
          v-for="(patch, index) in preview?.ontologies ?? []"
          :key="patch.key ?? patch.ontologyIri ?? index"
          class="upload-merge-patch"
        >
          <h3 class="upload-merge-patch__title">
            {{ patchLabel(patch) }}
          </h3>
          <ul class="upload-merge-counts">
            <li>
              {{ t("uploadMerge.addedAxiomCount", { count: patch.addedAxiomCount ?? 0 }) }}
            </li>
            <li>
              {{
                t("uploadMerge.removedAxiomCount", {
                  count: patch.removedAxiomCount ?? 0,
                })
              }}
            </li>
            <li>
              {{
                t("uploadMerge.addedAnnotationCount", {
                  count: patch.addedAnnotationCount ?? 0,
                })
              }}
            </li>
            <li>
              {{
                t("uploadMerge.removedAnnotationCount", {
                  count: patch.removedAnnotationCount ?? 0,
                })
              }}
            </li>
          </ul>
          <details
            v-if="(patch.addedAxioms?.length ?? 0) > 0"
            class="upload-merge-details"
          >
            <summary>{{ t("uploadMerge.addedAxioms") }}</summary>
            <p
              v-if="isTruncated(patch.addedAxiomCount, patch.addedAxioms)"
              class="upload-merge-truncated"
            >
              {{ t("uploadMerge.truncated") }}
            </p>
            <pre class="upload-merge-axioms">{{ (patch.addedAxioms ?? []).join("\n") }}</pre>
          </details>
          <details
            v-if="(patch.removedAxioms?.length ?? 0) > 0"
            class="upload-merge-details"
          >
            <summary>{{ t("uploadMerge.removedAxioms") }}</summary>
            <p
              v-if="isTruncated(patch.removedAxiomCount, patch.removedAxioms)"
              class="upload-merge-truncated"
            >
              {{ t("uploadMerge.truncated") }}
            </p>
            <pre class="upload-merge-axioms">{{ (patch.removedAxioms ?? []).join("\n") }}</pre>
          </details>
        </section>
        <section
          v-if="(preview?.unmatchedUploads?.length ?? 0) > 0"
          class="upload-merge-unmatched"
        >
          <h3>{{ t("uploadMerge.unmatchedUploads") }}</h3>
          <ul>
            <li
              v-for="iri in preview?.unmatchedUploads ?? []"
              :key="iri"
            >
              {{ iri }}
            </li>
          </ul>
        </section>
        <el-form-item :label="t('uploadMerge.description')">
          <el-input
            id="upload-merge-description"
            v-model="description"
            name="description"
            type="textarea"
            :rows="3"
          />
        </el-form-item>
      </el-form>
      <div class="upload-merge-actions">
        <el-button
          v-if="projectChanged"
          type="primary"
          data-testid="upload-merge-repreview"
          :loading="pending"
          :disabled="pending"
          @click="repreview"
        >
          {{ t("uploadMerge.repreview") }}
        </el-button>
        <el-button
          data-testid="upload-merge-close"
          :disabled="pending"
          @click="closeDialog"
        >
          {{ t("uploadMerge.close") }}
        </el-button>
        <el-button
          v-if="!isEmptyPreview && !projectChanged"
          type="primary"
          data-testid="upload-merge-apply"
          :loading="pending"
          :disabled="pending"
          @click="submitApply"
        >
          {{ t("uploadMerge.apply") }}
        </el-button>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.upload-merge-alert {
  margin-bottom: 12px;
}

.upload-merge-hint,
.upload-merge-empty {
  margin: 8px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.upload-merge-field-error {
  margin: 4px 0 0;
  color: var(--el-color-danger);
  font-size: 12px;
  font-weight: 600;
}

.upload-merge-progress {
  margin-bottom: 12px;
}

.upload-merge-progress p {
  margin: 0 0 4px;
  font-size: 13px;
}

.upload-merge-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 12px;
}

.upload-merge-patch {
  margin-bottom: 16px;
}

.upload-merge-patch__title,
.upload-merge-unmatched h3 {
  margin: 0 0 8px;
  font-size: 14px;
}

.upload-merge-counts {
  margin: 0 0 8px;
  padding-left: 1.2em;
  font-size: 13px;
}

.upload-merge-preview:focus {
  outline: none;
}

.upload-merge-preview:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.upload-merge-details {
  margin-bottom: 8px;
}

.upload-merge-details summary {
  display: flex;
  align-items: center;
  min-height: 24px;
  cursor: pointer;
}

.upload-merge-details summary:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.upload-merge-truncated {
  margin: 4px 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.upload-merge-axioms {
  margin: 0;
  padding: 8px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-lighter);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  white-space: pre-wrap;
  overflow-x: auto;
}

.upload-merge-unmatched ul {
  margin: 0;
  padding-left: 1.2em;
}
</style>
