import { expect, type Page, test } from "@playwright/test";
import {
  AccountPage,
  ClassFrameEditor,
  forceZhLocale,
  LoginPage,
  PALLET_IRI,
  ProjectListPage,
  WAREHOUSE_TTL,
  WorkspacePage,
} from "../m4/pages";
import { McpClient } from "./mcpClient";

const ADMIN_USER = "m4admin";
const ADMIN_PASSWORD = process.env.WP_M4_ADMIN_PASSWORD ?? "";
const PROJECT_NAME = "MCP Write";
const CREATE_NAME = "MCP新建类";
const REVOKED_CREATE_NAME = "MCP撤销后类";
const COMMENT_TEXT = "mcp-note";
const OWL_THING = "http://www.w3.org/2002/07/owl#Thing";
const PALLET_FRAME_TYPE = "class";
const BIN_IRI = "http://example.org/wp-test/warehouse#Bin";
const PALLET_NAMES = ["托盘", "Pallet"];
const BIN_NAMES = ["料箱", "Bin"];
const MCP_MARK = " [MCP proposal ";
const API_KEY_HEADER = "X-API-Key";

type ProposedChange = {
  proposalId: string;
  status: string;
  summary: string;
};

type OwnKeyProposal = {
  proposalId: string;
  state: string;
};

type ClassFrame = {
  annotations?: Array<{
    property?: Record<string, unknown>;
    value?: Record<string, unknown>;
  }>;
  parents?: unknown[];
  propertyValues?: unknown[];
  otherAxioms?: unknown[];
  subject?: Record<string, unknown>;
};

test.describe.configure({ mode: "serial" });

