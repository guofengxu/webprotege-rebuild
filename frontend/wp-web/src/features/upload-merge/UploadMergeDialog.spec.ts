import { flushPromises, DOMWrapper, type VueWrapper } from "@vue/test-utils";
import { ElMessage } from "element-plus";
import { defineComponent, h, ref } from "vue";
import { afterEach, expect, test, vi } from "vitest";
import type { components } from "@wp/api-types";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import { previewUploadMerge } from "./api";
import UploadMergeDialog from "./UploadMergeDialog.vue";
import uploadMergeEn from "./locales/en-US";
import uploadMergeZh from "./locales/zh-CN";

vi.mock("./api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./api")>();
  return {
    ...actual,
    previewUploadMerge: vi.fn(),
  };
});

type UploadMergePreview = components["schemas"]["UploadMergePreview"];

const PROJECT_ID = "p1";
const FILE = new File(["ontology"], "update.owl", {
  type: "application/rdf+xml",
});

const VIEW_ACTIONS = [
  "VIEW_PROJECT",
  "VIEW_CHANGES",
  "DOWNLOAD_PROJECT",
] as const;

const BOTH_ACTIONS = [
  ...VIEW_ACTIONS,
  "UPLOAD_AND_MERGE",
  "UPLOAD_AND_MERGE_ADDITIONS",
] as const;

const PREVIEW: UploadMergePreview = {
  uploadId: "11111111-1111-4111-8111-111111111111",
  mode: "NEW_VERSION",
  baseRevision: 3,
  totalAdded: 4,
  totalRemoved: 2,
  unmatchedUploads: ["http://ex.org/extra"],
  ontologies: [
    {
      key: "o1",
      ontologyIri: "http://ex.org/ont",
      addedAxiomCount: 3,
      removedAxiomCount: 1,
      addedAnnotationCount: 1,
      removedAnnotationCount: 1,
      addedAxioms: ["Class: ExtraShelf"],
      removedAxioms: ["Class: Conveyor"],
    },
  ],
};

const EMPTY_PREVIEW: UploadMergePreview = {
  uploadId: "22222222-2222-4222-8222-222222222222",
  mode: "NEW_VERSION",
  baseRevision: 3,
  totalAdded: 0,
  totalRemoved: 0,
  unmatchedUploads: [],
  ontologies: [
    {
      key: "o1",
      ontologyIri: "http://ex.org/ont",
      addedAxiomCount: 0,
      removedAxiomCount: 0,
      addedAnnotationCount: 0,
      removedAnnotationCount: 0,
      addedAxioms: [],
      removedAxioms: [],
    },
  ],
};

const TRUNCATED_PREVIEW: UploadMergePreview = {
  ...PREVIEW,
  uploadId: "33333333-3333-4333-8333-333333333333",
  totalAdded: 250,
  ontologies: [
    {
      key: "o1",
      ontologyIri: "http://ex.org/ont",
      addedAxiomCount: 250,
      removedAxiomCount: 1,
      addedAnnotationCount: 0,
      removedAnnotationCount: 0,
      addedAxioms: Array.from({ length: 200 }, (_, index) => `Axiom:${index}`),
      removedAxioms: ["Class: Conveyor"],
    },
  ],
};

afterEach(() => {
  document.cookie =
    "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  vi.restoreAllMocks();
  localStorage.removeItem("wp.locale");
  document.body
    .querySelectorAll(".el-overlay, .el-dialog__wrapper, .el-popper, .el-message")
    .forEach((node) => node.remove());
});

test("both modes are offered and additions reveals the target ontology field", async () => {
  const { wrapper, open } = await renderDialog();
  await flushPromises();
  await reopen(open);

  expect(dialogText()).toContain("新版本差异合并");
  expect(dialogText()).toContain("只追加");
  expect(dialogText()).not.toContain("目标本体");

  await selectRadio("只追加");
  await flushPromises();

  expect(dialogText()).toContain("目标本体");
  expect(dialogText()).toContain("http://ex.org/ont");
  expect(dialogText()).toContain("12");
  wrapper.unmount();
});

test("additions-only permission hides new-version mode and selects the sole ontology", async () => {
  const { wrapper, open } = await renderDialog({
    permissions: [...VIEW_ACTIONS, "UPLOAD_AND_MERGE_ADDITIONS"],
    ontologies: [{ key: "o1", ontologyIri: null, axiomCount: 4 }],
  });
  await flushPromises();
  await reopen(open);

  expect(dialogText()).not.toContain("新版本差异合并");
  expect(dialogText()).toContain("只追加");
  expect(dialogText()).toContain("o1");
  expect(dialogText()).toContain("4");
  wrapper.unmount();
});

