<script setup lang="ts">
import type { LiteralValue } from "@wp/api-types";
import { computed } from "vue";
import { useI18n } from "vue-i18n";
import { literalValue } from "@/features/frames/frameModel";

const XSD_DECIMAL = "http://www.w3.org/2001/XMLSchema#decimal";

const props = withDefaults(
  defineProps<{
    modelValue: LiteralValue | undefined;
    fieldLabel?: string;
    disabled?: boolean;
  }>(),
  {
    fieldLabel: "",
    disabled: false,
  },
);

const emit = defineEmits<{
  "update:modelValue": [value: LiteralValue];
}>();

const { t } = useI18n();

const lexical = computed({
  get(): string {
    return props.modelValue?.lexical ?? "";
  },
  set(value: string) {
    const datatype = props.modelValue?.datatype ?? XSD_DECIMAL;
    emit("update:modelValue", literalValue(value, datatype));
  },
});

const inputLabel = computed(() =>
  props.fieldLabel.length > 0
    ? t("forms.fieldNumber", { field: props.fieldLabel })
    : t("forms.numberValue"),
);
</script>

<template>
  <div class="form-number-field">
    <el-input
      v-model="lexical"
      type="text"
      inputmode="decimal"
      data-testid="form-number-lexical"
      :disabled="disabled"
      :aria-label="inputLabel"
    />
  </div>
</template>

<style scoped>
.form-number-field {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}
</style>
