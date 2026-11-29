import type { components } from "@wp/api-types";
import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { ElMessageBox } from "element-plus";
import { defineComponent, h } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import { WORKSPACE_KIND_PATH } from "@/features/workspace/routes";
import framesEn from "@/features/frames/locales/en-US";
import framesZh from "@/features/frames/locales/zh-CN";
import inputsEn from "@/features/frames/inputs/locales/en-US";
import inputsZh from "@/features/frames/inputs/locales/zh-CN";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import EntityFormsTab from "./EntityFormsTab.vue";
import {
  ENTITY_IRI,
  entityFormsResult,
  GRID_FIELD_ID,
  textFormData,
} from "./fixtures";
import formsEn from "./locales/en-US";
import formsZh from "./locales/zh-CN";

type SetEntityFormsDataRequest =
  components["schemas"]["SetEntityFormsDataRequest"];

afterEach(() => {
  localStorage.removeItem("wp.locale");
  vi.restoreAllMocks();
  document.body
    .querySelectorAll(".el-popper, .el-select__popper, .el-message, .el-overlay")
    .forEach((node) => node.remove());
});

test("readonly without EDIT_ONTOLOGY disables inputs and hides save", async () => {
  const { wrapper, requests } = await mountTab({
    actions: ["VIEW_PROJECT", "VIEW_CHANGES", "DOWNLOAD_PROJECT"],
  });
  await flushPromises();

  const lexical = wrapper.get('[data-testid="annotation-lexical"]');
  expect((lexical.element as HTMLTextAreaElement).disabled).toBe(true);
  expect(wrapper.find('[aria-label="保存"]').exists()).toBe(false);
  expect(wrapper.text()).toContain("只读：你在本项目中没有编辑权限");
  expect(wrapper.text()).toContain("GRID");

  await lexical.setValue("不应保存");
  await flushPromises();
  expect(
    requests.some(
      (entry) =>
        entry.method === "PUT" &&
        entry.path === "/api/projects/p1/entity-forms",
    ),
  ).toBe(false);
  wrapper.unmount();
});

test("save sends expectedHead from loaded head with pristine and edited", async () => {
  const { wrapper, requests } = await mountTab();
  await flushPromises();

  const lexical = wrapper.get('[data-testid="annotation-lexical"]');
  await lexical.setValue("新注释");
  await flushPromises();

  await clickSave(wrapper);
  await flushPromises();

  const put = requests.find(
    (entry) =>
      entry.method === "PUT" && entry.path === "/api/projects/p1/entity-forms",
  );
  expect(put).toBeDefined();
  const body = put!.body as SetEntityFormsDataRequest;
  expect(body.entity).toBe(ENTITY_IRI);
  expect(body.expectedHead).toBe(3);
  expect(body.pristine[0]?.values[0]?.value).toMatchObject({
    lexical: "old comment",
  });
  expect(body.edited[0]?.values[0]?.value).toMatchObject({
    lexical: "新注释",
  });
  wrapper.unmount();
});

test("409 STALE_HEAD shows conflict and reload refetches", async () => {
  let putCount = 0;
  let current = entityFormsResult([textFormData()], 3);
  const { wrapper, requests } = await mountTab({
    handlers: {
      "GET /api/projects/{projectId}/entity-forms": () => ({ json: current }),
      "PUT /api/projects/{projectId}/entity-forms": () => {
        putCount += 1;
        if (putCount === 1) {
          return {
            status: 409,
            problem: { status: 409, code: "STALE_HEAD" },
          };
        }
        return { json: { head: 4 } };
      },
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="annotation-lexical"]').setValue("冲突稿");
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(wrapper.find('[data-testid="forms-conflict-hint"]').exists()).toBe(
    true,
  );
  expect(wrapper.text()).toContain("项目修订或表单数据已变更");

  current = entityFormsResult([textFormData("服务器值")], 4);
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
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
        entry.path === "/api/projects/p1/entity-forms",
    ).length,
  ).toBeGreaterThan(1);
  expect(
    (wrapper.get('[data-testid="annotation-lexical"]').element as HTMLTextAreaElement)
      .value,
  ).toBe("服务器值");
  wrapper.unmount();
});

test("409 FORM_DATA_CHANGED shows conflict hint", async () => {
  const { wrapper } = await mountTab({
    handlers: {
      "PUT /api/projects/{projectId}/entity-forms": () => ({
        status: 409,
        problem: { status: 409, code: "FORM_DATA_CHANGED" },
      }),
    },
  });
  await flushPromises();

  await wrapper.get('[data-testid="annotation-lexical"]').setValue("改动");
  await flushPromises();
  await clickSave(wrapper);
  await flushPromises();

  expect(wrapper.find('[data-testid="forms-conflict-hint"]').exists()).toBe(
    true,
  );
  wrapper.unmount();
});

test("GRID control renders readonly placeholder", async () => {
  const { wrapper } = await mountTab();
  await flushPromises();

  expect(
    wrapper.get(`[data-testid="form-field-${GRID_FIELD_ID}"]`).text(),
  ).toContain("GRID");
  wrapper.unmount();
});

const EDIT_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
  "EDIT_ONTOLOGY",
] as const;

async function mountTab(options?: {
  actions?: readonly string[];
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
    name: "EntityFormsTabHost",
    setup() {
      return () =>
        h(EntityFormsTab, {
          projectId: "p1",
          iri: ENTITY_IRI,
        });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: `/projects/p1/class?entity=${encodeURIComponent(ENTITY_IRI)}`,
    routes: [
      {
        path: `/projects/:projectId/${WORKSPACE_KIND_PATH}`,
        name: "workspace",
        component: Host,
      },
    ],
    handlers: {
      "GET /api/projects/{projectId}/entity-forms": () => ({
        json: entityFormsResult([textFormData()], 3),
      }),
      "PUT /api/projects/{projectId}/entity-forms": () => ({
        json: { head: 4 },
      }),
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: "p1",
          role: actions.includes("EDIT_ONTOLOGY") ? "CAN_EDIT" : "CAN_VIEW",
          systemAdmin: false,
          actions: [...actions],
        },
      }),
      ...(options?.handlers ?? {}),
    },
  });
  mergeLocales(rendered.wrapper);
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

function mergeLocales(wrapper: VueWrapper): void {
  const i18n = resolveI18n(wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", framesZh);
  i18n.global.mergeLocaleMessage("en-US", framesEn);
  i18n.global.mergeLocaleMessage("zh-CN", inputsZh);
  i18n.global.mergeLocaleMessage("en-US", inputsEn);
  i18n.global.mergeLocaleMessage("zh-CN", formsZh);
  i18n.global.mergeLocaleMessage("en-US", formsEn);
}

function resolveI18n(wrapper: VueWrapper): {
  global: { mergeLocaleMessage: (locale: string, message: object) => void };
} {
  const provides = wrapper.vm.$.appContext.provides as Record<
    PropertyKey,
    { global: { mergeLocaleMessage: (locale: string, message: object) => void } }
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
