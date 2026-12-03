import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { afterEach, expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import ProjectTagsTab from "./ProjectTagsTab.vue";

const TAG_A = {
  tagId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  label: "Review",
  description: "Needs review",
  color: "#111111",
  backgroundColor: "#eeeeee",
  criteria: [],
};

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  localStorage.removeItem("wp.locale");
});

test("without EDIT_PROJECT_TAGS the catalogue editor is read-only", async () => {
  const { wrapper, requests } = await mountTab({
    actions: ["VIEW_PROJECT"],
  });
  await flushPromises();

  expect(wrapper.text()).toContain("只读：需要 EDIT_PROJECT_TAGS 权限才能修改");
  expect(findSaveButton(wrapper).exists()).toBe(false);
  expect(findAddButton(wrapper).exists()).toBe(false);
  expect(
    wrapper
      .findAll('input[name^="label-"], textarea[name^="description-"]')
      .every((input) => input.attributes("disabled") !== undefined),
  ).toBe(true);
  expect(
    requests.filter(
      (request) =>
        request.method === "PUT" && request.path === "/api/projects/p1/tags",
    ),
  ).toHaveLength(0);
  wrapper.unmount();
});

test("with EDIT_PROJECT_TAGS can replace the catalogue", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  const { wrapper, requests } = await mountTab({
    actions: ["VIEW_PROJECT", "EDIT_PROJECT_TAGS"],
  });
  await flushPromises();

  expect(wrapper.text()).not.toContain(
    "只读：需要 EDIT_PROJECT_TAGS 权限才能修改",
  );
  expect(findSaveButton(wrapper).exists()).toBe(true);

  await wrapper
    .get('input[name="label-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"]')
    .setValue("Reviewed");
  await wrapper.get("form").trigger("submit");
  await flushPromises();

  const put = requests.find(
    (request) =>
      request.method === "PUT" && request.path === "/api/projects/p1/tags",
  );
  expect(put?.body).toEqual([
    {
      tagId: TAG_A.tagId,
      label: "Reviewed",
      description: TAG_A.description,
      color: TAG_A.color,
      backgroundColor: TAG_A.backgroundColor,
    },
  ]);
  wrapper.unmount();
});

async function mountTab({
  actions = ["VIEW_PROJECT", "EDIT_PROJECT_TAGS"] as const,
}: {
  actions?: readonly string[];
} = {}) {
  return renderWithProviders(ProjectTagsTab, {
    props: { projectId: "p1" },
    handlers: {
      "GET /api/projects/{id}/permissions/me": () => ({
        json: { actions: [...actions] },
      }),
      "GET /api/projects/{id}/tags": () => ({ json: [TAG_A] }),
      "PUT /api/projects/{id}/tags": (req) => ({
        json: Array.isArray(req.body) ? req.body : [TAG_A],
      }),
    },
  });
}

function findSaveButton(wrapper: VueWrapper) {
  return (
    wrapper
      .findAll("button")
      .find((button) => /保存|Save/.test(button.text())) ?? {
      exists: () => false,
    }
  );
}

function findAddButton(wrapper: VueWrapper) {
  return (
    wrapper
      .findAll("button")
      .find((button) => /新增标签|Add tag/.test(button.text())) ?? {
      exists: () => false,
    }
  );
}
