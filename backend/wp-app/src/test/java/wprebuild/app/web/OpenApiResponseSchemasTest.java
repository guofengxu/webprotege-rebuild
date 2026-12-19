package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.support.DatabaseTest;

/**
 * Web-facing success responses must name a real schema. An untyped {@code {"type":"object"}} is not
 * a contract the generated TypeScript client can use.
 */
@DatabaseTest
@AutoConfigureMockMvc
class OpenApiResponseSchemasTest {

    private static final String JSON = "application/json";

    private static final List<String> ENTITY_TYPES = List.of(
            "CLASS",
            "OBJECT_PROPERTY",
            "DATA_PROPERTY",
            "ANNOTATION_PROPERTY",
            "NAMED_INDIVIDUAL",
            "DATATYPE",
            "IRI",
            "ONTOLOGY");

    private static final List<Success> SUCCESSES = List.of(
            new Success("getHierarchyRoots", "200", JSON),
            new Success("getHierarchyChildren", "200", JSON),
            new Success("getHierarchyPaths", "200", JSON),
            new Success("searchEntities", "200", JSON),
            new Success("getClassFrame", "200", JSON),
            new Success("getObjectPropertyFrame", "200", JSON),
            new Success("getDataPropertyFrame", "200", JSON),
            new Success("getAnnotationPropertyFrame", "200", JSON),
            new Success("getNamedIndividualFrame", "200", JSON),
            new Success("updateClassFrame", "200", JSON),
            new Success("updateObjectPropertyFrame", "200", JSON),
            new Success("updateDataPropertyFrame", "200", JSON),
            new Success("updateAnnotationPropertyFrame", "200", JSON),
            new Success("updateNamedIndividualFrame", "200", JSON),
            new Success("listRevisions", "200", JSON),
            new Success("listEntityRevisions", "200", JSON),
            new Success("getRevisionDiff", "200", JSON),
            new Success("revertRevision", "200", JSON),
            new Success("deleteEntities", "200", JSON),
            new Success("createEntities", "201", JSON),
            new Success("mergeEntities", "200", JSON),
            new Success("listIndividualsByType", "200", JSON),
            new Success("getPrefixSettings", "200", JSON),
            new Success("putPrefixSettings", "200", JSON),
            new Success("getNewEntitySettings", "200", JSON),
            new Success("putNewEntitySettings", "200", JSON),
            new Success("getDisplayNameSettings", "200", JSON),
            new Success("putDisplayNameSettings", "200", JSON),
            new Success("pollProjectEvents", "200", JSON),
            new Success("streamProjectEvents", "200", "text/event-stream"),
            new Success("getMyProjectPermissions", "200", JSON),
            new Success("listProjectOntologies", "200", JSON),
            new Success("previewUploadMerge", "200", JSON),
            new Success("applyUploadMerge", "200", JSON),
            new Success("searchMemberCandidates", "200", JSON),
            new Success("getProjectionStatus", "200", JSON),
            new Success("rebuildProjection", "200", JSON),
            // P6-49 webhook management (called by this test's SUCCESSES loop; no data files)
            new Success("listWebhooks", "200", JSON),
            new Success("createWebhook", "201", JSON),
            new Success("updateWebhook", "200", JSON),
            new Success("listWebhookDeliveries", "200", JSON),
            // P6-51 OIDC login providers
            new Success("listLoginProviders", "200", JSON),
            // P6-67 form descriptor management (called by this test's SUCCESSES loop; no data files)
            new Success("listProjectForms", "200", JSON),
            new Success("getProjectForm", "200", JSON),
            new Success("putProjectForm", "200", JSON),
            new Success("allocateFormId", "200", JSON),
            // P6-69 entity forms read (called by Surefire OpenApiResponseSchemasTest; Glob found this file;
            // no data files; user asked 完成下一个任务卡)
            new Success("getEntityForms", "200", JSON),
            // P6-73 entity forms save (called by Surefire OpenApiResponseSchemasTest; Glob found this file;
            // no data files; user asked 完成 P6-73 任务卡)
            new Success("setEntityFormsData", "200", JSON),
            // P6-76 discussion REST (called by Surefire OpenApiResponseSchemasTest; Glob found this file;
            // no data files; user asked 完成下一个任务卡)
            new Success("listEntityDiscussionThreads", "200", JSON),
            new Success("createEntityDiscussionThread", "201", JSON),
            new Success("addEntityDiscussionComment", "201", JSON),
            new Success("editEntityDiscussionComment", "200", JSON),
            new Success("setDiscussionThreadStatus", "200", JSON),
            new Success("listCommentedEntities", "200", JSON),
            // P6-86 entity watches (called by Surefire OpenApiResponseSchemasTest; Glob found this
            // file; no data files; user asked 完成下一个任务卡)
            new Success("listMyWatches", "200", JSON),
            new Success("getEntityWatch", "200", JSON),
            new Success("setEntityWatch", "200", JSON),
            // P6-94 project and entity tags (called by Surefire OpenApiResponseSchemasTest; Glob
            // found this file; no data files; user asked 完成下一个任务卡)
            new Success("getProjectTags", "200", JSON),
            new Success("setProjectTags", "200", JSON),
            new Success("getEntityTags", "200", JSON),
            new Success("updateEntityTags", "200", JSON),
            // P7-05 Manchester Frame read/check (called by Surefire OpenApiResponseSchemasTest;
            // Glob found this file; no data files; user asked 完成P7-05-manchester-frame-read-api)
            new Success("getManchesterFrame", "200", JSON),
            new Success("checkManchesterFrame", "200", JSON),
            // P7-06 Manchester Frame save. Callers: Surefire OpenApiResponseSchemasTest via
            // tasks/P7/P7-06-manchester-frame-save-api.md line 53. Existing file; no data files.
            new Success("updateManchesterFrame", "200", JSON),
            new Success("approveChangeProposal", "200", JSON),
            new Success("listChangeProposals", "200", JSON),
            new Success("getChangeProposal", "200", JSON));

