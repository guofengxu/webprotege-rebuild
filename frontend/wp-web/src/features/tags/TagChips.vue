<script setup lang="ts">
import type { EntityTagSummary } from "@wp/api-types";
import { computed } from "vue";
import { useI18n } from "vue-i18n";

const props = defineProps<{
  tags?: readonly EntityTagSummary[] | null;
  /** When true, hide from AT (name already in an ancestor aria-label). */
  decorative?: boolean;
}>();

const { t } = useI18n();

const items = computed(() => props.tags ?? []);
const HEX = /^#([\da-f]{3}|[\da-f]{6})$/i;

function chipStyle(tag: EntityTagSummary): Record<string, string> {
  const style: Record<string, string> = {};
  if (typeof tag.color === "string" && HEX.test(tag.color)) {
    style.color = tag.color;
  }
  if (
    typeof tag.backgroundColor === "string" &&
    HEX.test(tag.backgroundColor)
  ) {
    style.backgroundColor = tag.backgroundColor;
  }
  return style;
}
</script>

<template>
  <ul
    v-if="items.length > 0"
    class="tag-chips"
    data-testid="tag-chips"
    :aria-label="decorative ? undefined : t('tags.chipsLabel')"
    :aria-hidden="decorative ? 'true' : undefined"
    :role="decorative ? 'presentation' : undefined"
  >
    <li
      v-for="tag in items"
      :key="tag.tagId"
      class="tag-chips__chip"
      :style="chipStyle(tag)"
      :title="tag.label"
    >
      {{ tag.label }}
    </li>
  </ul>
</template>

<style scoped>
.tag-chips {
  display: inline-flex;
  flex-wrap: nowrap;
  gap: 0.25rem;
  margin: 0;
  padding: 0;
  list-style: none;
  max-width: 100%;
  overflow: hidden;
}

.tag-chips__chip {
  display: inline-flex;
  align-items: center;
  max-width: 8rem;
  padding: 0.1rem 0.4rem;
  overflow: hidden;
  font-size: var(--wp-font-size-xs, 0.75rem);
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
  border-radius: 0.25rem;
  border: 1px solid var(--wp-color-border, #d0d5dd);
}
</style>
