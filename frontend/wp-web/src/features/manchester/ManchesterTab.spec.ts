import type { components } from "@wp/api-types";
import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { ElMessage, ElMessageBox } from "element-plus";
import { defineComponent, h, nextTick, reactive } from "vue";
import type { EntityTypeName } from "@/features/workspace/hierarchyKinds";
import { afterEach, expect, test, vi } from "vitest";
import framesEn from "@/features/frames/locales/en-US";
import framesZh from "@/features/frames/locales/zh-CN";
import { WORKSPACE_KIND_PATH } from "@/features/workspace/routes";
import { queryKeys } from "@/shared/api/queryKeys";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import {
  AMBIGUOUS_A,
  AMBIGUOUS_B,
  COMMIT_MESSAGE,
  EDITED_TEXT,
  FRESH_ENTITY,
  GADGET_TEXT,
  INITIAL_TEXT,
  IRI,
  manchesterResult,
  PROJECT_ID,
  RENAMED_TEXT,
  SAVED_TEXT,
  syntaxError,
} from "./fixtures";
import manchesterEn from "./locales/en-US";
import manchesterZh from "./locales/zh-CN";
import ManchesterTab from "./ManchesterTab.vue";
import { MANCHESTER_CHECK_DEBOUNCE_MS } from "./useManchesterCheck";
import { registration } from "./register";

type UpdateManchesterFrameRequest =
  components["schemas"]["UpdateManchesterFrameRequest"];

afterEach(() => {
  localStorage.removeItem("wp.locale");
  vi.useRealTimers();
  vi.restoreAllMocks();
  document.body
    .querySelectorAll(".el-popper, .el-select__popper, .el-message, .el-overlay")
    .forEach((node) => node.remove());
});

test("registers the manchester detail tab", () => {
  expect(registration.detailTabs).toEqual([
    {
      key: "manchester",
      labelKey: "manchester.tab",
      component: ManchesterTab,
    },
  ]);
});

test("readonly without EDIT_ONTOLOGY disables the editor and hides save", async () => {
  const { wrapper, requests } = await mountTab({
    actions: ["VIEW_PROJECT", "VIEW_CHANGES", "DOWNLOAD_PROJECT"],
  });
  await flushPromises();

  const text = wrapper.get('[data-testid="manchester-text"]');
  expect((text.element as HTMLTextAreaElement).readOnly).toBe(true);
  expect(wrapper.find('[aria-label="保存"]').exists()).toBe(false);
  expect(wrapper.text()).toContain("只读：你在本项目中没有编辑权限");

  await text.setValue(EDITED_TEXT);
  await flushPromises();
  expect(
    requests.some(
      (entry) =>
        entry.method === "PUT" &&
        entry.path === "/api/projects/p1/frames/manchester",
    ),
  ).toBe(false);
  wrapper.unmount();
});

test("tooLarge keeps the text read-only and explains why", async () => {
  const { wrapper, requests } = await mountTab({
    handlers: {
      "GET /api/projects/{id}/frames/manchester": () => ({
        json: manchesterResult({ tooLarge: true }),
      }),
    },
  });
  await flushPromises();

  const text = wrapper.get('[data-testid="manchester-text"]');
  expect((text.element as HTMLTextAreaElement).readOnly).toBe(true);
  expect((text.element as HTMLTextAreaElement).value).toBe(INITIAL_TEXT);
  expect(wrapper.find('[aria-label="保存"]').exists()).toBe(false);
  expect(wrapper.text()).toContain("描述超过 200 000 个字符，无法在此编辑。");
  expect(
    requests.some(
      (entry) =>
        entry.method === "PUT" &&
        entry.path === "/api/projects/p1/frames/manchester",
    ),
  ).toBe(false);
  wrapper.unmount();
});

test("unsupported entity types show a notice and skip loading", async () => {
  const { wrapper, requests } = await mountTab({
    entityType: "DATATYPE",
  });
  await flushPromises();

  expect(wrapper.text()).toContain("此实体类型暂不支持 Manchester 编辑。");
  expect(wrapper.find('[data-testid="manchester-text"]').exists()).toBe(false);
  expect(
    requests.some(
      (entry) =>
        entry.method === "GET" &&
        entry.path === "/api/projects/p1/frames/manchester",
    ),
  ).toBe(false);
  wrapper.unmount();
});

