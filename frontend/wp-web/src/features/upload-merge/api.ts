/**
 * Preview upload uses XMLHttpRequest so the dialog can show progress via
 * `xhr.upload.onprogress`, matching `uploadProject.ts`. Apply/discard use
 * the typed openapi-fetch client.
 */
import type { components, paths, ProblemDetail } from "@wp/api-types";
import { readCsrfToken } from "@/shared/api/csrf";
import { ApiError, unwrap } from "@/shared/api/problem";
import type { ApiClient } from "@/shared/api/client";

export type UploadMergeMode = NonNullable<
  components["schemas"]["UploadMergePreview"]["mode"]
>;
export type UploadMergePreview = components["schemas"]["UploadMergePreview"];
export type ApplyUploadMergeRequest =
  components["schemas"]["ApplyUploadMergeRequest"];
export type ApplyUploadMergeResult =
  components["schemas"]["ApplyUploadMergeResult"];

type PreviewQuery = NonNullable<
  paths["/api/projects/{id}/merge-uploads"]["post"]["parameters"]["query"]
>;

export type PreviewUploadMergeInput = {
  projectId: string;
  file: File;
  mode: UploadMergeMode;
  targetOntology?: string;
};

export class UploadAbortedError extends Error {
  constructor(message = "Upload aborted") {
    super(message);
    this.name = "UploadAbortedError";
  }
}

export class UploadNetworkError extends Error {
  constructor(message = "Upload network error") {
    super(message);
    this.name = "UploadNetworkError";
  }
}

export function previewUploadMerge(
  input: PreviewUploadMergeInput,
  onProgress: (ratio: number) => void,
  signal?: AbortSignal,
): Promise<UploadMergePreview> {
  const query: PreviewQuery = { mode: input.mode };
  if (input.targetOntology !== undefined && input.targetOntology.length > 0) {
    query.targetOntology = input.targetOntology;
  }
  const url = buildPreviewUrl(input.projectId, query);
  const form = new FormData();
  form.set("file", input.file);

  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    let settled = false;

    const fail = (error: Error): void => {
      if (settled) {
        return;
      }
      settled = true;
      reject(error);
    };

    const succeed = (preview: UploadMergePreview): void => {
      if (settled) {
        return;
      }
      settled = true;
      resolve(preview);
    };

    const onAbortSignal = (): void => {
      xhr.abort();
    };

    if (signal !== undefined) {
      if (signal.aborted) {
        fail(new UploadAbortedError());
        return;
      }
      signal.addEventListener("abort", onAbortSignal, { once: true });
    }

    xhr.open("POST", url);
    const csrf = readCsrfToken();
    if (csrf !== undefined) {
      xhr.setRequestHeader("X-XSRF-TOKEN", csrf);
    }

    xhr.upload.onprogress = (event) => {
      if (!event.lengthComputable || event.total <= 0) {
        return;
      }
      onProgress(event.loaded / event.total);
    };

    xhr.onload = () => {
      if (signal !== undefined) {
        signal.removeEventListener("abort", onAbortSignal);
      }
      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          succeed(JSON.parse(xhr.responseText) as UploadMergePreview);
        } catch {
          fail(new ApiError(xhr.status));
        }
        return;
      }
      fail(new ApiError(xhr.status, parseProblem(xhr.responseText)));
    };

    xhr.onerror = () => {
      if (signal !== undefined) {
        signal.removeEventListener("abort", onAbortSignal);
      }
      fail(new UploadNetworkError());
    };

    xhr.onabort = () => {
      if (signal !== undefined) {
        signal.removeEventListener("abort", onAbortSignal);
      }
      fail(new UploadAbortedError());
    };

    xhr.send(form);
  });
}

export async function applyUploadMerge(
  client: ApiClient,
  projectId: string,
  uploadId: string,
  body: ApplyUploadMergeRequest,
): Promise<ApplyUploadMergeResult> {
  return unwrap(
    await client.POST("/api/projects/{id}/merge-uploads/{uploadId}/apply", {
      params: { path: { id: projectId, uploadId } },
      body,
    }),
  );
}

export async function discardUploadMerge(
  client: ApiClient,
  projectId: string,
  uploadId: string,
): Promise<void> {
  unwrap(
    await client.DELETE("/api/projects/{id}/merge-uploads/{uploadId}", {
      params: { path: { id: projectId, uploadId } },
    }),
  );
}

function buildPreviewUrl(projectId: string, query: PreviewQuery): string {
  const params = new URLSearchParams();
  params.set("mode", query.mode);
  if (query.targetOntology !== undefined) {
    params.set("targetOntology", query.targetOntology);
  }
  return `/api/projects/${encodeURIComponent(projectId)}/merge-uploads?${params.toString()}`;
}

function parseProblem(raw: string): ProblemDetail | undefined {
  if (raw.trim().length === 0) {
    return undefined;
  }
  try {
    const value = JSON.parse(raw) as unknown;
    if (typeof value !== "object" || value === null || Array.isArray(value)) {
      return undefined;
    }
    const record = value as Record<string, unknown>;
    return {
      code: textValue(record["code"]),
      detail: textValue(record["detail"]),
      title: textValue(record["title"]),
      type: textValue(record["type"]),
      instance: textValue(record["instance"]),
      status: typeof record["status"] === "number" ? record["status"] : undefined,
    };
  } catch {
    return undefined;
  }
}

function textValue(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0 ? value : undefined;
}
