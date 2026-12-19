import type { components } from "./schema";

export type { components, paths } from "./schema";

type Schemas = components["schemas"];

export type AdminUserPage = Schemas["AdminUserPage"];
export type AdminUserResponse = Schemas["AdminUserResponse"];
export type AnnotationPropertyFrame = Schemas["AnnotationPropertyFrame"];
export type AnnotationPropertyFrameUpdateResult = Schemas["AnnotationPropertyFrameUpdateResult"];
export type AnnotationValue = Schemas["AnnotationValue"];
export type ApiKeyInfo = Schemas["ApiKeyInfo"];
export type ApproveProposalRequest = Schemas["ApproveProposalRequest"];
export type ApproveProposalResponse = Schemas["ApproveProposalResponse"];
export type AuthUserResponse = Schemas["AuthUserResponse"];
export type BrowserTextChanged = Schemas["BrowserTextChanged"];
export type ChangeProposalDetail = Schemas["ChangeProposalDetail"];
export type ChangeProposalItem = Schemas["ChangeProposalItem"];
export type ChangeProposalPage = Schemas["ChangeProposalPage"];
// P7-05: imported by types.test-d.ts; Glob found this file; no data files; user asked 完成P7-05-manchester-frame-read-api
export type CheckManchesterFrameRequest = Schemas["CheckManchesterFrameRequest"];
export type CheckManchesterFrameResult = Schemas["CheckManchesterFrameResult"];
export type ClassFrame = Schemas["ClassFrame"];
export type ClassFrameUpdateResult = Schemas["ClassFrameUpdateResult"];
export type CommentDeleted = Schemas["CommentDeleted"];
export type CommentPosted = Schemas["CommentPosted"];
export type CommentUpdated = Schemas["CommentUpdated"];
export type CreateApiKeyRequest = Schemas["CreateApiKeyRequest"];
export type CreateEntitiesRequest = Schemas["CreateEntitiesRequest"];
export type CreateProjectRequest = Schemas["CreateProjectRequest"];
export type CreateUserRequest = Schemas["CreateUserRequest"];
export type CreatedEntities = Schemas["CreatedEntities"];
export type DataPropertyAssertion = Schemas["DataPropertyAssertion"];
export type DataPropertyFrame = Schemas["DataPropertyFrame"];
export type DataPropertyFrameUpdateResult = Schemas["DataPropertyFrameUpdateResult"];
export type DeleteEntitiesRequest = Schemas["DeleteEntitiesRequest"];
export type DeviceSession = Schemas["DeviceSession"];
export type DiscussionThreadCreated = Schemas["DiscussionThreadCreated"];
export type DiscussionThreadStatusChanged = Schemas["DiscussionThreadStatusChanged"];
export type DisplayNameSetting = Schemas["DisplayNameSetting"];
export type EntityCrudKitSettings = Schemas["EntityCrudKitSettings"];
export type EntityFrameChanged = Schemas["EntityFrameChanged"];
export type EntityHierarchyChanged = Schemas["EntityHierarchyChanged"];
export type EntityNode = Schemas["EntityNode"];
export type EntityTagSummary = Schemas["EntityTagSummary"];
export type EntityTagsChanged = Schemas["EntityTagsChanged"];
export type EntityTagsResponse = Schemas["EntityTagsResponse"];
export type EntityWatchResponse = Schemas["EntityWatchResponse"];
export type FreshEntityRequestBody = Schemas["FreshEntityRequestBody"];
export type IndividualPage = Schemas["IndividualPage"];
export type IriValue = Schemas["IriValue"];
export type IssueTokenRequest = Schemas["IssueTokenRequest"];
export type IssuedApiKeyResponse = Schemas["IssuedApiKeyResponse"];
export type IssuedTokensResponse = Schemas["IssuedTokensResponse"];
export type LiteralValue = Schemas["LiteralValue"];
export type LoginRequest = Schemas["LoginRequest"];
export type ManchesterFrameResult = Schemas["ManchesterFrameResult"];
export type ManchesterSyntaxErrorBody = Schemas["ManchesterSyntaxErrorBody"];
export type MemberResponse = Schemas["MemberResponse"];
export type NamedIndividualFrame = Schemas["NamedIndividualFrame"];
export type NamedIndividualFrameUpdateResult = Schemas["NamedIndividualFrameUpdateResult"];
export type NewEntitySettings = Schemas["NewEntitySettings"];
export type ObjectPropertyAssertion = Schemas["ObjectPropertyAssertion"];
export type ObjectPropertyFrame = Schemas["ObjectPropertyFrame"];
export type ObjectPropertyFrameUpdateResult = Schemas["ObjectPropertyFrameUpdateResult"];
export type PermissionsChanged = Schemas["PermissionsChanged"];
export type PrefixSettings = Schemas["PrefixSettings"];
export type ProblemDetail = Schemas["ProblemDetail"];
export type ProjectChanged = Schemas["ProjectChanged"];
export type ProjectResponse = Schemas["ProjectResponse"];
export type ProjectTagResponse = Schemas["ProjectTagResponse"];
export type ProjectTagsChanged = Schemas["ProjectTagsChanged"];
export type PropertyValue = Schemas["PropertyValue"];
export type RefreshTokenRequest = Schemas["RefreshTokenRequest"];
export type ResetPasswordRequest = Schemas["ResetPasswordRequest"];
export type ResolveProposalRequest = Schemas["ResolveProposalRequest"];
export type ResyncSignal = Schemas["ResyncSignal"];
export type RevisionChange = Schemas["RevisionChange"];
export type RevisionDiff = Schemas["RevisionDiff"];
export type RevisionPage = Schemas["RevisionPage"];
export type RevisionResponse = Schemas["RevisionResponse"];
export type RevisionSummary = Schemas["RevisionSummary"];
export type RoleRequest = Schemas["RoleRequest"];
export type SetAppRolesRequest = Schemas["SetAppRolesRequest"];
export type SetEntityWatchRequest = Schemas["SetEntityWatchRequest"];
export type SetProjectTagRequest = Schemas["SetProjectTagRequest"];
export type UpdateAnnotationPropertyFrameRequest = Schemas["UpdateAnnotationPropertyFrameRequest"];
export type UpdateClassFrameRequest = Schemas["UpdateClassFrameRequest"];
export type UpdateDataPropertyFrameRequest = Schemas["UpdateDataPropertyFrameRequest"];
export type UpdateEntityTagsRequest = Schemas["UpdateEntityTagsRequest"];
export type UpdateNamedIndividualFrameRequest = Schemas["UpdateNamedIndividualFrameRequest"];
export type UpdateObjectPropertyFrameRequest = Schemas["UpdateObjectPropertyFrameRequest"];
export type UpdateProjectRequest = Schemas["UpdateProjectRequest"];
export type ValueNode = Schemas["ValueNode"];

/** Project events including discussion (BS-20) and tags (BS-24). Matches Java {@code ProjectEvent}; resync is not one of them. */
export type ProjectEvent =
  | ProjectChanged
  | EntityHierarchyChanged
  | EntityFrameChanged
  | BrowserTextChanged
  | PermissionsChanged
  | DiscussionThreadCreated
  | CommentPosted
  | CommentUpdated
  | CommentDeleted
  | DiscussionThreadStatusChanged
  | ProjectTagsChanged
  | EntityTagsChanged;

/** `data` payload of the project event stream, including a resync signal. */
export type ProjectStreamMessage = ProjectEvent | ResyncSignal;
