import type {
  BrowserTextChanged,
  CommentDeleted,
  CommentPosted,
  CommentUpdated,
  DiscussionThreadCreated,
  DiscussionThreadStatusChanged,
  EntityFrameChanged,
  EntityHierarchyChanged,
  EntityTagsChanged,
  PermissionsChanged,
  ProjectChanged,
  ProjectStreamMessage,
  ProjectTagsChanged,
  ResyncSignal,
} from "@wp/api-types";
import { expect, test, vi } from "vitest";
import { parseProjectEvent } from "./projectEvents";
import type { SseMessage } from "./sseParser";

const sampleComment = {
  commentId: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
  createdBy: "alice",
  createdAt: "2026-11-30T10:00:00Z",
  body: "hello",
  renderedBody: "<p>hello</p>",
} as const;

const sampleTag = {
  tagId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  label: "Review",
  color: "#111111",
  backgroundColor: "#eeeeee",
} as const;

const projectChanged = {
  type: "ProjectChanged",
  revNo: 7,
  user: "alice",
  timestamp: "2026-11-11T12:00:00Z",
  description: "added a class",
  changeCount: 1,
} satisfies ProjectChanged;

const hierarchyChanged = {
  type: "EntityHierarchyChanged",
  revNo: 8,
  hierarchy: "class",
  added: [{ parent: "http://example.org/Parent", child: "http://example.org/Child" }],
  removed: [],
} satisfies EntityHierarchyChanged;

const frameChanged = {
  type: "EntityFrameChanged",
  revNo: 9,
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
} satisfies EntityFrameChanged;

const browserTextChanged = {
  type: "BrowserTextChanged",
  revNo: 11,
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
  displayName: "Child",
} satisfies BrowserTextChanged;

const permissionsChanged = {
  type: "PermissionsChanged",
  revNo: 12,
  projectId: "11111111-1111-1111-1111-111111111111",
} satisfies PermissionsChanged;

const discussionThreadCreated = {
  type: "DiscussionThreadCreated",
  revNo: 20,
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
  firstComment: sampleComment,
} satisfies DiscussionThreadCreated;

const commentPosted = {
  type: "CommentPosted",
  revNo: 21,
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  comment: sampleComment,
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
  entityCommentCount: 1,
  openThreadCommentCount: 1,
} satisfies CommentPosted;

const commentUpdated = {
  type: "CommentUpdated",
  revNo: 22,
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  comment: {
    ...sampleComment,
    updatedAt: "2026-11-30T10:02:00Z",
    body: "edited",
    renderedBody: "<p>edited</p>",
  },
} satisfies CommentUpdated;

const commentDeleted = {
  type: "CommentDeleted",
  revNo: 23,
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  commentId: sampleComment.commentId,
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
} satisfies CommentDeleted;

const discussionThreadStatusChanged = {
  type: "DiscussionThreadStatusChanged",
  revNo: 24,
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
  status: "CLOSED",
  openCommentCount: 0,
} satisfies DiscussionThreadStatusChanged;

const resync = { type: "resync" } satisfies ResyncSignal;

const projectTagsChanged = {
  type: "ProjectTagsChanged",
  revNo: 30,
  tags: [sampleTag],
} satisfies ProjectTagsChanged;

const entityTagsChanged = {
  type: "EntityTagsChanged",
  revNo: 31,
  entity: { iri: "http://example.org/Child", entityType: "CLASS" },
  tags: [sampleTag],
} satisfies EntityTagsChanged;

const samples = [
  projectChanged,
  hierarchyChanged,
  frameChanged,
  browserTextChanged,
  permissionsChanged,
  discussionThreadCreated,
  commentPosted,
  commentUpdated,
  commentDeleted,
  discussionThreadStatusChanged,
  projectTagsChanged,
  entityTagsChanged,
  resync,
] satisfies ProjectStreamMessage[];

function message(event: string, data: string): SseMessage {
  return { event, data };
}

test("parses each of the project stream messages including discussions", () => {
  const warn = vi.spyOn(console, "warn").mockImplementation(() => undefined);
  try {
    for (const sample of samples) {
      expect(parseProjectEvent(message(sample.type, JSON.stringify(sample)))).toEqual(sample);
    }
    expect(warn).not.toHaveBeenCalled();
  } finally {
    warn.mockRestore();
  }
});

test("returns null for an unknown type, malformed JSON, and the wrong shape", () => {
  const warn = vi.spyOn(console, "warn").mockImplementation(() => undefined);
  const rejected = [
    message("Nope", '{"type":"Nope"}'),
    message("ProjectChanged", "not-json"),
    message("ProjectChanged", '{"type":"ProjectChanged"}'),
    message("comment", "heartbeat"),
    message("ProjectChanged", "null"),
    message("EntityHierarchyChanged", "[]"),
    message(
      "EntityHierarchyChanged",
      JSON.stringify({
        type: "EntityHierarchyChanged",
        revNo: 1,
        hierarchy: "class",
        added: ["not-a-link"],
        removed: [],
      }),
    ),
    message(
      "EntityFrameChanged",
      JSON.stringify({ type: "EntityFrameChanged", revNo: 1, entity: "class" }),
    ),
    message(
      "BrowserTextChanged",
      JSON.stringify({ type: "BrowserTextChanged", revNo: 1, entity: {}, displayName: 1 }),
    ),
    message("PermissionsChanged", JSON.stringify({ type: "PermissionsChanged", revNo: 1 })),
  ];
  try {
    for (const item of rejected) {
      expect(parseProjectEvent(item)).toBeNull();
    }
    expect(warn).toHaveBeenCalledTimes(rejected.length);
  } finally {
    warn.mockRestore();
  }
});

test("warns only while development mode is on", () => {
  const warn = vi.spyOn(console, "warn").mockImplementation(() => undefined);
  try {
    vi.stubEnv("DEV", false);
    expect(parseProjectEvent(message("Nope", '{"type":"Nope"}'))).toBeNull();
    expect(warn).not.toHaveBeenCalled();

    vi.stubEnv("DEV", true);
    expect(parseProjectEvent(message("Nope", "not-json"))).toBeNull();
    expect(warn).toHaveBeenCalledTimes(1);
  } finally {
    vi.unstubAllEnvs();
    warn.mockRestore();
  }
});
