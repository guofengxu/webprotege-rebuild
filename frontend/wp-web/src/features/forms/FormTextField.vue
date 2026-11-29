<script setup lang="ts">
import type { LiteralValue } from "@wp/api-types";
import { computed } from "vue";
import LiteralValueInput from "@/features/frames/LiteralValueInput.vue";
import { literalValue } from "@/features/frames/frameModel";
import { DEFAULT_DATATYPE } from "@/features/frames/builtins";

const EMPTY_TEXT = literalValue("", DEFAULT_DATATYPE.iri);

const props = withDefaults(
  defineProps<{
    modelValue: LiteralValue | undefined;
    disabled?: boolean;
  }>(),
  {
    disabled: false,
  },
);

const emit = defineEmits<{
  "update:modelValue": [value: LiteralValue];
}>();

const boundValue = computed(() => props.modelValue ?? EMPTY_TEXT);

function onUpdate(value: LiteralValue): void {
  emit("update:modelValue", value);
}
</script>

<template>
  <LiteralValueInput
    :model-value="boundValue"
    :disabled="disabled"
    @update:model-value="onUpdate"
  />
</template>
