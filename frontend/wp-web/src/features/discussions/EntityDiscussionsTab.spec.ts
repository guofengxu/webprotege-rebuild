import { flushPromises } from "@vue/test-utils";
import { defineComponent, h } from "vue";
import { afterEach, expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import {
  COMMENT_ALICE,
  COMMENT_BOB,
  OPEN_THREAD,
} from "./fixtures";
import EntityDiscussionsTab from "./EntityDiscussionsTab.vue";

const ENTITY_IRI = "http://ex.org/Pizza";
const PROJECT_ID = "p1";

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "VIEW_OBJECT_COMMENT",
] as const;

const COMMENT_ACTIONS = [
  ...VIEW_ACTIONS,
  "CREATE_OBJECT_COMMENT",
  "EDIT_OWN_OBJECT_COMMENT",
  "SET_OBJECT_COMMENT_STATUS",
] as const;

afterEach(() => {
  localStorage.removeItem("wp.locale");
});

test("loads threads and renders server renderedBody HTML", async () => {
  const { wrapper, requests } = await mountTab(COMMENT_ACTIONS);
  await flushPromises();

  const request = requests.find(
    (entry) =>
      entry.method === "GET" &&
      entry.path === "/api/projects/p1/discussions/threads",
  );
  expect(request).toBeDefined();
  expect(request!.query.get("entity")).toBe(ENTITY_IRI);
  expect(request!.query.get("entityType")).toBe("CLASS");

  const body = wrapper.find('[data-testid="comment-body"]');
  expect(body.exists()).toBe(true);
  expect(body.html()).toContain("<strong>world</strong>");
  expect(wrapper.text()).not.toContain("Hello **world**");
  wrapper.unmount();
});

test("creates a new thread with Markdown body", async () => {
  const { wrapper, requests } = await mountTab(COMMENT_ACTIONS);
  await flushPromises();

  const newThread = wrapper
    .findAll("button")
    .find((button) => button.text() === "新建讨论");
  expect(newThread).toBeDefined();
  await newThread!.trigger("click");
  await flushPromises();

  const textarea = wrapper.get("textarea");
  await textarea.setValue("First comment");
  await wrapper.get("form").trigger("submit");
  await flushPromises();

  const post = requests.find(
    (entry) =>
      entry.method === "POST" &&
      entry.path.includes("/discussions/threads"),
  );
  expect(post).toBeDefined();
  expect(post!.body).toEqual({
    entity: ENTITY_IRI,
    entityType: "CLASS",
    body: "First comment",
  });
  wrapper.unmount();
});

test("shows edit and delete only for own comments", async () => {
  const { wrapper } = await mountTab(COMMENT_ACTIONS, {
    userId: "alice",
  });
  await flushPromises();

  const buttons = wrapper.findAll("button").map((button) => button.text());
  expect(buttons).toContain("编辑");
  expect(buttons).toContain("删除");
  // Bob's comment should not expose edit controls for alice beyond alice's own.
  const commentBlocks = wrapper.findAll(".thread-card__comment");
  expect(commentBlocks).toHaveLength(2);
  expect(commentBlocks[0]!.text()).toContain("编辑");
  expect(commentBlocks[1]!.text()).not.toContain("编辑");
  wrapper.unmount();
});

async function mountTab(
  actions: readonly string[],
  user: { userId?: string } = {},
) {
  const Host = defineComponent({
    name: "EntityDiscussionsHost",
    setup() {
      return () =>
        h(EntityDiscussionsTab, {
          projectId: PROJECT_ID,
          iri: ENTITY_IRI,
        });
    },
  });
  return renderWithProviders(Host, {
    route: `/projects/${PROJECT_ID}/class?entity=${encodeURIComponent(ENTITY_IRI)}`,
    routes: [
      {
        path: "/projects/:projectId",
        children: [
          {
            path: ":kind(class|object-property|data-property|annotation-property|individual)",
            name: "workspace",
            component: Host,
          },
        ],
      },
    ],
    handlers: {
      "GET /api/auth/me": () => ({
        json: {
          userId: user.userId ?? "alice",
          displayName: "Alice",
          email: "alice@example.com",
          appRoles: [],
        },
      }),
      "GET /api/projects/{id}/permissions/me": () => ({
        json: { actions: [...actions] },
      }),
      "GET /api/projects/{projectId}/discussions/threads": () => ({
        json: [OPEN_THREAD],
      }),
      "POST /api/projects/{projectId}/discussions/threads": () => ({
        status: 201,
        json: [
          {
            ...OPEN_THREAD,
            comments: [COMMENT_ALICE],
          },
        ],
      }),
      "POST /api/projects/{projectId}/discussions/threads/{threadId}/comments":
        () => ({
          status: 201,
          json: COMMENT_BOB,
        }),
    },
  });
}
