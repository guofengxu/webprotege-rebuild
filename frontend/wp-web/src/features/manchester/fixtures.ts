import type { EntityNode, ManchesterFrameResult } from "@wp/api-types";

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