test("new-version-only permission hides additions", async () => {
  const { wrapper, open } = await renderDialog({
    permissions: [...VIEW_ACTIONS, "UPLOAD_AND_MERGE"],
  });
  await flushPromises();
  await reopen(open);

  expect(dialogText()).toContain("新版本差异合并");
  expect(dialogText()).not.toContain("只追加");
  wrapper.unmount();
});

test("preview renders counts, unmatched ontologies, and monospace axiom text", async () => {
  vi.mocked(previewUploadMerge).mockResolvedValue(PREVIEW);
  const { wrapper, open } = await renderDialog();
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();

  expect(previewUploadMerge).toHaveBeenCalledWith(
    expect.objectContaining({
      projectId: PROJECT_ID,
      file: FILE,
      mode: "NEW_VERSION",
    }),
    expect.any(Function),
    expect.any(AbortSignal),
  );
  expect(dialogText()).toContain("新增公理 3");
  expect(dialogText()).toContain("删除公理 1");
  expect(dialogText()).toContain("新增注解 1");
  expect(dialogText()).toContain("删除注解 1");
  expect(dialogText()).toContain("http://ex.org/extra");
  const axioms = Array.from(
    document.body.querySelectorAll("pre.upload-merge-axioms"),
  )
    .map((node) => node.textContent ?? "")
    .join("\n");
  expect(axioms).toContain("Class: ExtraShelf");
  expect(axioms).toContain("Class: Conveyor");
  wrapper.unmount();
});

test("empty preview explains there is nothing to merge and only offers close", async () => {
  vi.mocked(previewUploadMerge).mockResolvedValue(EMPTY_PREVIEW);
  const { wrapper, open } = await renderDialog();
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();

  expect(dialogText()).toContain("没有需要合并的内容");
  expect(document.body.querySelector('[data-testid="upload-merge-apply"]')).toBeNull();
  expect(document.body.querySelector('[data-testid="upload-merge-close"]')).not.toBeNull();
  wrapper.unmount();
});

test("more than 200 axioms notes that only the first 200 are shown", async () => {
  vi.mocked(previewUploadMerge).mockResolvedValue(TRUNCATED_PREVIEW);
  const { wrapper, open } = await renderDialog();
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();

  expect(dialogText()).toContain("只显示前 200 条");
  wrapper.unmount();
});

test("PROJECT_CHANGED_SINCE_PREVIEW offers re-preview of the same file", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  vi.mocked(previewUploadMerge).mockResolvedValue(PREVIEW);
  const { wrapper, open, requests } = await renderDialog({
    handlers: {
      "POST /api/projects/{id}/merge-uploads/{uploadId}/apply": () => ({
        status: 409,
        problem: {
          status: 409,
          code: "PROJECT_CHANGED_SINCE_PREVIEW",
          title: "Conflict",
        },
      }),
    },
  });
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();
  await setDescription("merge v2");
  await clickTestId("upload-merge-apply");
  await flushPromises();

  expect(dialogText()).toContain("预览之后项目有了新的修改");
  vi.mocked(previewUploadMerge).mockClear();
  vi.mocked(previewUploadMerge).mockResolvedValue({
    ...PREVIEW,
    uploadId: "44444444-4444-4444-8444-444444444444",
    baseRevision: 4,
  });
  await clickTestId("upload-merge-repreview");
  await flushPromises();

  expect(previewUploadMerge).toHaveBeenCalledWith(
    expect.objectContaining({ file: FILE, projectId: PROJECT_ID }),
    expect.any(Function),
    expect.any(AbortSignal),
  );
  expect(
    requests.find(
      (request) =>
        request.method === "DELETE" &&
        request.path ===
          `/api/projects/${PROJECT_ID}/merge-uploads/${PREVIEW.uploadId}`,
    ),
  ).toBeDefined();
  wrapper.unmount();
});

test("closing after preview discards the upload and ignores discard failure", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  vi.mocked(previewUploadMerge).mockResolvedValue(PREVIEW);
  const { wrapper, open, requests } = await renderDialog({
    handlers: {
      "DELETE /api/projects/{id}/merge-uploads/{uploadId}": () => ({
        status: 500,
        problem: {
          status: 500,
          code: "INTERNAL_ERROR",
        },
      }),
    },
  });
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();
  open.value = false;
  await flushPromises();

  const discarded = requests.find(
    (request) =>
      request.method === "DELETE" &&
      request.path ===
        `/api/projects/${PROJECT_ID}/merge-uploads/${PREVIEW.uploadId}`,
  );
  expect(discarded).toBeDefined();
  expect(dialogText()).not.toContain("INTERNAL_ERROR");
  wrapper.unmount();
});

