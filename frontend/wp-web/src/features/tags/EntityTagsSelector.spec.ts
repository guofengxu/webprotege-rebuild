import type { ProjectTagResponse } from "@wp/api-types";
import { flushPromises } from "@vue/test-utils";
import { afterEach, expect, test } from "vitest";
import { defineComponent, h, nextTick, ref } from "vue";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import EntityTagsSelector from "./EntityTagsSelector.vue";
import TagChips from "./TagChips.vue";

const TAG_REVIEW = {
  tagId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  label: "Review",
  description: "Needs review",
  color: "#111111",
  backgroundColor: "#eeeeee",
  criteria: [],
};

const TAG_DONE = {
  tagId: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
  label: "Done",
  description: "",
  color: "#004400",
  backgroundColor: "#ccffcc",
  criteria: [],
};

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  localStorage.removeItem("wp.locale");
});

test("without EDIT_ENTITY_TAGS the apply action is disabled", async () => {
  const { wrapper, requests } = await mountSelector({
    actions: ["VIEW_PROJECT"],
  });
  await flushPromises();

  expect(wrapper.text()).toContain(
    "需要 EDIT_ENTITY_TAGS 权限才能修改实体标签",
  );
  const apply = wrapper
    .findAll("button")
    .find((button) => /应用|Apply/.test(button.text()));
  expect(apply?.attributes("disabled")).toBeDefined();
  expect(
    requests.filter(
      (request) =>
        request.method === "PUT" &&
        request.path === "/api/projects/p1/tags/entity",
    ),
  ).toHaveLength(0);
  wrapper.unmount();
});

test("applying tags updates chips from the saved response", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  const chips = ref([
    {
      tagId: TAG_REVIEW.tagId,
      label: TAG_REVIEW.label,
      color: TAG_REVIEW.color,
      backgroundColor: TAG_REVIEW.backgroundColor,
    },
  ]);

  const Host = defineComponent({
    name: "EntityTagsHost",
    setup() {
      const open = ref(true);
      return () =>
        h("div", [
          h(TagChips, { tags: chips.value }),
          h(EntityTagsSelector, {
            projectId: "p1",
            entity: "http://example.org/Child",
            entityType: "CLASS",
            displayName: "Child",
            modelValue: open.value,
            "onUpdate:modelValue": (value: boolean) => {
              open.value = value;
            },
            onUpdated: (tags: readonly ProjectTagResponse[]) => {
              chips.value = tags.map((tag) => ({
                tagId: tag.tagId,
                label: tag.label,
                color: tag.color ?? "",
                backgroundColor: tag.backgroundColor ?? "",
              }));
            },
          }),
        ]);
    },
  });

  const { wrapper, requests } = await renderWithProviders(Host, {
    handlers: {
      "GET /api/projects/{id}/permissions/me": () => ({
        json: { actions: ["VIEW_PROJECT", "EDIT_ENTITY_TAGS"] },
      }),
      "GET /api/projects/{id}/tags": () => ({
        json: [TAG_REVIEW, TAG_DONE],
      }),
      "GET /api/projects/{id}/tags/entity": () => ({
        json: {
          entity: "http://example.org/Child",
          entityType: "CLASS",
          tags: [TAG_REVIEW],
        },
      }),
      "PUT /api/projects/{id}/tags/entity": () => ({
        json: {
          entity: "http://example.org/Child",
          entityType: "CLASS",
          tags: [TAG_REVIEW, TAG_DONE],
        },
      }),
    },
  });
  await flushPromises();

  expect(wrapper.get('[data-testid="tag-chips"]').text()).toContain("Review");
  expect(wrapper.get('[data-testid="tag-chips"]').text()).not.toContain("Done");

  const doneCheckbox = wrapper
    .findAll('input[type="checkbox"]')
    .find((input) => input.attributes("value") === TAG_DONE.tagId);
  expect(doneCheckbox).toBeDefined();
  await doneCheckbox!.setValue(true);
  await wrapper
    .findAll("button")
    .find((button) => /应用|Apply/.test(button.text()))!
    .trigger("click");
  await flushPromises();
  await nextTick();

  const put = requests.find(
    (request) =>
      request.method === "PUT" &&
      request.path === "/api/projects/p1/tags/entity",
  );
  expect(put?.body).toEqual({
    entity: "http://example.org/Child",
    entityType: "CLASS",
    from: [TAG_REVIEW.tagId],
    to: [TAG_REVIEW.tagId, TAG_DONE.tagId],
  });
  expect(wrapper.get('[data-testid="tag-chips"]').text()).toContain("Done");
  wrapper.unmount();
});

async function mountSelector({
  actions = ["VIEW_PROJECT", "EDIT_ENTITY_TAGS"] as const,
}: {
  actions?: readonly string[];
} = {}) {
  const Host = defineComponent({
    name: "SelectorOnlyHost",
    setup() {
      const open = ref(true);
      return () =>
        h(EntityTagsSelector, {
          projectId: "p1",
          entity: "http://example.org/Child",
          entityType: "CLASS",
          displayName: "Child",
          modelValue: open.value,
          "onUpdate:modelValue": (value: boolean) => {
            open.value = value;
          },
        });
    },
  });
  return renderWithProviders(Host, {
    handlers: {
      "GET /api/projects/{id}/permissions/me": () => ({
        json: { actions: [...actions] },
      }),
      "GET /api/projects/{id}/tags": () => ({
        json: [TAG_REVIEW, TAG_DONE],
      }),
      "GET /api/projects/{id}/tags/entity": () => ({
        json: {
          entity: "http://example.org/Child",
          entityType: "CLASS",
          tags: [TAG_REVIEW],
        },
      }),
    },
  });
}
