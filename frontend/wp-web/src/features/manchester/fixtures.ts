import type {
  EntityNode,
  ManchesterFrameResult,
  ManchesterSyntaxErrorBody,
} from "@wp/api-types";

export const PROJECT_ID = "p1";
export const IRI = "http://ex.org#Widget";

export const SUBJECT: EntityNode = {
  iri: IRI,
  entityType: "CLASS",
  displayName: "Widget",
  deprecated: false,
  hasChildren: false,
};

export const INITIAL_TEXT = "Class: Widget\n\n";
export const EDITED_TEXT = "Class: Widget\nSubClassOf:\n        owl:Thing\n\n";
export const SAVED_TEXT = "Class: Widget\n\n    SubClassOf:\n        owl:Thing\n";
export const RENAMED_TEXT = "Class: Widget\nSubClassOf:\n        RenamedThing\n\n";
export const COMMIT_MESSAGE = "tighten the parent";

export const FRESH_ENTITY = {
  name: "Gadget",
  entityType: "CLASS",
} as const;

export const GADGET_TEXT = "Class: Widget\nSubClassOf:\n        Gadget\n\n";

export const AMBIGUOUS_A: EntityNode = {
  iri: "http://ex.org#GadgetA",
  entityType: "CLASS",
  displayName: "Gadget",
  deprecated: false,
  hasChildren: false,
};

export const AMBIGUOUS_B: EntityNode = {
  iri: "http://ex.org#GadgetB",
  entityType: "CLASS",
  displayName: "Gadget",
  deprecated: false,
  hasChildren: false,
};

export function syntaxError(
  overrides: Partial<ManchesterSyntaxErrorBody> = {},
): ManchesterSyntaxErrorBody {
  return {
    line: 3,
    column: 9,
    offset: GADGET_TEXT.indexOf("Gadget"),
    token: "Gadget",
    expectedEntityTypes: ["CLASS"],
    expectedKeywords: [],
    ambiguousEntities: [],
    ontologyLocator: false,
    message: "Encountered Gadget",
    ...overrides,
  };
}

export function manchesterResult(
  overrides: Partial<ManchesterFrameResult> = {},
): ManchesterFrameResult {
  return {
    subject: SUBJECT,
    text: INITIAL_TEXT,
    tooLarge: false,
    revision: 3,
    ...overrides,
  };
}
