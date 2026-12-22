import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { ElMessageBox } from "element-plus";
import { afterEach, expect, test, vi } from "vitest";
import { defineComponent, h } from "vue";
import type { ChangeProposalDetail } from "@wp/api-types";
import { queryKeys } from "@/shared/api/queryKeys";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import type { MockHandler } from "@/shared/testing/mockFetch";
import ProposalDetail from "./ProposalDetail.vue";
import proposalsEn from "./locales/en-US";
import proposalsZh from "./locales/zh-CN";

const PROJECT_ID = "p1";
const PROPOSAL_ID = "11111111-1111-1111-1111-111111111111";
const XSS_HTML = "<img src=x onerror=alert(1)>";
const XSS_NAME = "<script>alert(1)</script>";

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
] as const;

const EDIT_ACTIONS = [...VIEW_ACTIONS, "EDIT_ONTOLOGY"] as const;

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-drawer, .el-popper, .el-message-box")
    .forEach((node) => node.remove());
});

test("agent description is collapsed by default and titled as unverified", async () => {
  const { wrapper } = await renderDetail({
    detail: proposalDetail({
      description: "agent said this is safe",
    }),
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("代理提供的说明（未经核实）");
  const header = wrapper.get(".el-collapse-item__header");
  expect(header.attributes("aria-expanded")).toBe("false");
  expect(wrapper.get(".el-collapse-item").classes()).not.toContain("is-active");
  wrapper.unmount();
});

test("renders HTML in the description and arguments as text", async () => {
  const { wrapper } = await renderDetail({
    detail: proposalDetail({
      description: XSS_HTML,
      arguments: {
        names: [XSS_NAME],
      } as ChangeProposalDetail["arguments"],
    }),
  });
  await flushPromises();

  await wrapper.get(".el-collapse-item__header").trigger("click");
  await flushPromises();

  expect(pageText(wrapper)).toContain(XSS_HTML);
  expect(pageText(wrapper)).toContain(XSS_NAME);
  expect(wrapper.find("img").exists()).toBe(false);
  expect(document.body.querySelector("img[src='x']")).toBeNull();
  expect(document.body.querySelector("script")).toBeNull();
  wrapper.unmount();
});

test("approve request sends the displayed current revision as expectedHead", async () => {
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  const { wrapper, requests } = await renderDetail({
    currentRevision: 7,
    currentUserId: "bob",
  });
  await flushPromises();

  await clickNamedButton(wrapper, "批准");
  await flushPromises();

  const approve = requests.find(
    (entry) =>
      entry.method === "POST" &&
      entry.path ===
        `/api/projects/${PROJECT_ID}/proposals/${PROPOSAL_ID}/approve`,
  );
  expect(approve?.body).toEqual({ expectedHead: 7 });
  expect(ElMessageBox.confirm).toHaveBeenCalled();
  wrapper.unmount();
});

test("each action error code shows its copy", async () => {
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  const cases: readonly {
    code: string;
    status: number;
    copy: string;
    action: "approve" | "resolve";
    state?: ChangeProposalDetail["state"];
  }[] = [
    {
      code: "PERMISSION_DENIED",
      status: 403,
      copy: "没有执行此操作的权限",
      action: "approve",
    },
    {
      code: "FRAME_CHANGED",
      status: 409,
      copy: "该实体已被其他人修改",
      action: "approve",
    },
    {
      code: "PROPOSAL_NOT_PENDING",
      status: 409,
      copy: "该提议已不是待批准状态",
      action: "approve",
    },
    {
      code: "PROPOSAL_EXPIRED",
      status: 409,
      copy: "该提议已过期",
      action: "approve",
    },
    {
      code: "PROPOSAL_KEY_REVOKED",
      status: 409,
      copy: "提出该提议的 API Key 已撤销",
      action: "approve",
    },
    {
      code: "PROPOSAL_NOT_UNKNOWN",
      status: 409,
      copy: "该提议不是待核对状态",
      action: "resolve",
      state: "UNKNOWN",
    },
  ];

  for (const entry of cases) {
    const { wrapper } = await renderDetail({
      currentUserId: "bob",
      detail: proposalDetail({
        state: entry.state ?? "PENDING",
      }),
      actionProblem: {
        status: entry.status,
        code: entry.code,
        title: entry.code,
      },
    });
    await flushPromises();

    if (entry.action === "approve") {
      await clickNamedButton(wrapper, "批准");
    } else {
      await clickNamedButton(wrapper, "核对");
      await flushPromises();
      const abandoned = document.body.querySelector(
        '[data-testid="proposal-resolve-abandoned"]',
      );
      expect(abandoned, "abandoned radio").not.toBeNull();
      (abandoned as HTMLElement).click();
      await flushPromises();
      const confirm = document.body.querySelector(
        '[data-testid="proposal-resolve-confirm"]',
      );
      expect(confirm, "resolve confirm").not.toBeNull();
      (confirm as HTMLElement).click();
    }
    await flushPromises();

    expect(pageText(wrapper), entry.code).toContain(entry.copy);
    wrapper.unmount();
  }
});

test("PROPOSAL_VIEW_STALE shows copy and refetches the detail and current revision", async () => {
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  let detailGets = 0;
  let revisionGets = 0;
  const { wrapper } = await renderDetail({
    currentUserId: "bob",
    actionProblem: {
      status: 409,
      code: "PROPOSAL_VIEW_STALE",
      title: "Conflict",
    },
    onGetDetail: () => {
      detailGets += 1;
    },
    onGetRevisions: () => {
      revisionGets += 1;
    },
  });
  await flushPromises();
  expect(detailGets).toBe(1);
  expect(revisionGets).toBe(1);

  await clickNamedButton(wrapper, "批准");
  await flushPromises();

  expect(pageText(wrapper)).toContain("项目已更新，请重新查看后再批准");
  expect(detailGets).toBe(2);
  expect(revisionGets).toBe(2);
  wrapper.unmount();
});

test("the proposer sees withdraw instead of reject", async () => {
  const { wrapper } = await renderDetail({
    currentUserId: "alice",
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("撤回");
  expect(pageText(wrapper)).not.toContain("拒绝");
  wrapper.unmount();
});

test("UNKNOWN shows resolve and not approve", async () => {
  const { wrapper } = await renderDetail({
    currentUserId: "bob",
    detail: proposalDetail({ state: "UNKNOWN" }),
  });
  await flushPromises();

  expect(pageText(wrapper)).toContain("核对");
  expect(findNamedButton(wrapper, "批准")).toBeUndefined();
  wrapper.unmount();
});

test("does not show approve when the API key was revoked", async () => {
  const { wrapper } = await renderDetail({
    currentUserId: "bob",
    detail: proposalDetail({ keyRevoked: true }),
  });
  await flushPromises();

  expect(findNamedButton(wrapper, "批准")).toBeUndefined();
  wrapper.unmount();
});

test("successful approve invalidates proposals, hierarchy, and revisions", async () => {
  vi.spyOn(ElMessageBox, "confirm").mockResolvedValue("confirm" as never);
  const { wrapper, queryClient } = await renderDetail({
    currentUserId: "bob",
  });
  await flushPromises();

  queryClient.setQueryData(queryKeys.proposalsAll(PROJECT_ID), { total: 1 });
  queryClient.setQueryData(queryKeys.hierarchyRoots(PROJECT_ID, "class"), []);
  queryClient.setQueryData(queryKeys.revisionsAll(PROJECT_ID), { total: 1 });

  await clickNamedButton(wrapper, "批准");
  await flushPromises();

  expect(
    queryClient.getQueryState(queryKeys.proposalsAll(PROJECT_ID))
      ?.isInvalidated,
  ).toBe(true);
  expect(
    queryClient.getQueryState(queryKeys.hierarchyRoots(PROJECT_ID, "class"))
      ?.isInvalidated,
  ).toBe(true);
  expect(
    queryClient.getQueryState(queryKeys.revisionsAll(PROJECT_ID))
      ?.isInvalidated,
  ).toBe(true);
  wrapper.unmount();
});

async function renderDetail(options: {
  detail?: ChangeProposalDetail;
  currentRevision?: number;
  currentUserId?: string;
  actions?: readonly string[];
  actionProblem?: { status: number; code: string; title: string };
  onGetDetail?: () => void;
  onGetRevisions?: () => void;
}) {
  const Host = defineComponent({
    name: "ProposalDetailHost",
    setup() {
      return () =>
        h(ProposalDetail, {
          projectId: PROJECT_ID,
          proposalId: PROPOSAL_ID,
        });
    },
  });
  const detail = options.detail ?? proposalDetail();
  const handlers: Record<string, MockHandler> = {
    "GET /api/auth/me": () => ({
      json: {
        userId: options.currentUserId ?? "bob",
        displayName: options.currentUserId ?? "bob",
        email: "user@example.com",
        appRoles: [],
      },
    }),
    "GET /api/projects/{id}/permissions/me": () => ({
      json: {
        projectId: PROJECT_ID,
        role: (options.actions ?? EDIT_ACTIONS).includes("EDIT_ONTOLOGY")
          ? "CAN_EDIT"
          : "CAN_VIEW",
        systemAdmin: false,
        actions: [...(options.actions ?? EDIT_ACTIONS)],
      },
    }),
    "GET /api/projects/{projectId}/proposals/{proposalId}": () => {
      options.onGetDetail?.();
      return { json: detail };
    },
    "GET /api/projects/{id}/revisions": () => {
      options.onGetRevisions?.();
      return {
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
      };
    },
    "POST /api/projects/{projectId}/proposals/{proposalId}/approve": () =>
      problemOrOk(options.actionProblem, {
        json: {
          proposalId: PROPOSAL_ID,
          revision: 8,
          status: "APPLIED",
        },
      }),
    "POST /api/projects/{projectId}/proposals/{proposalId}/reject": () =>
      problemOrOk(options.actionProblem, { status: 204 }),
    "POST /api/projects/{projectId}/proposals/{proposalId}/withdraw": () =>
      problemOrOk(options.actionProblem, { status: 204 }),
    "POST /api/projects/{projectId}/proposals/{proposalId}/resolve": () =>
      problemOrOk(options.actionProblem, { status: 204 }),
  };
  const rendered = await renderWithProviders(Host, {
    route: `/projects/${PROJECT_ID}/class`,
    handlers,
  });
  mergeLocales(rendered.wrapper);
  await flushPromises();
  return rendered;
}

function problemOrOk(
  problem: { status: number; code: string; title: string } | undefined,
  ok: { status?: number; json?: unknown },
) {
  if (problem !== undefined) {
    return { status: problem.status, problem };
  }
  return ok;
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

function findNamedButton(wrapper: VueWrapper, label: string) {
  return wrapper
    .findAll("button")
    .find((button) => button.text().trim() === label);
}

async function clickNamedButton(
  wrapper: VueWrapper,
  label: string,
): Promise<void> {
  const inWrapper = findNamedButton(wrapper, label);
  if (inWrapper !== undefined) {
    await inWrapper.trigger("click");
    return;
  }
  const inBody = [...document.body.querySelectorAll("button")].find(
    (button) => button.textContent?.trim() === label,
  );
  expect(inBody, `button "${label}"`).toBeDefined();
  inBody!.click();
}

function proposalDetail(
  overrides: Partial<ChangeProposalDetail> = {},
): ChangeProposalDetail {
  return {
    proposalId: PROPOSAL_ID,
    proposerId: "alice",
    tool: "propose_create_entities",
    summary: "Create class 「Pizza」",
    state: "PENDING",
    keyRevoked: false,
    baseRevision: 3,
    createdAt: "2026-03-01T10:00:00Z",
    expiresAt: "2099-03-02T10:00:00Z",
    arguments: { names: ["Pizza"] } as ChangeProposalDetail["arguments"],
    description: "please create Pizza",
    ...overrides,
  };
}