test("MCP write proposals: approve, withdraw, rest scope, revoked key", async ({
  page,
  baseURL,
}) => {
  expect(ADMIN_PASSWORD.length).toBeGreaterThan(0);
  expect(baseURL).toBeTruthy();
  await forceZhLocale(page);

  const login = new LoginPage(page);
  const projects = new ProjectListPage(page);
  const account = new AccountPage(page);
  const workspace = new WorkspacePage(page);
  const frame = new ClassFrameEditor(page);

  await login.login(ADMIN_USER, ADMIN_PASSWORD);
  const projectId = await projects.uploadOntology(WAREHOUSE_TTL, PROJECT_NAME);

  const apiKey = await createProposeApiKey(page, account, "mcp-propose");
  const mcp = new McpClient(baseURL!, apiKey);

  const palletFrame = await mcp.callTool<ClassFrame>("get_entity_frame", {
    projectId,
    entityType: PALLET_FRAME_TYPE,
    iri: PALLET_IRI,
  });
  const updatedFrame = withComment(palletFrame.result);

  const created = await mcp.callTool<ProposedChange>("propose_create_entities", {
    projectId,
    entityType: "CLASS",
    names: [CREATE_NAME],
    parents: [OWL_THING],
  });
  const updated = await mcp.callTool<ProposedChange>(
    "propose_update_entity_frame",
    {
      projectId,
      entityType: PALLET_FRAME_TYPE,
      from: palletFrame.result,
      to: updatedFrame,
    },
  );
  const deleted = await mcp.callTool<ProposedChange>("propose_delete_entities", {
    projectId,
    iris: [BIN_IRI],
  });
  expect(created.result.status).toBe("PENDING");
  expect(updated.result.status).toBe("PENDING");
  expect(deleted.result.status).toBe("PENDING");
  const createId = created.result.proposalId;
  const updateId = updated.result.proposalId;
  const deleteId = deleted.result.proposalId;

  await workspace.openClassHierarchy(projectId);
  await expect(page.locator(".proposals-button .el-badge__content")).toHaveText(
    "3",
    { timeout: 30_000 },
  );

  await page.getByRole("button", { name: /待批准提议/ }).click();
  await expect(page.getByTestId(`proposal-open-${createId}`)).toBeVisible();

  await openProposal(page, createId);
  await expect(page.getByTestId("proposal-withdraw")).toBeVisible();
  await expect(page.getByTestId("proposal-reject")).toHaveCount(0);
  await approveVisibleProposal(page);
  await page.getByTestId("proposals-back").click();

  await openProposal(page, updateId);
  await approveVisibleProposal(page);
  await page.getByTestId("proposals-back").click();

  await openProposal(page, deleteId);
  await page.getByTestId("proposal-withdraw").click();
  await expect(page.getByTestId("proposal-withdraw")).toHaveCount(0);
  await closeProposalsDrawer(page);

  await workspace.searchAndSelect(CREATE_NAME, CREATE_NAME);
  await expect(page.getByTestId("class-frame-editor")).toBeVisible({
    timeout: 30_000,
  });
  await searchAny(page, "Pallet", PALLET_NAMES);
  await frame.expectLabelVisible(COMMENT_TEXT);
  await searchAny(page, "Bin", BIN_NAMES);
  await expect(page.getByTestId("class-frame-editor")).toBeVisible({
    timeout: 30_000,
  });

  await workspace.openHistory();
  await expect(page.getByText(MCP_MARK)).toHaveCount(2, { timeout: 30_000 });
  const latestRows = page.locator(".el-table__body tr");
  await expect(latestRows.nth(0)).toContainText(MCP_MARK);
  await expect(latestRows.nth(0)).toContainText(ADMIN_USER);
  await expect(latestRows.nth(1)).toContainText(MCP_MARK);
  await expect(latestRows.nth(1)).toContainText(ADMIN_USER);

  const writeDenied = await apiKeyJson(
    baseURL!,
    apiKey,
    "POST",
    `/api/projects/${projectId}/entities`,
    { entityType: "CLASS", names: ["DirectWriteBlocked"] },
  );
  expect(writeDenied.status).toBe(403);
  expect(writeDenied.body.code).toBe("API_KEY_SCOPE");

  const approveDenied = await apiKeyJson(
    baseURL!,
    apiKey,
    "POST",
    `/api/projects/${projectId}/proposals/${createId}/approve`,
    { expectedHead: 0 },
  );
  expect(approveDenied.status).toBe(403);
  expect(approveDenied.body.code).toBe("API_KEY_NOT_ALLOWED");

  const createState = await mcp.callTool<OwnKeyProposal>("get_change_proposal", {
    projectId,
    proposalId: createId,
  });
  const updateState = await mcp.callTool<OwnKeyProposal>("get_change_proposal", {
    projectId,
    proposalId: updateId,
  });
  const deleteState = await mcp.callTool<OwnKeyProposal>("get_change_proposal", {
    projectId,
    proposalId: deleteId,
  });
  expect(createState.result.state).toBe("APPLIED");
  expect(updateState.result.state).toBe("APPLIED");
  expect(deleteState.result.state).toBe("REJECTED");

  const revokedProposal = await mcp.callTool<ProposedChange>(
    "propose_create_entities",
    {
      projectId,
      entityType: "CLASS",
      names: [REVOKED_CREATE_NAME],
      parents: [OWL_THING],
    },
  );
  const revokedId = revokedProposal.result.proposalId;
  await revokeNamedApiKey(page, account, "mcp-propose");

  await workspace.openClassHierarchy(projectId);
  await page.getByRole("button", { name: /待批准提议/ }).click();
  const revokedRow = page.getByTestId(`proposal-open-${revokedId}`);
  await expect(revokedRow).toBeVisible();
  await expect(revokedRow).toContainText("Key 已撤销");
  await openProposal(page, revokedId);
  await expect(page.getByTestId("proposal-approve")).toHaveCount(0);

  const head = await sessionHead(page, projectId);
  const revokedApprove = await sessionJson(
    page,
    "POST",
    `/api/projects/${projectId}/proposals/${revokedId}/approve`,
    { expectedHead: head },
  );
  expect(revokedApprove.status).toBe(409);
  expect(revokedApprove.body.code).toBe("PROPOSAL_KEY_REVOKED");

  await closeProposalsDrawer(page);
  await expectNoSearchHit(page, projectId, REVOKED_CREATE_NAME, REVOKED_CREATE_NAME);
});

async function createProposeApiKey(
  page: Page,
  account: AccountPage,
  name: string,
): Promise<string> {
  await account.openFromUserMenu();
  await page.getByRole("tab", { name: "API Key" }).click();
  await page.getByRole("button", { name: "新建" }).click();
  const create = page.getByRole("dialog", { name: "新建 API Key" });
  await expect(create).toBeVisible();
  await create.getByLabel("名称").fill(name);
  await create.locator(".api-keys-tab__scope-name", { hasText: "提议" }).click();
  await create.getByRole("button", { name: "创建" }).click();
  const issued = page.getByRole("dialog", { name: "API Key 已创建" });
  await expect(issued).toBeVisible();
  const value = await issued.getByLabel("API Key 已创建").inputValue();
  expect(value.length).toBeGreaterThan(0);
  await issued.getByRole("button", { name: "关闭", exact: true }).click();
  await expect(issued).toBeHidden();
  return value;
}

