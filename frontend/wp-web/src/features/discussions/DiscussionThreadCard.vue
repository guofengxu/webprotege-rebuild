<script setup lang="ts">
import { ElMessage, ElMessageBox } from "element-plus";
import { computed, ref } from "vue";
import { useI18n } from "vue-i18n";
import { problemMessage } from "@/shared/api/problem";
import {
  useDiscussionMutations,
  type DiscussionCommentResponse,
  type DiscussionThreadResponse,
} from "./api";
import CommentBody from "./CommentBody.vue";

const props = defineProps<{
  projectId: string;
  thread: DiscussionThreadResponse;
  currentUserId: string | null;
  canCreate: boolean;
  canEditOwn: boolean;
  canSetStatus: boolean;
}>();

const { t, locale } = useI18n();
const mutations = useDiscussionMutations(() => props.projectId);

const replyBody = ref("");
const editingCommentId = ref<string | null>(null);
const editBody = ref("");
const deletingCommentId = ref<string | null>(null);
const statusMessage = ref("");

const dateFormatter = computed(
  () =>
    new Intl.DateTimeFormat(locale.value, {
      dateStyle: "medium",
      timeStyle: "short",
    }),
);

const statusLabel = computed(() =>
  props.thread.status === "OPEN"
    ? t("discussions.statusOpen")
    : t("discussions.statusClosed"),
);

const threadLabel = computed(() => {
  const first = props.thread.comments[0];
  const user = first?.createdBy ?? props.thread.threadId;
  return t("discussions.threadLabel", { status: statusLabel.value, user });
});

function announce(message: string): void {
  statusMessage.value = "";
  Promise.resolve().then(() => {
    statusMessage.value = message;
  });
}

function formatTs(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return dateFormatter.value.format(date);
}

function canModify(comment: DiscussionCommentResponse): boolean {
  return (
    props.canEditOwn &&
    props.currentUserId !== null &&
    comment.createdBy === props.currentUserId
  );
}

function startEdit(comment: DiscussionCommentResponse): void {
  editingCommentId.value = comment.commentId;
  editBody.value = comment.body;
}

function cancelEdit(): void {
  editingCommentId.value = null;
  editBody.value = "";
}

async function submitReply(): Promise<void> {
  const body = replyBody.value.trim();
  if (body.length === 0 || mutations.addComment.isPending.value) {
    return;
  }
  try {
    await mutations.addComment.mutateAsync({
      threadId: props.thread.threadId,
      body: { body },
    });
    replyBody.value = "";
    announce(t("discussions.replySuccess"));
    ElMessage.success(t("discussions.replySuccess"));
  } catch (error) {
    const message = problemMessage(error, t) || t("discussions.actionError");
    announce(message);
    ElMessage.error(message);
  }
}

async function submitEdit(commentId: string): Promise<void> {
  const body = editBody.value.trim();
  if (body.length === 0 || mutations.editComment.isPending.value) {
    return;
  }
  try {
    await mutations.editComment.mutateAsync({
      threadId: props.thread.threadId,
      commentId,
      body: { body },
    });
    cancelEdit();
    announce(t("discussions.editSuccess"));
    ElMessage.success(t("discussions.editSuccess"));
  } catch (error) {
    const message = problemMessage(error, t) || t("discussions.actionError");
    announce(message);
    ElMessage.error(message);
  }
}

async function removeComment(commentId: string): Promise<void> {
  try {
    await ElMessageBox.confirm(
      t("discussions.deleteConfirm"),
      t("discussions.delete"),
      { type: "warning" },
    );
  } catch {
    return;
  }
  deletingCommentId.value = commentId;
  try {
    await mutations.deleteComment.mutateAsync({
      threadId: props.thread.threadId,
      commentId,
    });
    announce(t("discussions.deleteSuccess"));
    ElMessage.success(t("discussions.deleteSuccess"));
  } catch (error) {
    const message = problemMessage(error, t) || t("discussions.actionError");
    announce(message);
    ElMessage.error(message);
  } finally {
    deletingCommentId.value = null;
  }
}

async function toggleStatus(): Promise<void> {
  const next = props.thread.status === "OPEN" ? "CLOSED" : "OPEN";
  try {
    await mutations.setStatus.mutateAsync({
      threadId: props.thread.threadId,
      body: { status: next },
    });
    announce(t("discussions.statusSuccess"));
    ElMessage.success(t("discussions.statusSuccess"));
  } catch (error) {
    const message = problemMessage(error, t) || t("discussions.actionError");
    announce(message);
    ElMessage.error(message);
  }
}
</script>

