import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { afterEach, expect, test } from "vitest";
import { defineComponent, h, ref } from "vue";
import type { ChangeProposalItem, ChangeProposalPage } from "@wp/api-types";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import ProposalsDrawer from "./ProposalsDrawer.vue";
import proposalsEn from "./locales/en-US";
import proposalsZh from "./locales/zh-CN";

const PROJECT_ID = "p1";
const XSS_SUMMARY = "<img src=x onerror=alert(1)>";

afterEach(() => {
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-drawer, .el-popper")
    .forEach((node) => node.remove());
});

test("renders a summary with HTML as text and does not create an img element", async () => {
  const { wrapper } = await renderDrawer({
    proposals: [
      proposalItem({
        summary: XSS_SUMMARY,
      }),
    ],
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain(XSS_SUMMARY);
  expect(wrapper.find("img").exists()).toBe(false);
  expect(document.body.querySelector("img[src='x']")).toBeNull();
  wrapper.unmount();
});

test("marks a proposal whose API key was revoked", async () => {
  const { wrapper } = await renderDrawer({
    proposals: [
      proposalItem({
        keyRevoked: true,
        apiKeyName: undefined,
      }),
    ],
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("Key 已撤销");
  wrapper.unmount();
});

test("shows the key name when the API returns it", async () => {
  const { wrapper } = await renderDrawer({
    proposals: [
      proposalItem({
        apiKeyName: "agent-write",
        keyRevoked: false,
      }),
    ],
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("agent-write");
  expect(pageText(wrapper)).not.toContain("Key 已撤销");
  wrapper.unmount();
});

test("shows the base revision and the current project revision", async () => {
  const { wrapper } = await renderDrawer({
    proposals: [proposalItem({ baseRevision: 3 })],
    currentRevision: 7,
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("提议基于修订 3，当前修订 7");
  wrapper.unmount();
});

test("defaults to PENDING and can switch to another state", async () => {
  const { wrapper, requests } = await renderDrawer({
    byState: {
      PENDING: [proposalItem({ summary: "pending-one" })],
      APPLIED: [
        proposalItem({
          proposalId: "22222222-2222-2222-2222-222222222222",
          state: "APPLIED",
          summary: "applied-one",
        }),
      ],
    },
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("pending-one");
  expect(pageText(wrapper)).not.toContain("applied-one");
  const pendingList = requests.filter(
    (entry) =>
      entry.method === "GET" &&
      entry.path === `/api/projects/${PROJECT_ID}/proposals`,
  );
  expect(pendingList[0]?.query.get("state")).toBe("PENDING");

  await clickState(wrapper, "APPLIED");
  await flushPromises();

  expect(pageText(wrapper)).toContain("applied-one");
  expect(pageText(wrapper)).not.toContain("pending-one");
  const appliedList = requests.filter(
    (entry) =>
      entry.method === "GET" &&
      entry.path === `/api/projects/${PROJECT_ID}/proposals` &&
      entry.query.get("state") === "APPLIED",
  );
  expect(appliedList.length).toBeGreaterThan(0);
  wrapper.unmount();
});

test("clicking a list item opens the proposal detail", async () => {
  const item = proposalItem({ summary: "open-me" });
  const { wrapper } = await renderDrawer({
    proposals: [item],
  });
  await flushPromises();

  await wrapper
    .get(`[data-testid="proposal-open-${item.proposalId}"]`)
    .trigger("click");
  await flushPromises();

  expect(pageText(wrapper)).toContain("代理提供的说明（未经核实）");
  expect(pageText(wrapper)).toContain("open-me");
  wrapper.unmount();
});

test("shows an empty-list hint when there are no proposals", async () => {
  const { wrapper } = await renderDrawer({
    proposals: [],
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("没有符合条件的提议");
  wrapper.unmount();
});

async function renderDrawer(options: {
  proposals?: ChangeProposalItem[];
  byState?: Partial<Record<ChangeProposalItem["state"], ChangeProposalItem[]>>;
  currentRevision?: number;
}) {
  const Host = defineComponent({
    name: "ProposalsDrawerHost",
    setup() {
      const open = ref(true);
      return () =>
        h(ProposalsDrawer, {
          projectId: PROJECT_ID,
          modelValue: open.value,
          "onUpdate:modelValue": (value: boolean) => {
            open.value = value;
          },
        });
    },
  });
  const rendered = await renderWithProviders(Host, {
    route: `/projects/${PROJECT_ID}/class`,
    handlers: {
      "GET /api/projects/{projectId}/proposals": (req) => {
        const state = req.query.get("state") ?? "PENDING";
        const items =
          options.byState?.[state as ChangeProposalItem["state"]] ??
          options.proposals ??
          [];
        return { json: proposalPage({ total: items.length, proposals: items }) };
      },
      "GET /api/projects/{projectId}/proposals/{proposalId}": (req) => ({
        json: {
          ...proposalItem({
            proposalId: req.params.proposalId,
            summary:
              options.proposals?.[0]?.summary ?? "Create class 「Pizza」",
          }),
          arguments: { names: ["Pizza"] },
          description: "agent note",
        },
      }),
      "GET /api/auth/me": () => ({
        json: {
          userId: "bob",
          displayName: "bob",
          email: "bob@example.com",
          appRoles: [],
        },
      }),
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: PROJECT_ID,
          role: "CAN_EDIT",
          systemAdmin: false,
          actions: ["VIEW_PROJECT", "EDIT_ONTOLOGY"],
        },
      }),
      "GET /api/projects/{id}/revisions": () => ({
        json: {
          page: 0,
          size: 1,
          total: options.currentRevision === 0 ? 0 : 1,
          revisions:
            options.currentRevision === 0
              ? []
              : [
                  {
                    revNo: options.currentRevision ?? 7,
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

function pageText(wrapper: VueWrapper): string {
  return `${wrapper.text()}\n${document.body.textContent ?? ""}`;
}

async function clickState(
  wrapper: VueWrapper,
  state: ChangeProposalItem["state"],
): Promise<void> {
  const radio = wrapper.get(`[data-testid="proposals-state-${state}"]`);
  await radio.trigger("click");
  const input = radio.find("input");
  if (input.exists()) {
    input.element.dispatchEvent(new Event("change", { bubbles: true }));
  }
  await flushPromises();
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
