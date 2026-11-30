<script setup lang="ts">
import { ElMessage } from "element-plus";
import { computed, ref, toRef, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useCurrentUser } from "@/features/auth/useAuth";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import {
  kindToEntityType,
} from "@/features/workspace/hierarchyKinds";
import { useWorkspaceRoute } from "@/features/workspace/useWorkspaceRoute";
import { ApiError, problemMessage } from "@/shared/api/problem";
import {
  useDiscussionMutations,
  useEntityThreads,
} from "./api";
import DiscussionThreadCard from "./DiscussionThreadCard.vue";

const props = defineProps<{
  projectId: string;
  iri: string;
}>();

const { t } = useI18n();
const { kind } = useWorkspaceRoute();
const currentUser = useCurrentUser();
const { permission } = useProjectPermissions(() => props.projectId);
const mutations = useDiscussionMutations(() => props.projectId);

const entityType = computed(() => kindToEntityType(kind.value));
const projectId = toRef(props, "projectId");
const iri = toRef(props, "iri");

const canView = permission("VIEW_OBJECT_COMMENT");
const canCreate = permission("CREATE_OBJECT_COMMENT");
const canEditOwn = permission("EDIT_OWN_OBJECT_COMMENT");
const canSetStatus = permission("SET_OBJECT_COMMENT_STATUS");

const viewAllowed = computed(() => canView.value !== "denied");

const query = useEntityThreads(projectId, iri, entityType);
const threads = computed(() => query.data.value ?? []);

const composing = ref(false);
const newBody = ref("");
const liveMessage = ref("");

const currentUserId = computed(() => currentUser.data.value?.userId ?? null);

const errorText = computed(() => {
  if (!query.isError.value) {
    return "";
  }
  const error = query.error.value;
  if (error instanceof ApiError && error.status === 403) {
    return t("discussions.forbiddenView");
  }
  return problemMessage(error, t) || t("discussions.loadError");
});

const createAllowed = computed(() => canCreate.value === "allowed");
const editAllowed = computed(() => canEditOwn.value === "allowed");
const statusAllowed = computed(() => canSetStatus.value === "allowed");

watch([iri, projectId], () => {
  composing.value = false;
  newBody.value = "";
});

async function submitThread(): Promise<void> {
  const body = newBody.value.trim();
  if (body.length === 0 || mutations.createThread.isPending.value) {
    return;
  }
  try {
    await mutations.createThread.mutateAsync({
      entity: props.iri,
      entityType: entityType.value,
      body,
    });
    newBody.value = "";
    composing.value = false;
    liveMessage.value = "";
    await Promise.resolve();
    liveMessage.value = t("discussions.createSuccess");
    ElMessage.success(t("discussions.createSuccess"));
  } catch (error) {
    const message = problemMessage(error, t) || t("discussions.actionError");
    liveMessage.value = "";
    await Promise.resolve();
    liveMessage.value = message;
    ElMessage.error(message);
  }
}
</script>

<template>
  <div
    class="entity-discussions"
    role="region"
    :aria-label="t('discussions.panelLabel')"
    :aria-busy="query.isFetching.value ? 'true' : 'false'"
    v-loading="query.isPending.value && viewAllowed"
  >
    <div
      v-if="!viewAllowed"
      class="entity-discussions__status"
      role="alert"
    >
      <p>{{ t("discussions.forbiddenView") }}</p>
    </div>

    <div
      v-else-if="query.isError.value"
      class="entity-discussions__status"
      role="alert"
    >
      <p>{{ errorText }}</p>
      <el-button
        type="primary"
        @click="query.refetch()"
      >
        {{ t("discussions.retry") }}
      </el-button>
    </div>

    <template v-else>
      <div class="entity-discussions__toolbar">
        <el-button
          v-if="createAllowed && !composing"
          type="primary"
          @click="composing = true"
        >
          {{ t("discussions.newThread") }}
        </el-button>
        <p
          v-else-if="canCreate === 'denied'"
          class="entity-discussions__hint"
        >
          {{ t("discussions.forbiddenCreate") }}
        </p>
      </div>

      <form
        v-if="composing"
        class="entity-discussions__compose"
        @submit.prevent="submitThread"
      >
        <label class="entity-discussions__label">
          <span>{{ t("discussions.newThreadLabel") }}</span>
          <el-input
            v-model="newBody"
            type="textarea"
            :rows="4"
            :placeholder="t('discussions.bodyPlaceholder')"
            :aria-label="t('discussions.newThreadLabel')"
          />
        </label>
        <div class="entity-discussions__compose-actions">
          <el-button @click="composing = false; newBody = ''">
            {{ t("discussions.cancel") }}
          </el-button>
          <el-button
            type="primary"
            native-type="submit"
            :disabled="newBody.trim().length === 0"
            :loading="mutations.createThread.isPending.value"
          >
            {{ t("discussions.submitThread") }}
          </el-button>
        </div>
      </form>

      <el-empty
        v-if="!query.isFetching.value && threads.length === 0"
        :description="t('discussions.empty')"
      />

      <div
        v-else
        class="entity-discussions__threads"
      >
        <DiscussionThreadCard
          v-for="thread in threads"
          :key="thread.threadId"
          :project-id="projectId"
          :thread="thread"
          :current-user-id="currentUserId"
          :can-create="createAllowed"
          :can-edit-own="editAllowed"
          :can-set-status="statusAllowed"
        />
      </div>
    </template>

    <p
      class="visually-hidden"
      aria-live="polite"
    >
      {{ liveMessage }}
    </p>
  </div>
</template>

<style scoped>
.entity-discussions {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  padding: 0.25rem 0;
}

.entity-discussions__status {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
  align-items: flex-start;
}

.entity-discussions__toolbar {
  display: flex;
  align-items: center;
  gap: 0.75rem;
}

.entity-discussions__hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 0.9rem;
}

.entity-discussions__compose {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
}

.entity-discussions__label {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  font-size: 0.9rem;
}

.entity-discussions__compose-actions {
  display: flex;
  gap: 0.5rem;
}

.entity-discussions__threads {
  display: flex;
  flex-direction: column;
  gap: 1rem;
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
</style>
