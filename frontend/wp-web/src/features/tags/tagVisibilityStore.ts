import { defineStore } from "pinia";
import { computed, ref } from "vue";

export const useTagVisibilityStore = defineStore("tagVisibility", () => {
  const hiddenTagIds = ref<ReadonlySet<string>>(new Set());
  const hiddenCount = computed(() => hiddenTagIds.value.size);

  function isHidden(tagId: string): boolean {
    return hiddenTagIds.value.has(tagId);
  }

  function setHidden(tagId: string, hidden: boolean): void {
    const next = new Set(hiddenTagIds.value);
    if (hidden) {
      next.add(tagId);
    } else {
      next.delete(tagId);
    }
    hiddenTagIds.value = next;
  }

  function nodeHiddenByTags(
    tags: readonly { tagId: string }[] | null | undefined,
  ): boolean {
    if (tags === null || tags === undefined || hiddenTagIds.value.size === 0) {
      return false;
    }
    return tags.some((tag) => hiddenTagIds.value.has(tag.tagId));
  }

  return { hiddenTagIds, hiddenCount, isHidden, setHidden, nodeHiddenByTags };
});