<template>
  <article
    class="thread-card"
    :aria-label="threadLabel"
  >
    <header class="thread-card__header">
      <el-tag
        :type="thread.status === 'OPEN' ? 'success' : 'info'"
        size="small"
      >
        {{ statusLabel }}
      </el-tag>
      <el-button
        v-if="canSetStatus"
        size="small"
        text
        :aria-label="
          thread.status === 'OPEN'
            ? t('discussions.closeThread')
            : t('discussions.reopenThread')
        "
        :loading="mutations.setStatus.isPending.value"
        @click="toggleStatus"
      >
        {{
          thread.status === "OPEN"
            ? t("discussions.closeThread")
            : t("discussions.reopenThread")
        }}
      </el-button>
    </header>

    <ul class="thread-card__comments">
      <li
        v-for="comment in thread.comments"
        :key="comment.commentId"
        class="thread-card__comment"
      >
        <div class="thread-card__meta">
          <span>{{ t("discussions.createdBy", { user: comment.createdBy }) }}</span>
          <time :datetime="comment.createdAt">{{ formatTs(comment.createdAt) }}</time>
          <span v-if="comment.updatedAt">{{ t("discussions.updatedAt") }}</span>
        </div>

        <form
          v-if="editingCommentId === comment.commentId"
          class="thread-card__edit"
          @submit.prevent="submitEdit(comment.commentId)"
        >
          <label class="thread-card__label">
            <span>{{ t("discussions.editBodyLabel") }}</span>
            <el-input
              v-model="editBody"
              type="textarea"
              :rows="3"
              :aria-label="t('discussions.editBodyLabel')"
            />
          </label>
          <div class="thread-card__actions">
            <el-button
              size="small"
              native-type="button"
              @click="cancelEdit"
            >
              {{ t("discussions.cancel") }}
            </el-button>
            <el-button
              type="primary"
              size="small"
              native-type="submit"
              :loading="mutations.editComment.isPending.value"
            >
              {{ t("discussions.saveEdit") }}
            </el-button>
          </div>
        </form>
        <CommentBody
          v-else
          :html="comment.renderedBody"
        />

        <div
          v-if="canModify(comment) && editingCommentId !== comment.commentId"
          class="thread-card__actions"
        >
          <el-button
            size="small"
            text
            class="thread-card__action"
            :aria-label="t('discussions.editCommentNamed', { user: comment.createdBy })"
            @click="startEdit(comment)"
          >
            {{ t("discussions.edit") }}
          </el-button>
          <el-button
            size="small"
            text
            type="danger"
            class="thread-card__action"
            :aria-label="t('discussions.deleteCommentNamed', { user: comment.createdBy })"
            :loading="deletingCommentId === comment.commentId"
            @click="removeComment(comment.commentId)"
          >
            {{ t("discussions.delete") }}
          </el-button>
        </div>
      </li>
    </ul>

    <form
      v-if="canCreate"
      class="thread-card__reply"
      @submit.prevent="submitReply"
    >
      <label class="thread-card__label">
        <span>{{ t("discussions.replyLabel") }}</span>
        <el-input
          v-model="replyBody"
          type="textarea"
          :rows="3"
          :placeholder="t('discussions.bodyPlaceholder')"
          :aria-label="t('discussions.replyLabel')"
        />
      </label>
      <el-button
        type="primary"
        native-type="submit"
        :disabled="replyBody.trim().length === 0"
        :loading="mutations.addComment.isPending.value"
      >
        {{ t("discussions.submitReply") }}
      </el-button>
    </form>

    <p
      class="visually-hidden"
      aria-live="polite"
    >
      {{ statusMessage }}
    </p>
  </article>
</template>

<style scoped>
.thread-card {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
  padding: 0.75rem;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.thread-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.5rem;
}

.thread-card__comments {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
  margin: 0;
  padding: 0;
  list-style: none;
}

.thread-card__comment {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  padding-bottom: 0.75rem;
  border-bottom: 1px solid var(--el-border-color-extra-light);
}

.thread-card__comment:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.thread-card__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  font-size: 0.85rem;
  color: var(--el-text-color-secondary);
}

.thread-card__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 0.25rem;
}

.thread-card__reply,
.thread-card__edit {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.thread-card__label {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  font-size: 0.9rem;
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
