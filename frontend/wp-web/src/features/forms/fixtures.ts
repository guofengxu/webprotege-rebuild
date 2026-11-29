import type { components } from "@wp/api-types";

export type EntityFormData = components["schemas"]["EntityFormData"];
export type EntityFormsResult = components["schemas"]["EntityFormsResult"];
export type EntityFormFieldValue = components["schemas"]["EntityFormFieldValue"];

export const ENTITY_IRI = "http://ex.org#Widget";
export const TEXT_FORM_ID = "11111111-1111-1111-1111-111111111111";
export const NUMBER_FORM_ID = "22222222-2222-2222-2222-222222222222";
export const TEXT_FIELD_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
export const NUMBER_FIELD_ID = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
export const GRID_FIELD_ID = "cccccccc-cccc-cccc-cccc-cccccccccccc";

const XSD_STRING = "http://www.w3.org/2001/XMLSchema#string";
const XSD_DECIMAL = "http://www.w3.org/2001/XMLSchema#decimal";
const COMMENT = "http://www.w3.org/2000/01/rdf-schema#comment";
const MASS = "http://ex.org#mass";

export function textDescriptor(
  formId: string = TEXT_FORM_ID,
  fieldId: string = TEXT_FIELD_ID,
): Record<string, unknown> {
  return {
    formId,
    label: { en: "Comment form", zh: "注释表单" },
    fields: [
      {
        id: fieldId,
        owlBinding: { type: "PROPERTY", property: COMMENT },
        label: { en: "Comment", zh: "注释" },
        fieldRun: "START",
        control: {
          type: "TEXT",
          placeholder: { en: "Enter comment" },
          stringType: "SIMPLE_STRING",
          lineMode: "SINGLE_LINE",
        },
        repeatability: "NON_REPEATABLE",
        optionality: "OPTIONAL",
        readOnly: false,
        initialExpansionState: "COLLAPSED",
        help: { en: "Help" },
      },
      {
        id: GRID_FIELD_ID,
        owlBinding: { type: "PROPERTY", property: COMMENT },
        label: { en: "Parts", zh: "部件" },
        fieldRun: "START",
        control: { type: "GRID", columns: [] },
        repeatability: "NON_REPEATABLE",
        optionality: "OPTIONAL",
        readOnly: false,
        initialExpansionState: "COLLAPSED",
        help: {},
      },
    ],
  };
}

export function numberDescriptor(
  formId: string = NUMBER_FORM_ID,
  fieldId: string = NUMBER_FIELD_ID,
): Record<string, unknown> {
  return {
    formId,
    label: { en: "Mass form", zh: "质量表单" },
    fields: [
      {
        id: fieldId,
        owlBinding: { type: "PROPERTY", property: MASS },
        label: { en: "Mass", zh: "质量" },
        fieldRun: "START",
        control: {
          type: "NUMBER",
          format: "#.#",
          length: 6,
          placeholder: { en: "0" },
          widgetType: "PLAIN",
        },
        repeatability: "NON_REPEATABLE",
        optionality: "OPTIONAL",
        readOnly: false,
        initialExpansionState: "EXPANDED",
        help: {},
      },
    ],
  };
}

export function textFormData(lexical = "old comment"): EntityFormData {
  return {
    formId: TEXT_FORM_ID,
    descriptor: textDescriptor() as EntityFormData["descriptor"],
    values: [
      {
        fieldId: TEXT_FIELD_ID,
        value: {
          type: "literal",
          lexical,
          datatype: XSD_STRING,
        },
      },
    ],
  };
}

export function numberFormData(lexical = "1.5"): EntityFormData {
  return {
    formId: NUMBER_FORM_ID,
    descriptor: numberDescriptor() as EntityFormData["descriptor"],
    values: [
      {
        fieldId: NUMBER_FIELD_ID,
        value: {
          type: "literal",
          lexical,
          datatype: XSD_DECIMAL,
        },
      },
    ],
  };
}

export function entityFormsResult(
  forms: EntityFormData[] = [textFormData(), numberFormData()],
  head = 3,
): EntityFormsResult {
  return {
    entity: ENTITY_IRI,
    forms,
    head,
  };
}
