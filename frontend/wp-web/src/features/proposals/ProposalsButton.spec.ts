import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { focusManager } from "@tanstack/vue-query";
import { afterEach, expect, test, vi } from "vitest";
import { defineComponent, h } from "vue";
import type { ChangeProposalItem, ChangeProposalPage } from "@wp/api-types";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import { PROPOSALS_POLL_INTERVAL_MS } from "./api";
import ProposalsButton from "./ProposalsButton.vue";
import proposalsEn from "./locales/en-US";
import proposalsZh from "./locales/zh-CN";

const PROJECT_ID = "p1";

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  focusManager.setFocused(true);
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-drawer, .el-popper")
    .forEach((node) => node.remove());
});

test("badge shows the PENDING proposal total", async () => {
  const { wrapper } = await renderButton({
    pendingTotal: 3,
  });
  await flushPromises();

  expect(badgeText(wrapper)).toBe("3");
  expect(findActionButton(wrapper)?.attributes("aria-label")).toContain("3");
  wrapper.unmount();
});

test("polls PENDING proposals every 30 seconds", async () => {
  vi.useFakeTimers();
  let listCalls = 0;
  const { wrapper } = await renderButton({
    pendingTotal: 1,
    onList: () => {
      listCalls += 1;
    },
  });
  await flushPromises();
  await vi.advanceTimersByTimeAsync(0);
  await flushPromises();

  expect(PROPOSALS_POLL_INTERVAL_MS).toBe(30_000);
  expect(listCalls).toBe(1);

  await vi.advanceTimersByTimeAsync(PROPOSALS_POLL_INTERVAL_MS - 1);
  await flushPromises();
  expect(listCalls).toBe(1);

  await vi.advanceTimersByTimeAsync(1);
  await flushPromises();
  expect(listCalls).toBe(2);
  wrapper.unmount();
});

test("refetches immediately when the window is focused", async () => {
  vi.useFakeTimers();
  let listCalls = 0;
  const { wrapper } = await renderButton({
    pendingTotal: 2,
    onList: () => {
      listCalls += 1;
    },
  });
  await flushPromises();
  await vi.advanceTimersByTimeAsync(0);
  await flushPromises();
  expect(listCalls).toBe(1);

  focusManager.setFocused(false);
  await flushPromises();
  focusManager.setFocused(true);
  await flushPromises();
  expect(listCalls).toBe(2);
  wrapper.unmount();
});

test("stops polling after leaving the project page", async () => {
  vi.useFakeTimers();
  let listCalls = 0;
  const { wrapper } = await renderButton({
    pendingTotal: 1,
    onList: () => {
      listCalls += 1;
    },
  });
  await flushPromises();
  await vi.advanceTimersByTimeAsync(0);
  await flushPromises();
  expect(listCalls).toBe(1);

  wrapper.unmount();
  await vi.advanceTimersByTimeAsync(PROPOSALS_POLL_INTERVAL_MS * 2);
  await flushPromises();
  expect(listCalls).toBe(1);
});

async function renderButton(options: {
  pendingTotal: number;
  onList?: () => void;
}) {
  const Host = defineComponent({
    name: "ProposalsButtonHost",
    setup() {
      return () => h(ProposalsButton, { projectId: PROJECT_ID });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: `/projects/${PROJECT_ID}/class`,
    handlers: {
      "GET /api/projects/{projectId}/proposals": (req) => {
        options.onList?.();
        expect(req.query.get("state")).toBe("PENDING");
        return {
          json: proposalPage({
            total: options.pendingTotal,
            proposals:
              options.pendingTotal === 0
                ? []
                : [proposalItem({ state: "PENDING" })],
          }),
        };
      },
      "GET /api/projects/{id}/revisions": () => ({
        json: {
          page: 0,
          size: 1,
          total: 1,
          revisions: [
            {
              revNo: 7,
              userId: "alice",
              ts: "2026-03-01T10:00:00Z",
              description: "head",
              changeCount: 1,
            },
          ],
        },
      }),
    },
  });
  mergeLocales(rendered.wrapper);
  await flushPromises();
  return rendered;
}

function mergeLocales(wrapper: VueWrapper): void {
  const i18n = resolveI18n(wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", proposalsZh);
  i18n.global.mergeLocaleMessage("en-US", proposalsEn);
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

function findActionButton(wrapper: VueWrapper) {
  return wrapper
    .findAll("button")
    .find((button) => button.text().includes("待批准提议"));
}

function badgeText(wrapper: VueWrapper): string {
  const badge = wrapper.find(".el-badge__content");
  expect(badge.exists()).toBe(true);
  return badge.text().trim();
}

function proposalPage(
  overrides: Partial<ChangeProposalPage> = {},
): ChangeProposalPage {
  return {
    page: 0,
    size: 20,
    total: 0,
    proposals: [],
    ...overrides,
  };
}

function proposalItem(
  overrides: Partial<ChangeProposalItem> = {},
): ChangeProposalItem {
  return {
    proposalId: "11111111-1111-1111-1111-111111111111",
    proposerId: "alice",
    tool: "propose_create_entities",
    summary: "Create class 「Pizza」",
    state: "PENDING",
    keyRevoked: false,
    baseRevision: 3,
    createdAt: "2026-03-01T10:00:00Z",
    expiresAt: "2026-03-02T10:00:00Z",
    ...overrides,
  };
}