test("changing entity type reloads and discards the previous draft", async () => {
  const individualText = "Individual: Widget\n\n";
  const tabProps = reactive({
    projectId: PROJECT_ID,
    iri: IRI,
    entityType: "CLASS" as EntityTypeName,
  });
  const Host = defineComponent({
    name: "ManchesterTabTypeHost",
    setup() {
      return () => h(ManchesterTab, tabProps);
    },
  });
  const { wrapper } = await renderWithProviders(Host, {
    route: `/projects/p1/class?entity=${encodeURIComponent(IRI)}`,
    routes: [
      {
        path: `/projects/:projectId/${WORKSPACE_KIND_PATH}`,
        name: "workspace",
        component: Host,
      },
    ],
    handlers: {
      "GET /api/projects/{id}/frames/manchester": ({ query }) => ({
        json: manchesterResult({
          text: query.get("type") === "NAMED_INDIVIDUAL" ? individualText : INITIAL_TEXT,
        }),
      }),
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: PROJECT_ID,
          role: "CAN_EDIT",
          systemAdmin: false,
          actions: [...EDIT_ACTIONS],
        },
      }),
    },
  });
  mergeLocales(wrapper);
  await nextTick();
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await flushPromises();
  tabProps.entityType = "NAMED_INDIVIDUAL";
  await flushPromises();

  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(individualText);
  wrapper.unmount();
});

test("save sends from, to, commit message, and fresh entities", async () => {
  const { wrapper, requests } = await mountTab();
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await wrapper.get('[data-testid="manchester-message"]').setValue(COMMIT_MESSAGE);
  const tab = wrapper.getComponent(ManchesterTab);
  tab.vm.freshEntities = [{ ...FRESH_ENTITY }];
  await flushPromises();

  await clickSave(wrapper);
  await flushPromises();

  const put = requests.find(
    (entry) =>
      entry.method === "PUT" &&
      entry.path === "/api/projects/p1/frames/manchester",
  );
  expect(put).toBeDefined();
  expect(put!.query.get("type")).toBe("CLASS");
  expect(put!.query.get("iri")).toBe(IRI);
  const body = put!.body as UpdateManchesterFrameRequest;
  expect(body.from).toBe(INITIAL_TEXT);
  expect(body.to).toBe(EDITED_TEXT);
  expect(body.message).toBe(COMMIT_MESSAGE);
  expect(body.freshEntities).toEqual([{ ...FRESH_ENTITY }]);
  wrapper.unmount();
});

