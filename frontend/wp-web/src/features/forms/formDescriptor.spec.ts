import { expect, test } from "vitest";
import {
  isEditableControl,
  parseFormDescriptor,
  pickLanguage,
} from "./formDescriptor";
import { numberDescriptor, textDescriptor } from "./fixtures";

test("parseFormDescriptor extracts TEXT, NUMBER, and GRID fields", () => {
  const parsed = parseFormDescriptor(textDescriptor());
  expect(parsed?.formId).toBe("11111111-1111-1111-1111-111111111111");
  expect(parsed?.fields.map((field) => field.controlType)).toEqual([
    "TEXT",
    "GRID",
  ]);
  expect(isEditableControl("TEXT")).toBe(true);
  expect(isEditableControl("NUMBER")).toBe(true);
  expect(isEditableControl("GRID")).toBe(false);

  const number = parseFormDescriptor(numberDescriptor());
  expect(number?.fields[0]?.controlType).toBe("NUMBER");
});

test("pickLanguage prefers locale then language then en", () => {
  const map = { en: "Comment", zh: "注释", "zh-CN": "注释简体" };
  expect(pickLanguage(map, "zh-CN")).toBe("注释简体");
  expect(pickLanguage({ en: "Comment", zh: "注释" }, "zh-CN")).toBe("注释");
  expect(pickLanguage({ en: "Comment" }, "de")).toBe("Comment");
});

test("parseFormDescriptor returns undefined for invalid trees", () => {
  expect(parseFormDescriptor(null)).toBeUndefined();
  expect(parseFormDescriptor({ label: { en: "x" } })).toBeUndefined();
});
