<script setup lang="ts">
import type { LiteralValue } from "@wp/api-types";
import { computed } from "vue";
import { useI18n } from "vue-i18n";
import { isLiteralValue } from "@/features/frames/frameModel";
import type { EntityFormData, EntityFormFieldValue } from "./api";
import {
  parseFormDescriptor,
  pickLanguage,
  type ParsedFormField,
} from "./formDescriptor";
import FormNumberField from "./FormNumberField.vue";
import FormReadonlyPlaceholder from "./FormReadonlyPlaceholder.vue";
import FormTextField from "./FormTextField.vue";

const props = defineProps<{
  form: EntityFormData;
  disabled: boolean;
}>();

const emit = defineEmits<{
  "update:form": [form: EntityFormData];
}>();

const { t, locale } = useI18n();

const parsed = computed(() => parseFormDescriptor(props.form.descriptor));

const fields = computed(() => parsed.value?.fields ?? []);

function fieldLabel(field: ParsedFormField): string {
  const label = pickLanguage(field.label, locale.value);
  return label.length > 0 ? label : field.id;
}

function labelId(fieldId: string): string {
  return `form-field-${fieldId}-label`;
}

function fieldValue(fieldId: string): LiteralValue | undefined {
  const entry = props.form.values.find((value) => value.fieldId === fieldId);
  if (entry === undefined || !isLiteralValue(entry.value)) {
    return undefined;
  }
  return entry.value;
}

function fieldDisabled(field: ParsedFormField): boolean {
  return props.disabled || field.readOnly;
}

function setFieldValue(fieldId: string, value: LiteralValue): void {
  if (props.disabled) {
    return;
  }
  const nextValues = replaceFieldValue(props.form.values, fieldId, value);
  emit("update:form", { ...props.form, values: nextValues });
}

function replaceFieldValue(
  values: EntityFormFieldValue[],
  fieldId: string,
  value: LiteralValue,
): EntityFormFieldValue[] {
  const index = values.findIndex((entry) => entry.fieldId === fieldId);
  if (index < 0) {
    return [...values, { fieldId, value }];
  }
  return values.map((entry, i) =>
    i === index ? { fieldId, value } : entry,
  );
}
</script>

<template>
  <div
    class="form-field-list"
    data-testid="form-field-list"
  >
    <p
      v-if="parsed === undefined"
      class="form-field-list__empty"
      role="status"
    >
      {{ t("forms.invalidDescriptor") }}
    </p>
    <p
      v-else-if="fields.length === 0"
      class="form-field-list__empty"
      role="status"
    >
      {{ t("forms.emptyFields") }}
    </p>
    <div
      v-for="field in fields"
      :key="field.id"
      class="form-field-list__field"
      role="group"
      :aria-labelledby="labelId(field.id)"
      :data-testid="`form-field-${field.id}`"
    >
      <h4
        :id="labelId(field.id)"
        class="form-field-list__label"
      >
        {{ fieldLabel(field) }}
      </h4>
      <FormTextField
        v-if="field.controlType === 'TEXT'"
        :model-value="fieldValue(field.id)"
        :disabled="fieldDisabled(field)"
        @update:model-value="setFieldValue(field.id, $event)"
      />
      <FormNumberField
        v-else-if="field.controlType === 'NUMBER'"
        :model-value="fieldValue(field.id)"
        :field-label="fieldLabel(field)"
        :disabled="fieldDisabled(field)"
        @update:model-value="setFieldValue(field.id, $event)"
      />
      <FormReadonlyPlaceholder
        v-else
        :control-type="field.controlType"
      />
    </div>
  </div>
</template>

<style scoped>
.form-field-list {
  display: flex;
  flex-direction: column;
  gap: var(--wp-space-3, 0.75rem);
}

.form-field-list__field {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
}

.form-field-list__label {
  margin: 0;
  font-size: 0.875rem;
  font-weight: 600;
}

.form-field-list__empty {
  margin: 0;
  color: var(--el-text-color-secondary);
}
</style>