async function revokeNamedApiKey(
  page: Page,
  account: AccountPage,
  name: string,
): Promise<void> {
  await account.openFromUserMenu();
  await page.getByRole("tab", { name: "API Key" }).click();
  const row = page.locator("tr", { hasText: name });
  await row.getByRole("button", { name: /撤销/ }).click();
  const confirm = page.getByRole("dialog", { name: "撤销 API Key" });
  await expect(confirm).toBeVisible();
  await confirm.getByRole("button", { name: "撤销" }).click();
  await expect(confirm).toBeHidden();
  await expect(row).toHaveCount(0);
}

async function expectNoSearchHit(
  page: Page,
  projectId: string,
  query: string,
  resultName: string,
): Promise<void> {
  const search = page.getByRole("combobox", { name: "搜索实体" });
  const pending = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/projects/${projectId}/search`) &&
      response.request().method() === "GET",
  );
  await search.fill("");
  await search.fill(query);
  await pending;
  const pattern = new RegExp(
    `^${resultName.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}$`,
  );
  await expect(
    page.locator(".global-search__option").filter({
      has: page.locator(".global-search__name", { hasText: pattern }),
    }),
  ).toHaveCount(0);
}

async function searchAny(
  page: Page,
  query: string,
  names: readonly string[],
): Promise<void> {
  const search = page.getByRole("combobox", { name: "搜索实体" });
  await search.fill(query);
  const pattern = new RegExp(
    `^(${names.map((name) => name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|")})$`,
  );
  const option = page
    .locator(".global-search__option")
    .filter({
      has: page.locator(".global-search__name", { hasText: pattern }),
    })
    .first();
  await expect(option).toBeVisible({ timeout: 30_000 });
  await option.click();
  await expect(page.getByTestId("class-frame-editor")).toBeVisible({
    timeout: 30_000,
  });
}

async function openProposal(page: Page, proposalId: string): Promise<void> {
  await page.getByTestId(`proposal-open-${proposalId}`).click();
  await expect(page.getByTestId("proposals-back")).toBeVisible();
}

async function closeProposalsDrawer(page: Page): Promise<void> {
  await page.locator(".el-drawer__close-btn").click();
  await expect(page.getByTestId("proposals-back")).toHaveCount(0);
}

async function approveVisibleProposal(page: Page): Promise<void> {
  await page.getByTestId("proposal-approve").click();
  const dialog = page.getByRole("dialog", { name: "批准" });
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确定" }).click();
  await expect(dialog).toBeHidden({ timeout: 30_000 });
  await expect(page.getByText("已应用")).toBeVisible({ timeout: 30_000 });
}

function withComment(frame: ClassFrame): ClassFrame {
  const copy = structuredClone(frame);
  const annotations = copy.annotations ?? [];
  annotations.push({
    property: {
      iri: "http://www.w3.org/2000/01/rdf-schema#comment",
      entityType: "ANNOTATION_PROPERTY",
      displayName: "rdfs:comment",
      hasChildren: false,
      deprecated: false,
    },
    value: {
      type: "literal",
      lexical: COMMENT_TEXT,
      datatype: "http://www.w3.org/2001/XMLSchema#string",
    },
  });
  copy.annotations = annotations;
  return copy;
}

async function apiKeyJson(
  baseUrl: string,
  apiKey: string,
  method: "POST",
  path: string,
  body: unknown,
): Promise<{ status: number; body: { code?: string } }> {
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers: {
      Accept: "application/json",
      "Content-Type": "application/json",
      [API_KEY_HEADER]: apiKey,
    },
    body: JSON.stringify(body),
  });
  return {
    status: response.status,
    body: (await response.json()) as { code?: string },
  };
}

async function sessionHead(page: Page, projectId: string): Promise<number> {
  const response = await page.request.get(
    `/api/projects/${projectId}/revisions?page=0&size=1`,
  );
  expect(response.ok()).toBeTruthy();
  const pageBody = (await response.json()) as {
    revisions?: Array<{ revNo?: number }>;
  };
  return pageBody.revisions?.[0]?.revNo ?? 0;
}

async function sessionJson(
  page: Page,
  method: "POST",
  path: string,
  body: unknown,
): Promise<{ status: number; body: { code?: string } }> {
  const cookies = await page.context().cookies();
  const csrf = cookies.find((cookie) => cookie.name === "XSRF-TOKEN")?.value;
  expect(csrf, "XSRF-TOKEN cookie").toBeTruthy();
  const response = await page.request.fetch(path, {
    method,
    headers: {
      Accept: "application/json",
      "Content-Type": "application/json",
      "X-XSRF-TOKEN": decodeURIComponent(csrf!),
    },
    data: body,
  });
  return {
    status: response.status(),
    body: (await response.json()) as { code?: string },
  };
}
