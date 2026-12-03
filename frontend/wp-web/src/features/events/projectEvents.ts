import type { ProjectStreamMessage } from "@wp/api-types";
import type { SseMessage } from "./sseParser";

type EventType =
  | "ProjectChanged"
  | "EntityHierarchyChanged"
  | "EntityFrameChanged"
  | "BrowserTextChanged"
  | "PermissionsChanged"
  | "DiscussionThreadCreated"
  | "CommentPosted"
  | "CommentUpdated"
  | "CommentDeleted"
  | "DiscussionThreadStatusChanged"
  | "ProjectTagsChanged"
  | "EntityTagsChanged"
  | "resync";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isEventType(value: string): value is EventType {
  switch (value) {
    case "ProjectChanged":
    case "EntityHierarchyChanged":
    case "EntityFrameChanged":
    case "BrowserTextChanged":
    case "PermissionsChanged":
    case "DiscussionThreadCreated":
    case "CommentPosted":
    case "CommentUpdated":
    case "CommentDeleted":
    case "DiscussionThreadStatusChanged":
    case "ProjectTagsChanged":
    case "EntityTagsChanged":
    case "resync":
      return true;
    default:
      return false;
  }
}

function isString(value: unknown): value is string {
  return typeof value === "string";
}

function isFiniteNumber(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value);
}

function isLink(value: unknown): boolean {
  if (!isRecord(value)) {
    return false;
  }
  const parentOk = value.parent === undefined || isString(value.parent);
  const childOk = value.child === undefined || isString(value.child);
  return parentOk && childOk;
}

function isLinkList(value: unknown): boolean {
  return Array.isArray(value) && value.every(isLink);
}

function isEventEntity(value: unknown): boolean {
  if (!isRecord(value)) {
    return false;
  }
  const iriOk = value.iri === undefined || isString(value.iri);
  const typeOk = value.entityType === undefined || isString(value.entityType);
  return iriOk && typeOk;
}

function isNullableString(value: unknown): boolean {
  return value === undefined || value === null || isString(value);
}

function isEntityTagSummary(value: unknown): boolean {
  if (!isRecord(value)) {
    return false;
  }
  return (
    isString(value.tagId) &&
    isString(value.label) &&
    isNullableString(value.color) &&
    isNullableString(value.backgroundColor)
  );
}

function isEntityTagSummaryList(value: unknown): boolean {
  return Array.isArray(value) && value.every(isEntityTagSummary);
}

function isDiscussionComment(value: unknown): boolean {
  if (!isRecord(value)) {
    return false;
  }
  const updatedOk =
    value.updatedAt === undefined ||
    value.updatedAt === null ||
    isString(value.updatedAt);
  return (
    isString(value.commentId) &&
    isString(value.createdBy) &&
    isString(value.createdAt) &&
    isString(value.body) &&
    isString(value.renderedBody) &&
    updatedOk
  );
}

function isThreadStatus(value: unknown): value is "OPEN" | "CLOSED" {
  return value === "OPEN" || value === "CLOSED";
}

function isProjectStreamMessage(value: unknown): value is ProjectStreamMessage {
  if (!isRecord(value) || !isString(value.type) || !isEventType(value.type)) {
    return false;
  }
  switch (value.type) {
    case "resync":
      return true;
    case "ProjectChanged":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.user) &&
        isString(value.timestamp) &&
        isString(value.description) &&
        isFiniteNumber(value.changeCount)
      );
    case "EntityHierarchyChanged":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.hierarchy) &&
        isLinkList(value.added) &&
        isLinkList(value.removed)
      );
    case "EntityFrameChanged":
      return isFiniteNumber(value.revNo) && isEventEntity(value.entity);
    case "BrowserTextChanged":
      return isFiniteNumber(value.revNo) && isString(value.displayName) && isEventEntity(value.entity);
    case "PermissionsChanged":
      return isFiniteNumber(value.revNo) && isString(value.projectId);
    case "DiscussionThreadCreated":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.threadId) &&
        isEventEntity(value.entity) &&
        isDiscussionComment(value.firstComment)
      );
    case "CommentPosted":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.threadId) &&
        isDiscussionComment(value.comment) &&
        isEventEntity(value.entity) &&
        isFiniteNumber(value.entityCommentCount) &&
        isFiniteNumber(value.openThreadCommentCount)
      );
    case "CommentUpdated":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.threadId) &&
        isDiscussionComment(value.comment)
      );
    case "CommentDeleted":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.threadId) &&
        isString(value.commentId) &&
        isEventEntity(value.entity)
      );
    case "DiscussionThreadStatusChanged":
      return (
        isFiniteNumber(value.revNo) &&
        isString(value.threadId) &&
        isEventEntity(value.entity) &&
        isThreadStatus(value.status) &&
        isFiniteNumber(value.openCommentCount)
      );
    case "ProjectTagsChanged":
      return isFiniteNumber(value.revNo) && isEntityTagSummaryList(value.tags);
    case "EntityTagsChanged":
      return (
        isFiniteNumber(value.revNo) &&
        isEventEntity(value.entity) &&
        isEntityTagSummaryList(value.tags)
      );
    default:
      return false;
  }
}

function warnRejected(message: SseMessage, reason: string): void {
  if (import.meta.env.DEV) {
    console.warn(`Ignoring project event (${reason})`, message.event);
  }
}

export function parseProjectEvent(message: SseMessage): ProjectStreamMessage | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(message.data);
  } catch (error) {
    warnRejected(message, error instanceof Error ? error.message : "data is not JSON");
    return null;
  }
  if (!isProjectStreamMessage(parsed)) {
    warnRejected(message, "unknown type or unexpected shape");
    return null;
  }
  return parsed;
}
