import { DOMWrapper, flushPromises } from "@vue/test-utils";
import { defineComponent, h, ref } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import { WORKSPACE_KIND_PATH } from "@/features/workspace/routes";
import { queryKeys } from "@/shared/api/queryKeys";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import { PIZZA_WATCH } from "./fixtures";
import watchesEn from "./locales/en-US";
import watchesZh from "./locales/zh-CN";
import WatchDialog from "./WatchDialog.vue";

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-dialog__wrapper, .el-popper")
    .forEach((node) => node.remove());
});

test("opens by loading the current watch and selecting that type", async () => {
  const { wrapper, requests } = await renderDialog();
  await flushPromises();

  const get = requests.find(
    (entry) =>
      entry.method === "GET" &&
      entry.path === "/api/projects/p1/watches/entity",
  );
  expect(get).toBeDefined();
  expect(get!.query.get("entity")).toBe(PIZZA_WATCH.entity);
  expect(get!.query.get("entityType")).toBe("CLASS");
  expect(radioChecked("分支")).toBe(true);
  wrapper.unmount();
});

test("confirming entity watch PUTs ENTITY and invalidates watch queries", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  const { wrapper, requests, queryClient } = await renderDialog();
  await flushPromises();

  await selectRadio("实体");
  await submitForm();
  await flushPromises();

  const put = requests.find(
    (entry) =>
      entry.method === "PUT" &&
      entry.path === "/api/projects/p1/watches/entity",
  );
  expect(put?.headers.get("X-XSRF-TOKEN")).toBe("csrf-token");
  expect(put?.body).toEqual({
    entity: PIZZA_WATCH.entity,
    entityType: "CLASS",
    watchType: "ENTITY",
  });
  const entityGets = requests.filter(
    (entry) =>
      entry.method === "GET" &&
      entry.path === "/api/projects/p1/watches/entity",
  );
  expect(entityGets.length).toBeGreaterThan(1);
  expect(queryClient.getQueryState(queryKeys.myWatches("p1"))?.isInvalidated).toBe(
    true,
  );
  wrapper.unmount();
});

test("load failure disables confirm so it cannot clear the watch", async () => {
  const { wrapper, requests } = await renderDialog({
    prefetchEntityWatch: false,
    handlers: {
      "GET /api/projects/{projectId}/watches/entity": () => ({
        status: 500,
        problem: { status: 500, code: "INTERNAL_ERROR", title: "Error" },
      }),
    },
  });
  await flushPromises();

  expect(document.body.textContent ?? "").toContain("服务器内部错误");
  const button = document.body.querySelector<HTMLButtonElement>(
    '[data-testid="watch-dialog-submit"]',
  );
  expect(button).not.toBeNull();
  expect(button!.disabled).toBe(true);
  await new DOMWrapper(button!).trigger("click");
  await flushPromises();
  expect(
    requests.find(
      (entry) =>
        entry.method === "PUT" &&
        entry.path === "/api/projects/p1/watches/entity",
    ),
  ).toBeUndefined();
  wrapper.unmount();
});

test("confirming none PUTs a null watch type", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  const { wrapper, requests } = await renderDialog();
  await flushPromises();

  await selectRadio("不关注");
  await submitForm();
  await flushPromises();

  const put = requests.find(
    (entry) =>
      entry.method === "PUT" &&
      entry.path === "/api/projects/p1/watches/entity",
  );
  expect(put?.body).toEqual({
    entity: PIZZA_WATCH.entity,
    entityType: "CLASS",
    watchType: null,
  });
  wrapper.unmount();
});

async function renderDialog(
  options: {
    prefetchEntityWatch?: boolean;
    handlers?: NonNullable<
      Parameters<typeof renderWithProviders>[1]
    >["handlers"];
  } = {},
) {
  const open = ref(true);
  const Host = defineComponent({
    name: "WatchDialogHost",
    setup() {
      return () =>
        h(WatchDialog, {
          projectId: "p1",
          entity: PIZZA_WATCH.entity,
          entityType: "CLASS",
          displayName: PIZZA_WATCH.displayName,
          modelValue: open.value,
          "onUpdate:modelValue": (value: boolean) => {
            open.value = value;
          },
        });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: `/projects/p1/class?entity=${encodeURIComponent(PIZZA_WATCH.entity)}`,
    handlers: {
      "GET /api/projects/{projectId}/watches/entity": () => ({
        json: PIZZA_WATCH,
      }),
      "PUT /api/projects/{projectId}/watches/entity": () => ({
        json: { ...PIZZA_WATCH, watchType: "ENTITY" },
      }),
      "GET /api/projects/{projectId}/watches": () => ({
        json: [PIZZA_WATCH],
      }),
      ...options.handlers,
    },
    routes: [
      {
        path: "/projects/:projectId",
        children: [
          {
            path: WORKSPACE_KIND_PATH,
            name: "workspace",
            component: Host,
          },
        ],
      },
    ],
  });
  mergeWatchLocales(rendered.wrapper);
  await rendered.queryClient.prefetchQuery({
    queryKey: queryKeys.myWatches("p1"),
    queryFn: () => Promise.resolve([PIZZA_WATCH]),
  });
  if (options.prefetchEntityWatch !== false) {
    await rendered.queryClient.prefetchQuery({
      queryKey: queryKeys.entityWatch("p1", "CLASS", PIZZA_WATCH.entity),
      queryFn: () => Promise.resolve(PIZZA_WATCH),
    });
  }
  await flushPromises();
  return { ...rendered, open };
}

async function selectRadio(label: string): Promise<void> {
  const radio = findRadio(label);
  expect(radio).not.toBeNull();
  await new DOMWrapper(radio!).trigger("click");
  await flushPromises();
}

async function submitForm(): Promise<void> {
  const button = document.body.querySelector<HTMLButtonElement>(
    '[data-testid="watch-dialog-submit"]',
  );
  expect(button).not.toBeNull();
  await new DOMWrapper(button!).trigger("click");
}

function radioChecked(label: string): boolean {
  const radio = findRadio(label);
  return radio?.classList.contains("is-checked") === true;
}

function findRadio(label: string): HTMLElement | null {
  return (
    Array.from(document.body.querySelectorAll<HTMLElement>(".el-radio")).find(
      (item) => item.textContent?.includes(label),
    ) ?? null
  );
}

function mergeWatchLocales(wrapper: {
  vm: { $: { appContext: { provides: Record<PropertyKey, unknown> } } };
}): void {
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
  i18n.global.mergeLocaleMessage("zh-CN", watchesZh);
  i18n.global.mergeLocaleMessage("en-US", watchesEn);
}
