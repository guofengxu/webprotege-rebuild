import type { CheckManchesterFrameRequest } from "@wp/api-types";
import { flushPromises } from "@vue/test-utils";
import { defineComponent, h, ref } from "vue";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import {
  EDITED_TEXT,
  FRESH_ENTITY,
  INITIAL_TEXT,
  IRI,
  PROJECT_ID,
  syntaxError,
} from "./fixtures";
import {
  MANCHESTER_CHECK_DEBOUNCE_MS,
  useManchesterCheck,
  type UseManchesterCheckResult,
} from "./useManchesterCheck";

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
  localStorage.removeItem("wp.locale");
});

test("does not check when the draft still matches the server text", async () => {
  const { api, wrapper, requests } = await mountCheck();

  api.draft.value = INITIAL_TEXT;
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS);
  await flushPromises();

  expect(checkRequests(requests)).toHaveLength(0);
  wrapper.unmount();
});

test("checks 500 ms after typing stops and sends the current draft and fresh entities", async () => {
  const { api, wrapper, requests } = await mountCheck();

  api.draft.value = "C";
  await flushPromises();
  await vi.advanceTimersByTimeAsync(200);
  api.draft.value = EDITED_TEXT;
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS - 1);
  await flushPromises();
  expect(checkRequests(requests)).toHaveLength(0);

  await vi.advanceTimersByTimeAsync(1);
  await flushPromises();

  const sent = checkRequests(requests);
  expect(sent).toHaveLength(1);
  expect(sent[0]?.body).toEqual({
    to: EDITED_TEXT,
    freshEntities: [{ ...FRESH_ENTITY }],
  } satisfies CheckManchesterFrameRequest);
  expect(api.result.value).toEqual({ result: "CHANGED" });
  wrapper.unmount();
});

test("discards an earlier check that arrives after a newer one", async () => {
  let releaseFirst: ((value: { json: unknown }) => void) | undefined;
  let checkCount = 0;
  const { api, wrapper } = await mountCheck({
    "POST /api/projects/{id}/frames/manchester/check": () => {
      checkCount += 1;
      if (checkCount === 1) {
        return new Promise((resolve) => {
          releaseFirst = resolve;
        });
      }
      return { json: { result: "CHANGED" } };
    },
  });

  api.draft.value = "first";
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS);
  await flushPromises();

  api.draft.value = "second";
  await flushPromises();
  await vi.advanceTimersByTimeAsync(MANCHESTER_CHECK_DEBOUNCE_MS);
  await flushPromises();

  expect(api.result.value).toEqual({ result: "CHANGED" });
  expect(releaseFirst).toBeDefined();
  releaseFirst?.({
    json: { result: "ERROR", error: syntaxError() },
  });
  await flushPromises();
  expect(api.result.value).toEqual({ result: "CHANGED" });
  wrapper.unmount();
});

type CheckApi = UseManchesterCheckResult & {
  draft: ReturnType<typeof ref<string>>;
};

async function mountCheck(
  handlers: Parameters<typeof renderWithProviders>[1] extends infer Options
    ? Options extends { handlers?: infer Handlers }
      ? Handlers
      : never
    : never = {},
) {
  let api!: CheckApi;
  const Host = defineComponent({
    name: "ManchesterCheckHost",
    setup() {
      const draft = ref(INITIAL_TEXT);
      const freshEntities = ref([{ ...FRESH_ENTITY }]);
      const check = useManchesterCheck({
        projectId: PROJECT_ID,
        entityType: "CLASS",
        iri: IRI,
        draft,
        serverText: INITIAL_TEXT,
        freshEntities,
        enabled: true,
      });
      api = { ...check, draft };
      return () =>
        h("div", {
          "data-result": check.result.value?.result ?? "",
        });
    },
  });
  const rendered = await renderWithProviders(Host, {
    handlers: {
      "POST /api/projects/{id}/frames/manchester/check": () => ({
        json: { result: "CHANGED" },
      }),
      ...handlers,
    },
  });
  return { ...rendered, api };
}

function checkRequests(
  requests: { method: string; path: string; body: unknown }[],
): { method: string; path: string; body: unknown }[] {
  return requests.filter(
    (entry) =>
      entry.method === "POST" &&
      entry.path === "/api/projects/p1/frames/manchester/check",
  );
}