    private final MockMvc mockMvc;

    private final JsonMapper json;

    OpenApiResponseSchemasTest(MockMvc mockMvc, JsonMapper json) {
        this.mockMvc = mockMvc;
        this.json = json;
    }

    @Test
    void success_responses_name_a_concrete_schema() throws Exception {
        JsonNode spec = fetchLiveSpec();
        List<String> untyped = new ArrayList<>();
        for (Success success : SUCCESSES) {
            JsonNode operation = operation(spec, success.operationId());
            JsonNode response = operation.path("responses").path(success.code());
            JsonNode content = response.path("content");
            if (content.has("*/*")) {
                untyped.add(success.operationId() + " still documents */*");
            }
            JsonNode schema = content.path(success.mediaType()).path("schema");
            if (!isConcrete(schema)) {
                untyped.add(success.operationId() + " " + success.code() + " " + success.mediaType() + " schema is "
                        + schema);
            }
        }
        assertThat(untyped).isEmpty();
    }

    @Test
    void entity_node_fields_and_entity_type_are_closed() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode entity = schema(spec, "EntityNode");
        assertThat(texts(entity.path("required")))
                .contains("iri", "entityType", "displayName", "hasChildren", "deprecated");
        assertThat(entity.path("properties").propertyNames()).contains("tags");
        assertThat(texts(entity.path("properties").path("entityType").path("enum")))
                .containsExactlyElementsOf(ENTITY_TYPES);
        assertThat(entity.path("properties").path("tags").path("type").asString())
                .isEqualTo("array");
        assertThat(entity.path("properties")
                        .path("tags")
                        .path("items")
                        .path("$ref")
                        .asString())
                .contains("EntityTagSummary");
        JsonNode summary = schema(spec, "EntityTagSummary");
        assertThat(texts(summary.path("required"))).contains("tagId", "label");
        assertThat(summary.path("properties").propertyNames()).contains("tagId", "label", "color", "backgroundColor");
    }

    @Test
    void value_node_discriminator_uses_json_type_names() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode mapping = schema(spec, "ValueNode").path("discriminator").path("mapping");
        assertThat(mapping.path("iri").asString()).contains("IriValue");
        assertThat(mapping.path("literal").asString()).contains("LiteralValue");
        assertThat(texts(typeEnum(schema(spec, "IriValue")))).containsExactly("iri");
        assertThat(texts(typeEnum(schema(spec, "LiteralValue")))).containsExactly("literal");
    }

    @Test
    void event_schemas_use_a_single_type_value() throws Exception {
        JsonNode spec = fetchLiveSpec();
        assertThat(texts(typeEnum(schema(spec, "ProjectChanged")))).containsExactly("ProjectChanged");
        assertThat(texts(typeEnum(schema(spec, "EntityHierarchyChanged")))).containsExactly("EntityHierarchyChanged");
        assertThat(texts(typeEnum(schema(spec, "EntityFrameChanged")))).containsExactly("EntityFrameChanged");
        assertThat(texts(typeEnum(schema(spec, "BrowserTextChanged")))).containsExactly("BrowserTextChanged");
        assertThat(texts(typeEnum(schema(spec, "PermissionsChanged")))).containsExactly("PermissionsChanged");
        assertThat(texts(typeEnum(schema(spec, "DiscussionThreadCreated")))).containsExactly("DiscussionThreadCreated");
        assertThat(texts(typeEnum(schema(spec, "CommentPosted")))).containsExactly("CommentPosted");
        assertThat(texts(typeEnum(schema(spec, "CommentUpdated")))).containsExactly("CommentUpdated");
        assertThat(texts(typeEnum(schema(spec, "CommentDeleted")))).containsExactly("CommentDeleted");
        assertThat(texts(typeEnum(schema(spec, "DiscussionThreadStatusChanged"))))
                .containsExactly("DiscussionThreadStatusChanged");
        assertThat(texts(typeEnum(schema(spec, "ProjectTagsChanged")))).containsExactly("ProjectTagsChanged");
        assertThat(texts(typeEnum(schema(spec, "EntityTagsChanged")))).containsExactly("EntityTagsChanged");
        assertThat(texts(typeEnum(schema(spec, "ResyncSignal")))).containsExactly("resync");
        JsonNode pollItems = operation(spec, "pollProjectEvents")
                .path("responses")
                .path("200")
                .path("content")
                .path(JSON)
                .path("schema")
                .path("items");
        JsonNode stream = operation(spec, "streamProjectEvents")
                .path("responses")
                .path("200")
                .path("content")
                .path("text/event-stream")
                .path("schema");
        // GateGuard facts: Surefire OpenApiResponseSchemasTest via P6-96; existing test file; no
        // data files; user asked 完成下一个任务卡. oneOf = 5 revision/role + 5 discussion + 2 tags + resync.
        assertThat(pollItems.path("oneOf").size()).isEqualTo(13);
        assertThat(stream.path("oneOf").size()).isEqualTo(13);
        assertThat(pollItems
                        .path("discriminator")
                        .path("mapping")
                        .path("resync")
                        .asString())
                .contains("ResyncSignal");
        assertThat(stream.path("discriminator").path("propertyName").asString()).isEqualTo("type");
        assertThat(stream.path("discriminator")
                        .path("mapping")
                        .path("EntityFrameChanged")
                        .asString())
                .contains("EntityFrameChanged");
    }

    @Test
    void constructor_fields_are_required() throws Exception {
        JsonNode spec = fetchLiveSpec();
        assertThat(texts(schema(spec, "RevisionPage").path("required"))).contains("revisions", "page", "size", "total");
        assertThat(texts(schema(spec, "RevisionSummary").path("required")))
                .contains("revNo", "userId", "ts", "description", "changeCount");
        assertThat(texts(schema(spec, "RevisionDiff").path("required"))).contains("revNo", "changes", "limit", "total");
        assertThat(texts(schema(spec, "RevisionChange").path("required"))).contains("op", "subject", "text");
        assertThat(texts(schema(spec, "IndividualPage").path("required")))
                .contains("individuals", "page", "size", "total");
        assertThat(texts(schema(spec, "CreatedEntities").path("required"))).contains("entities", "revision");
        assertThat(texts(schema(spec, "MergeEntitiesResult").path("required"))).contains("target");
        assertThat(texts(schema(spec, "EntityRef").path("required"))).contains("iri", "entityType");
        assertThat(texts(schema(spec, "RevisionResponse").path("required"))).contains("revision");
        assertThat(texts(schema(spec, "ProjectChanged").path("required")))
                .contains("type", "revNo", "user", "timestamp", "description", "changeCount");
        // P7-05 Manchester Frame (called by Surefire OpenApiResponseSchemasTest; Glob found this
        // file; no data files; user asked 完成P7-05-manchester-frame-read-api)
        assertThat(texts(schema(spec, "ManchesterFrameResult").path("required")))
                .contains("subject", "text", "tooLarge", "revision");
        assertThat(texts(schema(spec, "CheckManchesterFrameResult").path("required")))
                .contains("result");
        assertThat(texts(schema(spec, "CheckManchesterFrameRequest").path("required")))
                .contains("to");
        assertThat(texts(schema(spec, "FreshEntityRequestBody").path("required")))
                .contains("name", "entityType");
        assertThat(texts(schema(spec, "ManchesterSyntaxErrorBody").path("required")))
                .contains(
                        "line",
                        "column",
                        "offset",
                        "expectedEntityTypes",
                        "expectedKeywords",
                        "ambiguousEntities",
                        "ontologyLocator",
                        "message");
        assertThat(texts(schema(spec, "CheckManchesterFrameResult")
                        .path("properties")
                        .path("result")
                        .path("enum")))
                .containsExactly("UNCHANGED", "CHANGED", "ERROR");
        assertThat(texts(schema(spec, "FreshEntityRequestBody")
                        .path("properties")
                        .path("entityType")
                        .path("enum")))
                .containsExactly(
                        "CLASS", "OBJECT_PROPERTY", "DATA_PROPERTY", "ANNOTATION_PROPERTY", "NAMED_INDIVIDUAL");
        // P7-06 save request and 400 problem shapes (called by Surefire OpenApiResponseSchemasTest;
        // Glob found this file; no data files; user asked 完成任务卡 P7-06-manchester-frame-save-api)
        assertThat(texts(schema(spec, "UpdateManchesterFrameRequest").path("required")))
                .contains("from", "to");
        assertThat(schema(spec, "UpdateManchesterFrameRequest")
                        .path("properties")
                        .path("from")
                        .path("maxLength")
                        .asInt())
                .isEqualTo(200_000);
        assertThat(schema(spec, "UpdateManchesterFrameRequest")
                        .path("properties")
                        .path("to")
                        .path("maxLength")
                        .asInt())
                .isEqualTo(200_000);
        assertThat(schema(spec, "UpdateManchesterFrameRequest")
                        .path("properties")
                        .path("message")
                        .path("maxLength")
                        .asInt())
                .isEqualTo(1_000);
        JsonNode syntax = schema(spec, "ManchesterSyntaxErrorProblem");
        assertThat(texts(syntax.path("required")))
                .contains(
                        "code",
                        "line",
                        "column",
                        "offset",
                        "expectedEntityTypes",
                        "expectedKeywords",
                        "ambiguousEntities",
                        "ontologyLocator",
                        "message");
        assertThat(texts(syntax.path("properties").path("code").path("enum")))
                .containsExactly("MANCHESTER_SYNTAX_ERROR");
        JsonNode foreign = schema(spec, "ManchesterForeignAxiomProblem");
        assertThat(texts(foreign.path("required"))).contains("code", "foreignAxiom");
        assertThat(texts(foreign.path("properties").path("code").path("enum")))
                .containsExactly("MANCHESTER_FOREIGN_AXIOM");
        assertThat(texts(schema(spec, "ApproveProposalResponse").path("required")))
                .contains("proposalId", "status", "revision");
        assertThat(texts(schema(spec, "ApiKeyInfo")
                        .path("properties")
                        .path("scope")
                        .path("enum")))
                .containsExactly("READ", "PROPOSE", "FULL");
        assertThat(texts(schema(spec, "IssuedApiKeyResponse")
                        .path("properties")
                        .path("scope")
                        .path("enum")))
                .containsExactly("READ", "PROPOSE", "FULL");
        assertThat(texts(schema(spec, "CreateApiKeyRequest")
                        .path("properties")
                        .path("scope")
                        .path("enum")))
                .containsExactly("READ", "PROPOSE", "FULL");
        JsonNode approve = operation(spec, "approveChangeProposal");
        assertThat(approve.path("responses").path("403").path("description").asString())
                .contains("API_KEY_NOT_ALLOWED");
        assertThat(approve.path("responses").path("409").path("description").asString())
                .contains("PROPOSAL_KEY_REVOKED")
                .contains("PROPOSAL_VIEW_STALE");
        assertThat(texts(schema(spec, "ChangeProposalPage").path("required")))
                .contains("proposals", "page", "size", "total");
        assertThat(texts(schema(spec, "ChangeProposalItem").path("required")))
                .contains(
                        "proposalId",
                        "tool",
                        "summary",
                        "state",
                        "proposerId",
                        "baseRevision",
                        "createdAt",
                        "expiresAt",
                        "keyRevoked");
        assertThat(texts(schema(spec, "ChangeProposalItem")
                        .path("properties")
                        .path("state")
                        .path("enum")))
                .containsExactly("PENDING", "EXECUTING", "APPLIED", "FAILED", "REJECTED", "EXPIRED", "UNKNOWN");
        assertThat(texts(schema(spec, "ChangeProposalDetail").path("required"))).contains("arguments", "description");
        assertThat(texts(schema(spec, "ApproveProposalRequest").path("required")))
                .contains("expectedHead");
        assertThat(texts(schema(spec, "ResolveProposalRequest")
                        .path("properties")
                        .path("outcome")
                        .path("enum")))
                .containsExactly("APPLIED", "ABANDONED");
        JsonNode list = operation(spec, "listChangeProposals");
        assertThat(list.path("responses")
                        .path("200")
                        .path("content")
                        .path("application/json")
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ChangeProposalPage");
        JsonNode reject = operation(spec, "rejectChangeProposal");
        assertThat(reject.path("responses").path("403").path("description").asString())
                .contains("API_KEY_NOT_ALLOWED");
        assertThat(reject.path("responses")
                        .path("409")
                        .path("content")
                        .path("application/problem+json")
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ProblemDetail");
        assertThat(approve.path("responses")
                        .path("403")
                        .path("content")
                        .path("application/problem+json")
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ProblemDetail");
        assertThat(approve.path("responses")
                        .path("404")
                        .path("content")
                        .path("application/problem+json")
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ProblemDetail");
        assertThat(approve.path("responses")
                        .path("409")
                        .path("content")
                        .path("application/problem+json")
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ProblemDetail");
        JsonNode save400 = operation(spec, "updateManchesterFrame")
                .path("responses")
                .path("400")
                .path("content")
                .path("application/problem+json")
                .path("schema");
        assertThat(save400.path("oneOf").size()).isEqualTo(3);
    }

    @Test
    void hierarchy_paths_and_frame_updates_have_documented_shapes() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode paths = operation(spec, "getHierarchyPaths")
                .path("responses")
                .path("200")
                .path("content")
                .path(JSON)
                .path("schema");
        assertThat(paths.path("items").path("items").path("$ref").asString()).contains("EntityNode");
        assertThat(operation(spec, "updateClassFrame")
                        .path("responses")
                        .path("200")
                        .path("content")
                        .path(JSON)
                        .path("schema")
                        .path("$ref")
                        .asString())
                .contains("ClassFrameUpdateResult");
        for (String name : List.of(
                "ClassFrameUpdateResult",
                "ObjectPropertyFrameUpdateResult",
                "DataPropertyFrameUpdateResult",
                "AnnotationPropertyFrameUpdateResult",
                "NamedIndividualFrameUpdateResult")) {
            JsonNode result = schema(spec, name);
            assertThat(texts(result.path("required"))).contains("frame", "revision");
            assertThat(result.path("properties").path("revision").path("format").asString())
                    .isEqualTo("int64");
            assertThat(result.path("properties").path("frame").path("$ref").asString())
                    .contains(name.replace("UpdateResult", ""));
        }
    }

    @Test
    void settings_schemas_match_stored_documents() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode prefixes = schema(spec, "PrefixSettings");
        assertThat(prefixes.path("type").asString()).isEqualTo("object");
        assertThat(prefixes.path("additionalProperties").path("type").asString())
                .isEqualTo("string");
        JsonNode kit = schema(spec, "EntityCrudKitSettings");
        assertThat(kit.path("oneOf").size()).isEqualTo(3);
        assertThat(kit.path("discriminator").path("propertyName").asString()).isEqualTo("type");
        assertThat(kit.path("discriminator").path("mapping").path("UUID").asString())
                .contains("UuidEntityCrudKit");
        assertThat(kit.path("discriminator")
                        .path("mapping")
                        .path("SUPPLIED_NAME")
                        .asString())
                .contains("SuppliedNameEntityCrudKit");
        assertThat(kit.path("discriminator").path("mapping").path("OBO").asString())
                .contains("OboEntityCrudKit");
        assertThat(schema(spec, "NewEntitySettings").path("properties").propertyNames())
                .contains("iriPrefix", "kit", "labelProperty", "defaultLang", "targetOntology");
        assertThat(texts(schema(spec, "SuppliedNameEntityCrudKit")
                        .path("properties")
                        .path("whiteSpace")
                        .path("enum")))
                .contains("CAMEL_CASE", "UNDERSCORES");
        assertThat(schema(spec, "DisplayNameSetting").path("properties").propertyNames())
                .contains("annotationProperty", "lang");
        assertThat(schema(spec, "OboUserRange").path("properties").propertyNames())
                .contains("userId", "start", "end");
    }

    @Test
    void my_project_permissions_actions_include_watch_changes() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode actionsEnum = schema(spec, "MyProjectPermissionsResponse")
                .path("properties")
                .path("actions")
                .path("items")
                .path("enum");
        List<String> actions = texts(actionsEnum);
        assertThat(actions).contains("WATCH_CHANGES");
        assertThat(actions.indexOf("WATCH_CHANGES")).isEqualTo(actions.indexOf("DOWNLOAD_PROJECT") + 1);
    }

    @Test
    void my_project_permissions_actions_include_tag_actions() throws Exception {
        JsonNode spec = fetchLiveSpec();
        JsonNode actionsEnum = schema(spec, "MyProjectPermissionsResponse")
                .path("properties")
                .path("actions")
                .path("items")
                .path("enum");
        List<String> actions = texts(actionsEnum);
        assertThat(actions).contains("EDIT_ENTITY_TAGS", "EDIT_PROJECT_TAGS");
        assertThat(actions.indexOf("EDIT_ENTITY_TAGS")).isEqualTo(actions.indexOf("SET_OBJECT_COMMENT_STATUS") + 1);
        assertThat(actions.indexOf("EDIT_PROJECT_TAGS")).isEqualTo(actions.indexOf("EDIT_FORMS") + 1);
    }

    @Test
    void admin_user_delete_documents_deleted_at() throws Exception {
        JsonNode spec = fetchLiveSpec();
        assertThat(schema(spec, "AdminUserResponse").path("properties").propertyNames())
                .contains("userId", "displayName", "email", "appRoles", "passwordResetRequired", "deletedAt");
        JsonNode deletedAt =
                schema(spec, "AdminUserResponse").path("properties").path("deletedAt");
        assertThat(deletedAt.path("format").asString()).isEqualTo("date-time");
        assertThat(operation(spec, "deleteUser").path("responses").path("204").isMissingNode())
                .isFalse();
    }

    private JsonNode fetchLiveSpec() throws Exception {
        MvcResult result =
                mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static JsonNode operation(JsonNode spec, String operationId) {
        JsonNode paths = spec.path("paths");
        for (String path : paths.propertyNames()) {
            JsonNode item = paths.get(path);
            for (String method : item.propertyNames()) {
                JsonNode operation = item.get(method);
                if (operationId.equals(operation.path("operationId").asString())) {
                    return operation;
                }
            }
        }
        throw new AssertionError("missing operation " + operationId);
    }

    private static JsonNode schema(JsonNode spec, String name) {
        JsonNode schema = spec.path("components").path("schemas").path(name);
        assertThat(schema.isObject()).as("schema %s", name).isTrue();
        return schema;
    }

    private static boolean isConcrete(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return false;
        }
        if (schema.hasNonNull("$ref") || schema.has("items") || schema.has("oneOf")) {
            return true;
        }
        JsonNode properties = schema.get("properties");
        return properties != null && properties.isObject() && !properties.isEmpty();
    }

    private static JsonNode typeEnum(JsonNode schema) {
        JsonNode direct = schema.path("properties").path("type").path("enum");
        if (direct.isArray()) {
            return direct;
        }
        for (JsonNode part : schema.path("allOf")) {
            JsonNode nested = part.path("properties").path("type").path("enum");
            if (nested.isArray()) {
                return nested;
            }
        }
        return direct;
    }

    private static List<String> texts(JsonNode array) {
        assertThat(array.isArray()).as(array.toString()).isTrue();
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            values.add(item.asString());
        }
        return values;
    }

    private record Success(String operationId, String code, String mediaType) {}
}
