import { flushPromises } from "@vue/test-utils";
import { defineComponent, h } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import { queryKeys } from "@/shared/api/queryKeys";
import { ApiError } from "@/shared/api/problem";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import type { EntityFormsResult } from "./api";
import { entityFormsResult, textFormData } from "./fixtures";
import { useEntityFormsEditor } from "./useEntityFormsEditor";

type Editor = ReturnType<typeof useEntityFormsEditor>;

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
] as const;

const EDIT_ACTIONS = [...VIEW_ACTIONS, "EDIT_ONTOLOGY"] as const;

afterEach(() => {
  localStorage.removeItem("wp.locale");
});

test("readOnly when EDIT_ONTOLOGY denied and save does not request", async () => {
  const save = vi.fn(async () => ({
    forms: entityFormsResult(),
    revision: 1,
  }));
  const { editor } = await mountEditor({
    initial: entityFormsResult([textFormData()], 3),
    save,
    actions: [...VIEW_ACTIONS],
  });
  await flushPromises();

  expect(editor.readOnly.value).toBe(true);
  editor.draft.value = entityFormsResult([textFormData("edited")], 3);
  await editor.save();
  await flushPromises();

  expect(save).not.toHaveBeenCalled();
});

test("save sends pristine head as expectedHead baseline via pristine/edited", async () => {
  const initial = entityFormsResult([textFormData("old")], 5);
  const save = vi.fn(
    async (body: {
      pristine: EntityFormsResult;
      edited: EntityFormsResult;
    }) => ({
      forms: { ...body.edited, head: 6 },
      revision: 6,
    }),
  );
  const { editor } = await mountEditor({ initial, save });
  await flushPromises();

  editor.draft.value = entityFormsResult([textFormData("new")], 5);
  await editor.save();
  await flushPromises();

  expect(save).toHaveBeenCalledTimes(1);
  const body = save.mock.calls[0]?.[0];
  expect(body?.pristine.head).toBe(5);
  expect(body?.pristine.forms[0]?.values[0]?.value).toMatchObject({
    lexical: "old",
  });
  expect(body?.edited.forms[0]?.values[0]?.value).toMatchObject({
    lexical: "new",
  });
  expect(editor.draft.value?.head).toBe(6);
  expect(editor.isDirty.value).toBe(false);
});

test("409 STALE_HEAD sets conflict and keeps the draft", async () => {
  const save = vi.fn(async () => {
    throw new ApiError(409, { status: 409, code: "STALE_HEAD" });
  });
  const { editor } = await mountEditor({
    initial: entityFormsResult([textFormData()], 3),
    save,
  });
  await flushPromises();

  editor.draft.value = entityFormsResult([textFormData("edited")], 3);
  await editor.save();
  await flushPromises();

  expect(editor.conflict.value).toBe(true);
  expect(editor.isDirty.value).toBe(true);
});

test("409 FORM_DATA_CHANGED sets conflict and keeps the draft", async () => {
  const save = vi.fn(async () => {
    throw new ApiError(409, { status: 409, code: "FORM_DATA_CHANGED" });
  });
  const { editor } = await mountEditor({
    initial: entityFormsResult([textFormData()], 3),
    save,
  });
  await flushPromises();

  editor.draft.value = entityFormsResult([textFormData("edited")], 3);
  await editor.save();
  await flushPromises();

  expect(editor.conflict.value).toBe(true);
  expect(editor.draft.value?.forms[0]?.values[0]?.value).toMatchObject({
    lexical: "edited",
  });
});

async function mountEditor(options: {
  initial: EntityFormsResult;
  load?: () => Promise<EntityFormsResult>;
  save?: (body: {
    pristine: EntityFormsResult;
    edited: EntityFormsResult;
  }) => Promise<{ forms: EntityFormsResult; revision: number }>;
  actions?: readonly string[];
}) {
  const load = options.load ?? (async () => options.initial);
  const save =
    options.save ??
    (async (body) => ({
      forms: body.edited,
      revision: body.pristine.head + 1,
    }));
  const actions = options.actions ?? [...EDIT_ACTIONS];
  let editor!: Editor;

  const Probe = defineComponent({
    name: "EntityFormsEditorProbe",
    setup() {
      editor = useEntityFormsEditor({
        projectId: "p1",
        queryKey: queryKeys.entityForms("p1", "http://ex.org#Widget"),
        load,
        save,
      });
      return () => h("div", editor.draft.value?.entity ?? "pending");
    },
  });

  const rendered = await renderWithProviders(Probe, {
    handlers: {
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: "p1",
          role: actions.includes("EDIT_ONTOLOGY") ? "CAN_EDIT" : "CAN_VIEW",
          systemAdmin: false,
          actions: [...actions],
        },
      }),
    },
  });
  await flushPromises();
  return { ...rendered, editor };
}
