import type { components } from "@wp/api-types";

export type DiscussionThreadResponse =
  components["schemas"]["DiscussionThreadResponse"];
export type DiscussionCommentResponse =
  components["schemas"]["DiscussionCommentResponse"];
export type CommentedEntityPageResponse =
  components["schemas"]["CommentedEntityPageResponse"];

export const COMMENT_ALICE: DiscussionCommentResponse = {
  commentId: "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
  createdBy: "alice",
  createdAt: "2026-11-30T10:00:00Z",
  body: "Hello **world**",
  renderedBody: "<p>Hello <strong>world</strong></p>",
};

export const COMMENT_BOB: DiscussionCommentResponse = {
  commentId: "cccccccc-cccc-cccc-cccc-cccccccccccc",
  createdBy: "bob",
  createdAt: "2026-11-30T10:05:00Z",
  body: "Reply",
  renderedBody: "<p>Reply</p>",
};

export const OPEN_THREAD: DiscussionThreadResponse = {
  threadId: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
  entity: "http://ex.org/Pizza",
  entityType: "CLASS",
  status: "OPEN",
  comments: [COMMENT_ALICE, COMMENT_BOB],
};

export const CLOSED_THREAD: DiscussionThreadResponse = {
  threadId: "dddddddd-dddd-dddd-dddd-dddddddddddd",
  entity: "http://ex.org/Pizza",
  entityType: "CLASS",
  status: "CLOSED",
  comments: [
    {
      ...COMMENT_ALICE,
      commentId: "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee",
      body: "Closed note",
      renderedBody: "<p>Closed note</p>",
    },
  ],
};

export const COMMENTED_PAGE: CommentedEntityPageResponse = {
  page: 0,
  size: 20,
  total: 1,
  entities: [
    {
      entity: "http://ex.org/Pizza",
      entityType: "CLASS",
      totalThreadCount: 2,
      openThreadCount: 1,
      totalCommentCount: 3,
      lastModified: "2026-11-30T10:05:00Z",
      lastModifiedBy: "bob",
    },
  ],
};
