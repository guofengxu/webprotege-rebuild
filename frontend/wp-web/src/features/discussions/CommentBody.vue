<script setup lang="ts">
defineProps<{
  html: string;
}>();
</script>

<template>
  <!-- Server-sanitized HTML (BS-19); not a client Markdown boundary. -->
  <!-- eslint-disable vue/no-v-html -->
  <div
    class="comment-body"
    data-testid="comment-body"
    v-html="html"
  />
  <!-- eslint-enable vue/no-v-html -->
</template>

<style scoped>
.comment-body :deep(p) {
  margin: 0 0 0.5rem;
}

.comment-body :deep(p:last-child) {
  margin-bottom: 0;
}

.comment-body :deep(pre),
.comment-body :deep(code) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.comment-body :deep(table) {
  border-collapse: collapse;
}

.comment-body :deep(th),
.comment-body :deep(td) {
  border: 1px solid var(--el-border-color);
  padding: 0.25rem 0.5rem;
}
</style>
