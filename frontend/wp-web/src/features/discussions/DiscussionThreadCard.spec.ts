import { flushPromises } from "@vue/test-utils";
import { defineComponent, h } from "vue";
import { afterEach, expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import { COMMENT_BOB, OPEN_THREAD } from "./fixtures";
import DiscussionThreadCard from "./DiscussionThreadCard.vue";

afterEach(() => {
  localStorage.removeItem("wp.locale");
});

test("posts a reply to an open thread", async () => {
  const Host = defineComponent({
    name: "ThreadCardHost",
    setup() {
      return () =>
        h(DiscussionThreadCard, {
          projectId: "p1",
          thread: OPEN_THREAD,
          currentUserId: "alice",
          canCreate: true,
          canEditOwn: true,
          canSetStatus: true,
        });
    },
  });
  const { wrapper, requests } = await renderWithProviders(Host, {
    handlers: {
      "POST /api/projects/{projectId}/discussions/threads/{threadId}/comments":
        () => ({
          status: 201,
          json: COMMENT_BOB,
        }),
    },
  });
  await flushPromises();

  const textarea = wrapper
    .findAll("textarea")
    .find((input) => input.attributes("aria-label") === "回复");
  expect(textarea).toBeDefined();
  await textarea!.setValue("A reply");
  await wrapper.get("form.thread-card__reply").trigger("submit");
  await flushPromises();

  const post = requests.find(
    (entry) =>
      entry.method === "POST" &&
      entry.path.includes("/comments") &&
      !entry.path.endsWith("/comments/"),
  );
  expect(post).toBeDefined();
  expect(post!.body).toEqual({ body: "A reply" });
  wrapper.unmount();
});
