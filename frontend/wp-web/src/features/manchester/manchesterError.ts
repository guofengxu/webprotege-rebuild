import type {
  CheckManchesterFrameResult,
  EntityNode,
  FreshEntityRequestBody,
  ManchesterSyntaxErrorBody,
  ProblemDetail,
} from "@wp/api-types";
import type { ComposerTranslation } from "vue-i18n";

export const NESTING_ERROR_MESSAGE = "nesting deeper than 100";

export type CreateAsType = FreshEntityRequestBody["entityType"];

export const CREATE_AS_TYPES = [
  "CLASS",
  "OBJECT_PROPERTY",
  "DATA_PROPERTY",
  "ANNOTATION_PROPERTY",
  "NAMED_INDIVIDUAL",
] as const satisfies readonly CreateAsType[];

export type ManchesterErrorModel = {
  error?: ManchesterSyntaxErrorBody;
  foreignAxiom?: string;
};

export function formatManchesterError(
  t: ComposerTranslation,
  model: ManchesterErrorModel,
): string {
  if (model.foreignAxiom !== undefined && model.foreignAxiom.length > 0) {
    return t("manchester.error.foreignAxiom", { text: model.foreignAxiom });
  }
  const error = model.error;
  if (error === undefined) {
    return "";
  }
  const parts: string[] = [
    t("manchester.error.at", {
      line: String(error.line),
      column: String(error.column),
    }),
  ];
  const token = error.token ?? "";
  if (token.length > 0) {
    parts.push(t("manchester.error.token", { token }));
  }
  if (error.ontologyLocator) {
    parts.push(t("manchester.error.ontologyLocator"));
  }
  if (error.message === NESTING_ERROR_MESSAGE) {
    parts.push(t("manchester.error.nesting"));
  }
  if (error.expectedEntityTypes.length > 0) {
    const types = error.expectedEntityTypes
      .map((type) => entityTypeLabel(t, type))
      .join(t("manchester.error.listSeparator"));
    parts.push(t("manchester.error.expectedTypes", { types }));
  }
  if (error.expectedKeywords.length > 0) {
    const keywords = [...error.expectedKeywords]
      .sort((left, right) => left.localeCompare(right))
      .join(t("manchester.error.listSeparator"));
    parts.push(t("manchester.error.expectedKeywords", { keywords }));
  }
  if (error.ambiguousEntities.length > 0) {
    const candidates = error.ambiguousEntities
      .map((entity) =>
        t("manchester.error.ambiguousItem", {
          name: entity.displayName,
          type: entityTypeLabel(t, entity.entityType),
          iri: entity.iri,
        }),
      )
      .join(t("manchester.error.listSeparator"));
    parts.push(t("manchester.error.ambiguous", { candidates }));
  }
  return parts.join(t("manchester.error.partSeparator"));
}

export function createAsTypes(
  error: ManchesterSyntaxErrorBody | undefined,
  canEdit: boolean,
): CreateAsType[] {
  if (!canEdit || error === undefined) {
    return [];
  }
  const token = error.token ?? "";
  if (token.length === 0 || error.expectedEntityTypes.length === 0) {
    return [];
  }
  if (error.ambiguousEntities.length > 0) {
    return [];
  }
  return error.expectedEntityTypes.filter(isCreateAsType);
}

export function freshEntityName(token: string): string {
  if (token.length >= 2 && token.startsWith("'") && token.endsWith("'")) {
    return token.slice(1, -1);
  }
  return token;
}

export function upsertFreshEntity(
  list: readonly FreshEntityRequestBody[],
  name: string,
  entityType: CreateAsType,
): FreshEntityRequestBody[] {
  return [
    ...list.filter((item) => item.name !== name),
    { name, entityType },
  ];
}

export function errorModelFromCheck(
  result: CheckManchesterFrameResult | undefined,
): ManchesterErrorModel | undefined {
  if (result === undefined || result.result !== "ERROR") {
    return undefined;
  }
  if (result.error !== undefined) {
    return { error: result.error };
  }
  if (result.foreignAxiom !== undefined && result.foreignAxiom.length > 0) {
    return { foreignAxiom: result.foreignAxiom };
  }
  return undefined;
}

export function errorModelFromProblem(
  problem: ProblemDetail | undefined,
  code: string | undefined,
): ManchesterErrorModel | undefined {
  if (code === "MANCHESTER_FOREIGN_AXIOM") {
    const text =
      textField(problem?.["foreignAxiom"]) ?? textField(problem?.["message"]);
    if (text === undefined) {
      return undefined;
    }
    return { foreignAxiom: text };
  }
  if (code !== "MANCHESTER_SYNTAX_ERROR" || problem === undefined) {
    return undefined;
  }
  const error = syntaxErrorFromRecord(problem);
  return error === undefined ? undefined : { error };
}

function entityTypeLabel(t: ComposerTranslation, type: string): string {
  const key = `manchester.entityType.${type}`;
  const translated = t(key);
  return translated === key ? type : translated;
}

function isCreateAsType(value: string): value is CreateAsType {
  return (CREATE_AS_TYPES as readonly string[]).includes(value);
}

function syntaxErrorFromRecord(
  record: Record<string, unknown>,
): ManchesterSyntaxErrorBody | undefined {
  const line = numberField(record["line"]);
  const column = numberField(record["column"]);
  const offset = numberField(record["offset"]);
  if (line === undefined || column === undefined || offset === undefined) {
    return undefined;
  }
  const expectedEntityTypes = stringArray(record["expectedEntityTypes"]);
  const expectedKeywords = stringArray(record["expectedKeywords"]);
  const ambiguousEntities = entityNodeArray(record["ambiguousEntities"]);
  const ontologyLocator = record["ontologyLocator"];
  if (
    expectedEntityTypes === undefined ||
    expectedKeywords === undefined ||
    ambiguousEntities === undefined ||
    typeof ontologyLocator !== "boolean"
  ) {
    return undefined;
  }
  return {
    line,
    column,
    offset,
    token: textField(record["token"]),
    expectedEntityTypes,
    expectedKeywords,
    ambiguousEntities,
    ontologyLocator,
    message: textField(record["message"]) ?? "",
  };
}

function numberField(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function textField(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0 ? value : undefined;
}

const ENTITY_NODE_TYPES: readonly EntityNode["entityType"][] = [
  "CLASS",
  "OBJECT_PROPERTY",
  "DATA_PROPERTY",
  "ANNOTATION_PROPERTY",
  "NAMED_INDIVIDUAL",
  "DATATYPE",
  "IRI",
  "ONTOLOGY",
];

function entityTypeField(value: unknown): EntityNode["entityType"] | undefined {
  if (typeof value !== "string") {
    return undefined;
  }
  return ENTITY_NODE_TYPES.find((type) => type === value);
}

function stringArray(value: unknown): string[] | undefined {
  if (!Array.isArray(value) || value.some((item) => typeof item !== "string")) {
    return undefined;
  }
  return value;
}

function entityNodeArray(value: unknown): EntityNode[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const nodes: EntityNode[] = [];
  for (const item of value) {
    if (typeof item !== "object" || item === null || Array.isArray(item)) {
      return undefined;
    }
    const record = item as Record<string, unknown>;
    const iri = textField(record["iri"]);
    const entityType = entityTypeField(record["entityType"]);
    const displayName = textField(record["displayName"]);
    if (iri === undefined || entityType === undefined || displayName === undefined) {
      return undefined;
    }
    nodes.push({
      iri,
      entityType,
      displayName,
      deprecated: record["deprecated"] === true,
      hasChildren: record["hasChildren"] === true,
    });
  }
  return nodes;
}
