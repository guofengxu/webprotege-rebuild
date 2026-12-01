import { flushPromises } from "@vue/test-utils";
import { nextTick } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import { MY_WATCHES, NONE_WATCH, PIZZA_WATCH } from "./fixtures";
import watchesEn from "./locales/en-US";
import watchesZh from "./locales/zh-CN";
import WatchesPage from "./WatchesPage.vue";

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  localStorage.removeItem("wp.locale");
});

test("lists watches with display names and opens the entity in the workspace", async () => {
  const { wrapper, router, requests } = await mountPage();
  await flushPromises();

  const list = requests.find(
    (entry) =>
      entry.method === "GET" && entry.path === "/api/projects/p1/watches",
  );
  expect(list).toBeDefined();
  expect(wrapper.text()).toContain("Pizza");
  expect(wrapper.text()).toContain("Margherita");
  expect(wrapper.text()).toContain("分支");
  expect(wrapper.text()).toContain("实体");

  const open = wrapper.findAll("a").find((anchor) => anchor.text() === "Pizza");
  expect(open).toBeDefined();
  await open!.trigger("click");
  await flushPromises();

  expect(router.currentRoute.value.path).toBe("/projects/p1/class");
  expect(router.currentRoute.value.query.entity).toBe(PIZZA_WATCH.entity);
  wrapper.unmount();
});

test("unwatch clears that row and refreshes the list", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  let watches = [...MY_WATCHES];
  const { wrapper, requests } = await mountPage({
    "GET /api/projects/{projectId}/watches": () => ({ json: watches }),
    "PUT /api/projects/{projectId}/watches/entity": () => {
      watches = watches.filter((row) => row.entity !== PIZZA_WATCH.entity);
      return { json: NONE_WATCH };
    },
  });
  await flushPromises();

  const unwatch = wrapper
    .findAll("button")
    .find((button) => button.attributes("aria-label") === "取消关注 Pizza");
  expect(unwatch).toBeDefined();
  const heading = wrapper.find("#watches-heading").element as HTMLElement;
  const focusHeading = vi.spyOn(heading, "focus");
  await unwatch!.trigger("click");
  await flushPromises();
  await nextTick();

  const put = requests.find(
    (entry) =>
      entry.method === "PUT" &&
      entry.path === "/api/projects/p1/watches/entity",
  );
  expect(put?.headers.get("X-XSRF-TOKEN")).toBe("csrf-token");
  expect(put?.body).toEqual({
    entity: PIZZA_WATCH.entity,
    entityType: "CLASS",
    watchType: null,
  });
  expect(
    wrapper.findAll("a").find((anchor) => anchor.text() === "Pizza"),
  ).toBeUndefined();
  expect(wrapper.text()).toContain("Margherita");
  expect(wrapper.find("[aria-live='polite']").text()).toBe("已取消关注 Pizza");
  expect(focusHeading).toHaveBeenCalled();
  wrapper.unmount();
});

async function mountPage(
  handlers: NonNullable<
    Parameters<typeof renderWithProviders>[1]
  >["handlers"] = {},
) {
  return renderWithProviders(WatchesPage, {
    route: "/projects/p1/watches",
    routes: [
      {
        path: "/projects/:projectId",
        children: [
          {
            path: "watches",
            name: "watches",
            component: WatchesPage,
          },
          {
            path: ":kind(class|object-property|data-property|annotation-property|individual)",
            name: "workspace",
            component: { template: "<div>workspace</div>" },
          },
        ],
      },
    ],
    handlers: {
      "GET /api/projects/{projectId}/watches": () => ({ json: MY_WATCHES }),
      "PUT /api/projects/{projectId}/watches/entity": () => ({
        json: NONE_WATCH,
      }),
      ...handlers,
    },
  }).then((rendered) => {
    mergeWatchLocales(rendered.wrapper);
    return rendered;
  });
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
