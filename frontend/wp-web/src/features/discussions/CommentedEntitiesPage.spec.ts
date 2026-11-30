import { flushPromises } from "@vue/test-utils";
import { afterEach, expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import CommentedEntitiesPage from "./CommentedEntitiesPage.vue";
import { COMMENTED_PAGE } from "./fixtures";

afterEach(() => {
  localStorage.removeItem("wp.locale");
});

test("lists commented entities and navigates to the entity workspace", async () => {
  const { wrapper, router, requests } = await renderWithProviders(
    CommentedEntitiesPage,
    {
      route: "/projects/p1/discussions",
      routes: [
        {
          path: "/projects/:projectId",
          children: [
            {
              path: "discussions",
              name: "discussions",
              component: CommentedEntitiesPage,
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
        "GET /api/projects/{projectId}/discussions/commented-entities": () => ({
          json: COMMENTED_PAGE,
        }),
      },
    },
  );
  await flushPromises();

  const request = requests.find(
    (entry) =>
      entry.method === "GET" &&
      entry.path === "/api/projects/p1/discussions/commented-entities",
  );
  expect(request).toBeDefined();
  expect(request!.query.get("page")).toBe("0");

  const open = wrapper
    .findAll("a")
    .find((anchor) => anchor.text() === "http://ex.org/Pizza");
  expect(open).toBeDefined();
  await open!.trigger("click");
  await flushPromises();

  expect(router.currentRoute.value.path).toBe("/projects/p1/class");
  expect(router.currentRoute.value.query.entity).toBe("http://ex.org/Pizza");
  wrapper.unmount();
});
