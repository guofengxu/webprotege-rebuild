import type { CheckManchesterFrameResult, ProblemDetail } from "@wp/api-types";
import { expect, test } from "vitest";
import {
  AMBIGUOUS_A,
  AMBIGUOUS_B,
  FRESH_ENTITY,
  syntaxError,
} from "./fixtures";
import {
  createAsTypes,
  errorModelFromCheck,
  errorModelFromProblem,
  freshEntityName,
  upsertFreshEntity,
} from "./manchesterError";

test("createAsTypes requires a token, expected types, no ambiguity, and edit permission", () => {
  expect(createAsTypes(syntaxError(), true)).toEqual(["CLASS"]);
  expect(createAsTypes(syntaxError(), false)).toEqual([]);
  expect(createAsTypes(syntaxError({ token: "" }), true)).toEqual([]);
  expect(createAsTypes(syntaxError({ expectedEntityTypes: [] }), true)).toEqual(
    [],
  );
  expect(
    createAsTypes(
      syntaxError({ ambiguousEntities: [AMBIGUOUS_A, AMBIGUOUS_B] }),
      true,
    ),
  ).toEqual([]);
});

test("createAsTypes keeps first-period types and drops datatype", () => {
  expect(
    createAsTypes(
      syntaxError({
        expectedEntityTypes: [
          "CLASS",
          "OBJECT_PROPERTY",
          "DATA_PROPERTY",
          "ANNOTATION_PROPERTY",
          "NAMED_INDIVIDUAL",
          "DATATYPE",
        ],
      }),
      true,
    ),
  ).toEqual([
    "CLASS",
    "OBJECT_PROPERTY",
    "DATA_PROPERTY",
    "ANNOTATION_PROPERTY",
    "NAMED_INDIVIDUAL",
  ]);
});

test("freshEntityName strips matching single quotes", () => {
  expect(freshEntityName("Gadget")).toBe("Gadget");
  expect(freshEntityName("'Gadget'")).toBe("Gadget");
});

test("upsertFreshEntity replaces the type when the name is already listed", () => {
  expect(upsertFreshEntity([{ ...FRESH_ENTITY }], "Gadget", "OBJECT_PROPERTY")).toEqual(
    [{ name: "Gadget", entityType: "OBJECT_PROPERTY" }],
  );
  expect(upsertFreshEntity([], "Gadget", "CLASS")).toEqual([{ ...FRESH_ENTITY }]);
});

test("errorModelFromCheck maps ERROR payloads and ignores other results", () => {
  const error = syntaxError();
  expect(errorModelFromCheck({ result: "ERROR", error })).toEqual({ error });
  expect(
    errorModelFromCheck({
      result: "ERROR",
      foreignAxiom: "Class: Bin",
    }),
  ).toEqual({ foreignAxiom: "Class: Bin" });
  expect(
    errorModelFromCheck({ result: "CHANGED" } satisfies CheckManchesterFrameResult),
  ).toBeUndefined();
  expect(errorModelFromCheck(undefined)).toBeUndefined();
});

test("errorModelFromProblem maps save 400 syntax and foreign-axiom bodies", () => {
  const error = syntaxError();
  const syntaxProblem: ProblemDetail = {
    code: "MANCHESTER_SYNTAX_ERROR",
    line: error.line,
    column: error.column,
    offset: error.offset,
    token: error.token,
    expectedEntityTypes: error.expectedEntityTypes,
    expectedKeywords: error.expectedKeywords,
    ambiguousEntities: error.ambiguousEntities,
    ontologyLocator: error.ontologyLocator,
    message: error.message,
  };
  expect(
    errorModelFromProblem(syntaxProblem, "MANCHESTER_SYNTAX_ERROR"),
  ).toEqual({ error });

  expect(
    errorModelFromProblem(
      { code: "MANCHESTER_FOREIGN_AXIOM", foreignAxiom: "Class: Bin" },
      "MANCHESTER_FOREIGN_AXIOM",
    ),
  ).toEqual({ foreignAxiom: "Class: Bin" });
});