test("successful apply closes the dialog and reports the new revision", async () => {
  document.cookie = "XSRF-TOKEN=csrf-token";
  vi.mocked(previewUploadMerge).mockResolvedValue(PREVIEW);
  const success = vi
    .spyOn(ElMessage, "success")
    .mockImplementation(() => ({}) as never);
  const { wrapper, open, requests } = await renderDialog({
    handlers: {
      "POST /api/projects/{id}/merge-uploads/{uploadId}/apply": () => ({
        json: { revision: 8 },
      }),
    },
  });
  await flushPromises();
  await reopen(open);

  await chooseFile(FILE);
  await clickTestId("upload-merge-preview");
  await flushPromises();
  await setDescription("merged warehouse");
  await clickTestId("upload-merge-apply");
  await flushPromises();

  const applied = requests.find(
    (request) =>
      request.method === "POST" &&
      request.path ===
        `/api/projects/${PROJECT_ID}/merge-uploads/${PREVIEW.uploadId}/apply`,
  );
  expect(applied?.headers.get("X-XSRF-TOKEN")).toBe("csrf-token");
  expect(applied?.body).toEqual({
    baseRevision: 3,
    description: "merged warehouse",
  });
  expect(open.value).toBe(false);
  expect(success).toHaveBeenCalledWith(expect.stringContaining("8"));
  wrapper.unmount();
});

type DialogOptions = {
  permissions?: readonly string[];
  ontologies?: readonly {
    key: string;
    ontologyIri?: string | null;
    axiomCount?: number;
  }[];
  handlers?: NonNullable<
    Parameters<typeof renderWithProviders>[1]
  >["handlers"];
};

async function renderDialog(options: DialogOptions = {}) {
  const open = ref(true);
  const Host = defineComponent({
    name: "UploadMergeDialogHost",
    setup() {
      return () =>
        h(UploadMergeDialog, {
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
      "GET /api/projects/{id}/permissions/me": () => ({
        json: {
          projectId: PROJECT_ID,
          role: "CAN_MANAGE",
          systemAdmin: false,
          actions: [...(options.permissions ?? BOTH_ACTIONS)],
        },
      }),
      "GET /api/projects/{id}/ontologies": () => ({
        json: options.ontologies ?? [
          {
            key: "o1",
            ontologyIri: "http://ex.org/ont",
            axiomCount: 12,
          },
        ],
      }),
      "DELETE /api/projects/{id}/merge-uploads/{uploadId}": () => ({
        status: 204,
      }),
      ...(options.handlers ?? {}),
    },
  });
  mergeLocales(rendered.wrapper);
  await flushPromises();
  return { ...rendered, open };
}

async function reopen(open: { value: boolean }): Promise<void> {
  open.value = false;
  await flushPromises();
  open.value = true;
  await flushPromises();
}

async function chooseFile(file: File): Promise<void> {
  const upload = document.body.querySelector("input[type='file']");
  expect(upload).not.toBeNull();
  const input = upload as HTMLInputElement;
  Object.defineProperty(input, "files", {
    configurable: true,
    value: [file],
  });
  await new DOMWrapper(input).trigger("change");
  await flushPromises();
}

async function selectRadio(label: string): Promise<void> {
  const radio = Array.from(
    document.body.querySelectorAll<HTMLElement>(".el-radio"),
  ).find((item) => item.textContent?.includes(label));
  expect(radio).toBeDefined();
  await new DOMWrapper(radio!).trigger("click");
  await flushPromises();
}

async function setDescription(value: string): Promise<void> {
  const input = document.body.querySelector<HTMLTextAreaElement>(
    'textarea[name="description"]',
  );
  expect(input).not.toBeNull();
  await new DOMWrapper(input!).setValue(value);
}

async function clickTestId(testId: string): Promise<void> {
  const button = document.body.querySelector<HTMLButtonElement>(
    `[data-testid="${testId}"]`,
  );
  expect(button).not.toBeNull();
  await new DOMWrapper(button!).trigger("click");
}

function dialogText(): string {
  return document.body.textContent ?? "";
}

function mergeLocales(wrapper: VueWrapper): void {
  const i18n = resolveI18n(wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", uploadMergeZh);
  i18n.global.mergeLocaleMessage("en-US", uploadMergeEn);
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
