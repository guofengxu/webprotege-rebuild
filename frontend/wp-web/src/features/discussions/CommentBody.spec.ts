import { expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import CommentBody from "./CommentBody.vue";

test("renders server HTML without interpreting Markdown source", async () => {
  const { wrapper } = await renderWithProviders(CommentBody, {
    props: { html: "<p>Hello <em>there</em></p>" },
  });
  expect(wrapper.html()).toContain("<em>there</em>");
  expect(wrapper.text()).toContain("Hello there");
  wrapper.unmount();
});
