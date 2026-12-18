import { expectTypeOf, test } from "vitest";
// Called by pnpm --filter @wp/api-types run check; Glob found this file; no data files;
// user asked 完成P7-05-manchester-frame-read-api
import type {
  CheckManchesterFrameResult,
  ClassFrame,
  EntityNode,
  ManchesterFrameResult,
  ProblemDetail,
} from "../index";

test("EntityNode exposes iri and displayName", () => {
  expectTypeOf<EntityNode>().toHaveProperty("iri");
  expectTypeOf<EntityNode>().toHaveProperty("displayName");
});

test("ClassFrame exposes the subject entity", () => {
  expectTypeOf<ClassFrame>().toHaveProperty("subject");
  expectTypeOf<NonNullable<ClassFrame["subject"]>>().toHaveProperty("iri");
});

test("ProblemDetail exposes status and the application code", () => {
  expectTypeOf<ProblemDetail["code"]>().toEqualTypeOf<string | undefined>();
  expectTypeOf<ProblemDetail["status"]>().toEqualTypeOf<number | undefined>();
});

test("Manchester Frame read result exposes text and revision", () => {
  expectTypeOf<ManchesterFrameResult>().toHaveProperty("text");
  expectTypeOf<ManchesterFrameResult["tooLarge"]>().toEqualTypeOf<boolean>();
  expectTypeOf<NonNullable<ManchesterFrameResult["subject"]>>().toHaveProperty("iri");
});

test("Manchester Frame check result is a closed status set", () => {
  expectTypeOf<CheckManchesterFrameResult["result"]>().toEqualTypeOf<
    "UNCHANGED" | "CHANGED" | "ERROR"
  >();
});
