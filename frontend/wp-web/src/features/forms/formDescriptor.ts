export type ParsedFormField = {
  id: string;
  label: Record<string, string>;
  controlType: string;
  readOnly: boolean;
  help: Record<string, string>;
};

export type ParsedFormDescriptor = {
  formId: string;
  label: Record<string, string>;
  fields: ParsedFormField[];
};

const EDITABLE_CONTROLS = new Set(["TEXT", "NUMBER"]);

export function isEditableControl(controlType: string): boolean {
  return EDITABLE_CONTROLS.has(controlType);
}

export function parseFormDescriptor(
  descriptor: unknown,
): ParsedFormDescriptor | undefined {
  const root = asRecord(descriptor);
  if (root === undefined) {
    return undefined;
  }
  const formId = asString(root["formId"]);
  if (formId === undefined) {
    return undefined;
  }
  const fieldsRaw = root["fields"];
  if (!Array.isArray(fieldsRaw)) {
    return undefined;
  }
  const fields: ParsedFormField[] = [];
  for (const entry of fieldsRaw) {
    const field = parseField(entry);
    if (field !== undefined) {
      fields.push(field);
    }
  }
  return {
    formId,
    label: asLanguageMap(root["label"]),
    fields,
  };
}

export function pickLanguage(
  map: Record<string, string>,
  locale: string,
): string {
  const exact = map[locale];
  if (exact !== undefined && exact.length > 0) {
    return exact;
  }
  const language = locale.split("-")[0];
  if (language !== undefined) {
    const short = map[language];
    if (short !== undefined && short.length > 0) {
      return short;
    }
  }
  const en = map["en"];
  if (en !== undefined && en.length > 0) {
    return en;
  }
  const first = Object.values(map).find((value) => value.length > 0);
  return first ?? "";
}

function parseField(value: unknown): ParsedFormField | undefined {
  const field = asRecord(value);
  if (field === undefined) {
    return undefined;
  }
  const id = asString(field["id"]);
  if (id === undefined) {
    return undefined;
  }
  const control = asRecord(field["control"]);
  const controlType = asString(control?.["type"]) ?? "OTHER";
  return {
    id,
    label: asLanguageMap(field["label"]),
    controlType,
    readOnly: field["readOnly"] === true,
    help: asLanguageMap(field["help"]),
  };
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return undefined;
  }
  return value as Record<string, unknown>;
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0 ? value : undefined;
}

function asLanguageMap(value: unknown): Record<string, string> {
  const record = asRecord(value);
  if (record === undefined) {
    return {};
  }
  const result: Record<string, string> = {};
  for (const [key, entry] of Object.entries(record)) {
    if (typeof entry === "string") {
      result[key] = entry;
    }
  }
  return result;
}