test("409 FRAME_CHANGED keeps the draft and prompts reload", async () => {
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  let current = manchesterResult();
  const { wrapper, requests } = await mountTab({
    handlers: {
      "GET /api/projects/{id}/frames/manchester": () => ({ json: current }),
      "PUT /api/projects/{id}/frames/manchester": () => ({
        status: 409,
        problem: { status: 409, code: "FRAME_CHANGED", title: "Conflict" },
      }),
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(EDITED_TEXT);
  expect(wrapper.text()).toContain("该实体已被其他人修改");

  const getsBefore = requests.filter(
    (entry) =>
      entry.method === "GET" &&
      entry.path === "/api/projects/p1/frames/manchester",
  ).length;
  current = manchesterResult({ text: SAVED_TEXT });
  const reload = wrapper
    .findAll("button")
    .find((button) => button.text().includes("刷新"));
  expect(reload).toBeDefined();
  await reload!.trigger("click");
  await flushPromises();

  expect(
    requests.filter(
      (entry) =>
        entry.method === "GET" &&
        entry.path === "/api/projects/p1/frames/manchester",
    ).length,
  ).toBeGreaterThan(getsBefore);
  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(SAVED_TEXT);
  wrapper.unmount();
});

test("400 MANCHESTER_SYNTAX_ERROR keeps the draft and shows the error panel", async () => {
  const error = syntaxError();
  const { wrapper } = await mountTab({
    handlers: {
      "PUT /api/projects/{id}/frames/manchester": () => ({
        status: 400,
        problem: {
          status: 400,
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
        },
      }),
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(GADGET_TEXT);
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(GADGET_TEXT);
  const live = wrapper.get('[data-testid="manchester-error-panel"]');
  expect(live.attributes("aria-live")).toBe("polite");
  expect(live.attributes("role")).toBe("status");
  expect(live.text()).toContain("第 3 行第 9 列");
  expect(live.text()).toContain("记号 Gadget");
  expect(
    wrapper.get('[data-testid="manchester-text"]').attributes("aria-invalid"),
  ).toBe("true");
  wrapper.unmount();
});

test("400 MANCHESTER_FOREIGN_AXIOM keeps the draft and shows the server message", async () => {
  const serverMessage = "Class: Bin SubClassOf: owl:Thing";
  const { wrapper } = await mountTab({
    handlers: {
      "PUT /api/projects/{id}/frames/manchester": () => ({
        status: 400,
        problem: {
          status: 400,
          code: "MANCHESTER_FOREIGN_AXIOM",
          message: serverMessage,
          foreignAxiom: serverMessage,
        },
      }),
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(EDITED_TEXT);
  expect(wrapper.get('[data-testid="manchester-error-panel"]').text()).toContain(
    serverMessage,
  );
  wrapper.unmount();
});

test("successful save uses the returned text as the next from and invalidates the structured frame", async () => {
  vi.spyOn(ElMessage, "success").mockImplementation(
    () => ({ close: () => undefined }) as never,
  );
  let putCount = 0;
  const { wrapper, requests, queryClient } = await mountTab({
    handlers: {
      "PUT /api/projects/{id}/frames/manchester": ({ body }) => {
        putCount += 1;
        const request = body as UpdateManchesterFrameRequest;
        if (putCount === 1) {
          expect(request.from).toBe(INITIAL_TEXT);
          return { json: manchesterResult({ text: SAVED_TEXT, revision: 4 }) };
        }
        expect(request.from).toBe(SAVED_TEXT);
        return {
          json: manchesterResult({
            text: `${SAVED_TEXT}    SubClassOf:\n        owl:Nothing\n`,
            revision: 5,
          }),
        };
      },
    },
  });
  await flushPromises();

  const frameKey = queryKeys.frame(PROJECT_ID, "CLASS", IRI);
  queryClient.setQueryData(frameKey, { subject: { iri: IRI } });
  expect(queryClient.getQueryState(frameKey)?.isInvalidated).toBe(false);

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(SAVED_TEXT);
  expect(queryClient.getQueryState(frameKey)?.isInvalidated).toBe(true);

  await wrapper.get('[data-testid="manchester-text"]').setValue(`${SAVED_TEXT}x`);
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  const puts = requests.filter(
    (entry) =>
      entry.method === "PUT" &&
      entry.path === "/api/projects/p1/frames/manchester",
  );
  expect(puts).toHaveLength(2);
  expect((puts[1]?.body as UpdateManchesterFrameRequest).from).toBe(SAVED_TEXT);
  wrapper.unmount();
});

test("renamed referenced entity (text changes, axioms unchanged) shows server-changed", async () => {
  const { wrapper, queryClient } = await mountTab();
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(EDITED_TEXT);
  await flushPromises();

  queryClient.setQueryData(
    queryKeys.manchesterFrame(PROJECT_ID, "CLASS", IRI),
    RENAMED_TEXT,
  );
  await flushPromises();

  expect(wrapper.text()).toContain("服务端数据已更新");
  expect(
    (wrapper.get('[data-testid="manchester-text"]').element as HTMLTextAreaElement)
      .value,
  ).toBe(EDITED_TEXT);
  wrapper.unmount();
});

test("live check after idle locates the token and create-as upserts then rechecks", async () => {
  vi.useFakeTimers();
  const error = syntaxError({
    expectedEntityTypes: ["CLASS", "OBJECT_PROPERTY"],
  });
  const { wrapper, requests } = await mountTab({
    handlers: {
      "POST /api/projects/{id}/frames/manchester/check": () => ({
        json: { result: "ERROR", error },
      }),
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="manchester-text"]').setValue(GADGET_TEXT);
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS);
  await flushPromises();

  expect(wrapper.get('[data-testid="manchester-error-panel"]').text()).toContain(
    "记号 Gadget",
  );
  const textarea = wrapper.get(
    '[data-testid="manchester-text"]',
  ).element as HTMLTextAreaElement;
  await wrapper.get('[data-testid="manchester-locate"]').trigger("click");
  expect(textarea.selectionStart).toBe(error.offset);

  await wrapper.get('[data-testid="manchester-create-as-CLASS"]').trigger("click");
  await flushPromises();
  const tab = wrapper.getComponent(ManchesterTab);
  expect(tab.vm.freshEntities).toEqual([{ name: "Gadget", entityType: "CLASS" }]);

  await wrapper
    .get('[data-testid="manchester-create-as-OBJECT_PROPERTY"]')
    .trigger("click");
  await flushPromises();
  expect(tab.vm.freshEntities).toEqual([
    { name: "Gadget", entityType: "OBJECT_PROPERTY" },
  ]);

  const checks = requests.filter(
    (entry) =>
      entry.method === "POST" &&
      entry.path === "/api/projects/p1/frames/manchester/check",
  );
  expect(checks.length).toBeGreaterThanOrEqual(2);
  expect(
    (checks[checks.length - 1]?.body as { freshEntities?: unknown }).freshEntities,
  ).toEqual([{ name: "Gadget", entityType: "OBJECT_PROPERTY" }]);
  wrapper.unmount();
  vi.useRealTimers();
});

test("live check hides create-as when the name is ambiguous", async () => {
  vi.useFakeTimers();
  const { wrapper } = await mountTab({
    handlers: {
      "POST /api/projects/{id}/frames/manchester/check": () => ({
        json: {
          result: "ERROR",
          error: syntaxError({
            ambiguousEntities: [AMBIGUOUS_A, AMBIGUOUS_B],
          }),
        },
      }),
    },
  });
  await flushPromises();
  await wrapper.get('[data-testid="manchester-text"]').setValue(GADGET_TEXT);
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS);
  await flushPromises();

  expect(wrapper.text()).toContain("名称有歧义");
  expect(wrapper.find('[data-testid="manchester-create-as-CLASS"]').exists()).toBe(
    false,
  );
  wrapper.unmount();
  vi.useRealTimers();
});

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
] as const;

const EDIT_ACTIONS = [...VIEW_ACTIONS, "EDIT_ONTOLOGY"] as const;

async function mountTab(options?: {
  actions?: readonly string[];
  entityType?: "CLASS" | "DATATYPE";
  handlers?: Record<
    string,
    (req: {
      params: Record<string, string>;
      query: URLSearchParams;
      body: unknown;
    }) => { status?: number; json?: unknown; problem?: object }
  >;
}) {
  const actions = options?.actions ?? [...EDIT_ACTIONS];
  const Host = defineComponent({
    name: "ManchesterTabHost",
    setup() {
      return () =>
        h(ManchesterTab, {
          projectId: PROJECT_ID,
          iri: IRI,
          entityType: options?.entityType,
        });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: `/projects/p1/class?entity=${encodeURIComponent(IRI)}`,
    routes: [
      {
        path: `/projects/:projectId/${WORKSPACE_KIND_PATH}`,
        name: "workspace",
        component: Host,
      },
    ],
    handlers: {
      "GET /api/projects/{id}/frames/manchester": () => ({
        json: manchesterResult(),
      }),
      "PUT /api/projects/{id}/frames/manchester": ({ body }) => {
        const request = body as UpdateManchesterFrameRequest;
        return {
          json: manchesterResult({
            text: request.to ?? INITIAL_TEXT,
            revision: 7,
          }),
        };
      },
      "POST /api/projects/{id}/frames/manchester/check": () => ({
        json: { result: "CHANGED" },
      }),
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: PROJECT_ID,
          role: actions.includes("EDIT_ONTOLOGY") ? "CAN_EDIT" : "CAN_VIEW",
          systemAdmin: false,
          actions: [...actions],
        },
      }),
      ...(options?.handlers ?? {}),
    },
  });
  const i18n = mergeLocales(rendered.wrapper);
  i18n.global.locale.value = "en-US";
  await nextTick();
  i18n.global.locale.value = "zh-CN";
  await nextTick();
  await flushPromises();
  return rendered;
}

async function clickSave(wrapper: VueWrapper): Promise<void> {
  const save = wrapper
    .findAll("button")
    .find((button) => button.text().includes("保存") && !button.text().includes("中"));
  expect(save).toBeDefined();
  expect(save!.attributes("disabled")).toBeUndefined();
  await save!.trigger("click");
}

function mergeLocales(wrapper: VueWrapper): {
  global: {
    mergeLocaleMessage: (locale: string, message: object) => void;
    locale: { value: string };
  };
} {
  const i18n = resolveI18n(wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", framesZh);
  i18n.global.mergeLocaleMessage("en-US", framesEn);
  i18n.global.mergeLocaleMessage("zh-CN", manchesterZh);
  i18n.global.mergeLocaleMessage("en-US", manchesterEn);
  return i18n;
}

function resolveI18n(wrapper: VueWrapper): {
  global: {
    mergeLocaleMessage: (locale: string, message: object) => void;
    locale: { value: string };
  };
} {
  const provides = wrapper.vm.$.appContext.provides as Record<
    PropertyKey,
    {
      global: {
        mergeLocaleMessage: (locale: string, message: object) => void;
        locale: { value: string };
      };
    }
  >;
  const key = Reflect.ownKeys(provides).find(
    (entry) => String(entry) === "Symbol(vue-i18n)",
  );
  expect(key).toBeDefined();
  const i18n = provides[key as PropertyKey];
  if (i18n === undefined) {
    throw new Error("vue-i18n provide missing");
  }
  return i18n;
}
