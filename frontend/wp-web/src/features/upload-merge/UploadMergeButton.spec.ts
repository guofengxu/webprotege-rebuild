import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { defineComponent, h } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import UploadMergeButton from "./UploadMergeButton.vue";
import uploadMergeEn from "./locales/en-US";
import uploadMergeZh from "./locales/zh-CN";

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
] as const;

const MERGE_ACTIONS = [
  ...VIEW_ACTIONS,
  "UPLOAD_AND_MERGE",
  "UPLOAD_AND_MERGE_ADDITIONS",
] as const;

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  vi.restoreAllMocks();
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-dialog__wrapper, .el-popper")
    .forEach((node) => node.remove());
});

test("hides the button when both merge actions are missing", async () => {
  const { wrapper } = await renderButton({
    "GET /api/projects/{id}/permissions/me": () => ({
      json: {
        projectId: "p1",
        role: "CAN_VIEW",
        systemAdmin: false,
        actions: [...VIEW_ACTIONS],
      },
    }),
  });
  await flushPromises();

  expect(findActionButton(wrapper)).toBeUndefined();
  wrapper.unmount();
});

test("shows the button when only UPLOAD_AND_MERGE is allowed", async () => {
  const { wrapper } = await renderButton({
    "GET /api/projects/{id}/permissions/me": () => ({
      json: {
        projectId: "p1",
        role: "CAN_MANAGE",
        systemAdmin: false,
        actions: [...VIEW_ACTIONS, "UPLOAD_AND_MERGE"],
      },
    }),
  });
  await flushPromises();

  expect(findActionButton(wrapper)).toBeDefined();
  wrapper.unmount();
});

test("shows the button when only UPLOAD_AND_MERGE_ADDITIONS is allowed", async () => {
  const { wrapper } = await renderButton({
    "GET /api/projects/{id}/permissions/me": () => ({
      json: {
        projectId: "p1",
        role: "CAN_MANAGE",
        systemAdmin: false,
        actions: [...VIEW_ACTIONS, "UPLOAD_AND_MERGE_ADDITIONS"],
      },
    }),
  });
  await flushPromises();

  expect(findActionButton(wrapper)).toBeDefined();
  wrapper.unmount();
});

test("shows the button when both merge actions are allowed", async () => {
  const { wrapper } = await renderButton();
  await flushPromises();

  expect(findActionButton(wrapper)?.text()).toContain("上传并合并");
  wrapper.unmount();
});

async function renderButton(
  handlers: NonNullable<
    Parameters<typeof renderWithProviders>[1]
  >["handlers"] = {},
) {
  const Host = defineComponent({
    name: "UploadMergeButtonHost",
    setup() {
      return () => h(UploadMergeButton, { projectId: "p1" });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: "/projects/p1/class",
    handlers: {
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: "p1",
          role: "CAN_MANAGE",
          systemAdmin: false,
          actions: [...MERGE_ACTIONS],
        },
      }),
      "GET /api/projects/{id}/ontologies": () => ({ json: [] }),
      ...handlers,
    },
  });
  mergeLocales(rendered.wrapper);
  await flushPromises();
  return rendered;
}

function mergeLocales(wrapper: VueWrapper): void {
  const i18n = resolveI18n(wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", uploadMergeZh);
  i18n.global.mergeLocaleMessage("en-US", uploadMergeEn);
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

function findActionButton(
  wrapper: Awaited<ReturnType<typeof renderButton>>["wrapper"],
) {
  return wrapper
    .findAll("button")
    .find((button) => button.text().includes("上传并合并"));
}
