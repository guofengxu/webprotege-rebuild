package wprebuild.app.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.semanticweb.owlapi.model.IRI;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import wprebuild.app.access.ProjectAccess;
import wprebuild.app.bus.CommandBus;
import wprebuild.app.ontology.ApplyUploadMerge;
import wprebuild.app.ontology.CreateEmptyProject;
import wprebuild.app.ontology.CreateEntities;
import wprebuild.app.ontology.DeleteEntities;
import wprebuild.app.ontology.DiscardUploadMerge;
import wprebuild.app.ontology.DownloadFormat;
import wprebuild.app.ontology.EntityActions;
import wprebuild.app.ontology.GetAnnotationPropertyFrame;
import wprebuild.app.ontology.GetClassFrame;
import wprebuild.app.ontology.GetDataPropertyFrame;
import wprebuild.app.ontology.GetHierarchyChildren;
import wprebuild.app.ontology.GetHierarchyPaths;
import wprebuild.app.ontology.GetHierarchyRoots;
import wprebuild.app.ontology.GetNamedIndividualFrame;
import wprebuild.app.ontology.GetObjectPropertyFrame;
import wprebuild.app.ontology.GetProjectDownload;
import wprebuild.app.ontology.GetRevisionDiff;
import wprebuild.app.ontology.HierarchyKind;
import wprebuild.app.ontology.ImportOntologyFromUpload;
import wprebuild.app.ontology.IndividualPage;
import wprebuild.app.ontology.ListEntityRevisions;
import wprebuild.app.ontology.ListIndividualsByType;
import wprebuild.app.ontology.ListProjectOntologies;
import wprebuild.app.ontology.ListRevisions;
import wprebuild.app.ontology.MergeEntities;
import wprebuild.app.ontology.PreviewUploadMerge;
import wprebuild.app.ontology.ProjectDownload;
import wprebuild.app.ontology.ProjectOntologySummary;
import wprebuild.app.ontology.RevertRevision;
import wprebuild.app.ontology.RevisionDiff;
import wprebuild.app.ontology.UpdateAnnotationPropertyFrame;
import wprebuild.app.ontology.UpdateClassFrame;
import wprebuild.app.ontology.UpdateDataPropertyFrame;
import wprebuild.app.ontology.UpdateNamedIndividualFrame;
import wprebuild.app.ontology.UpdateObjectPropertyFrame;
import wprebuild.app.ontology.UploadMergePreview;
import wprebuild.app.ontology.UploadProperties;
import wprebuild.app.project.GetMyProjectPermissions;
import wprebuild.app.project.GetProjectDetails;
import wprebuild.app.project.ListMyProjects;
import wprebuild.app.project.ListTrashedProjects;
import wprebuild.app.project.MoveProjectToTrash;
import wprebuild.app.project.ProjectDetails;
import wprebuild.app.project.ProjectText;
import wprebuild.app.project.RestoreProjectFromTrash;
import wprebuild.app.project.UpdateProjectDetails;
import wprebuild.app.revision.RevisionPage;
import wprebuild.app.search.SearchEntities;
import wprebuild.app.search.SearchTypes;
import wprebuild.kernel.change.OntologyKey;
import wprebuild.kernel.generator.MergedEntityTreatment;
import wprebuild.kernel.generator.UploadMergeMode;
import wprebuild.kernel.id.ProjectId;
import wprebuild.kernel.id.RevisionNumber;
import wprebuild.kernel.id.UserId;

/**
 * Project lifecycle, hierarchy queries, entity search, frames, edits, and revision history.
 * Permission is checked by {@link CommandBus}.
 */
@RestController
@RequestMapping("/api/projects")
@Tag(name = "Projects")
public class ProjectController {

    private final CommandBus bus;

    private final UploadProperties uploads;

    private final EntityNodeTagEnricher nodeTags;

    public ProjectController(CommandBus bus, UploadProperties uploads, EntityNodeTagEnricher nodeTags) {
        this.bus = Objects.requireNonNull(bus, "bus");
        this.uploads = Objects.requireNonNull(uploads, "uploads");
        this.nodeTags = Objects.requireNonNull(nodeTags, "node tags");
    }

    @Operation(summary = "Create an empty project", operationId = "createProject")
    @ApiResponse(
            responseCode = "201",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> create(@RequestBody CreateProjectRequest body) {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        if (body == null) {
            return invalid("request body is required");
        }
        try {
            ProjectId projectId = bus.execute(
                    user, new CreateEmptyProject(body.name(), body.description(), ontologyIri(body.ontologyIri())));
            ProjectDetails details = bus.execute(user, new GetProjectDetails(projectId));
            return ResponseEntity.created(URI.create("/api/projects/" + projectId))
                    .body(ProjectResponse.from(details));
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
    }

    @Operation(summary = "Create a project from an uploaded ontology", operationId = "uploadProject")
    @ApiResponse(
            responseCode = "201",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @PostMapping(path = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("name") String name,
            @RequestParam(value = "description", required = false) String description)
            throws IOException {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final String displayName;
        final String text;
        try {
            displayName = ProjectText.displayName(name);
            text = ProjectText.description(description);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
        if (file == null || file.isEmpty() || file.getSize() < 0) {
            return invalid("upload file is empty");
        }
        if (file.getSize() > uploads.maxSize().toBytes()) {
            return ApiProblems.of(ApiProblems.payloadTooLarge());
        }
        Path stored = Files.createTempFile("wp-upload-", ".bin");
        try {
            file.transferTo(stored);
            ProjectId projectId = bus.execute(user, new ImportOntologyFromUpload(displayName, text, stored));
            ProjectDetails details = bus.execute(user, new GetProjectDetails(projectId));
            return ResponseEntity.created(URI.create("/api/projects/" + projectId))
                    .body(ProjectResponse.from(details));
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        } finally {
            Files.deleteIfExists(stored);
        }
    }

    @Operation(summary = "List the signed-in user's projects", operationId = "listProjects")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ProjectResponse.class))))
    @GetMapping
    public ResponseEntity<?> list() {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        List<ProjectDetails> projects = bus.execute(user, new ListMyProjects());
        return ResponseEntity.ok(projects.stream().map(ProjectResponse::from).toList());
    }

    @Operation(summary = "List trashed projects", operationId = "listTrashedProjects")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ProjectResponse.class))))
    @GetMapping("/trash")
    public ResponseEntity<?> listTrash() {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        List<ProjectDetails> projects = bus.execute(user, new ListTrashedProjects());
        return ResponseEntity.ok(projects.stream().map(ProjectResponse::from).toList());
    }

    @Operation(summary = "List project ontologies", operationId = "listProjectOntologies")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ProjectOntologySummary.class))))
    @GetMapping("/{id}/ontologies")
    public ResponseEntity<?> ontologies(@PathVariable String id) {
        return withProject(
                id, (user, projectId) -> ResponseEntity.ok(bus.execute(user, new ListProjectOntologies(projectId))));
    }

    @Operation(summary = "Preview merging an uploaded ontology into a project", operationId = "previewUploadMerge")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = UploadMergePreview.class)))
    @PostMapping(path = "/{id}/merge-uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> previewUploadMerge(
            @PathVariable String id,
            @RequestParam("file") MultipartFile file,
            @RequestParam("mode") String mode,
            @RequestParam(value = "targetOntology", required = false) String targetOntology)
            throws IOException {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId projectId;
        try {
            projectId = ProjectId.of(id);
        } catch (IllegalArgumentException ex) {
            return invalid("project id is not a UUID");
        }
        if (file == null || file.isEmpty() || file.getSize() < 0) {
            return invalid("upload file is empty");
        }
        if (file.getSize() > uploads.maxSize().toBytes()) {
            return ApiProblems.of(ApiProblems.payloadTooLarge());
        }
        final UploadMergeMode parsedMode;
        final Optional<OntologyKey> target;
        try {
            parsedMode = mergeMode(mode);
            target = mergeTarget(parsedMode, targetOntology);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
        Path stored = Files.createTempFile("wp-merge-upload-", ".bin");
        try {
            file.transferTo(stored);
            UploadMergePreview preview =
                    bus.execute(user, new PreviewUploadMerge(projectId, stored, parsedMode, target));
            return ResponseEntity.ok(preview);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        } finally {
            Files.deleteIfExists(stored);
        }
    }

    @Operation(summary = "Apply a staged upload merge", operationId = "applyUploadMerge")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApplyUploadMerge.Body.class)))
    @PostMapping(path = "/{id}/merge-uploads/{uploadId}/apply", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> applyUploadMerge(
            @PathVariable String id, @PathVariable UUID uploadId, @RequestBody ApplyUploadMergeRequest body) {
        if (body == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            ApplyUploadMerge.Result applied = bus.execute(
                    user, new ApplyUploadMerge(projectId, uploadId, body.baseRevision(), body.description()));
            return ResponseEntity.ok(applied.body());
        });
    }

    @Operation(summary = "Discard a staged upload merge", operationId = "discardUploadMerge")
    @ApiResponse(responseCode = "204")
    @DeleteMapping("/{id}/merge-uploads/{uploadId}")
    public ResponseEntity<?> discardUploadMerge(@PathVariable String id, @PathVariable UUID uploadId) {
        return withProject(id, (user, projectId) -> {
            bus.execute(user, new DiscardUploadMerge(projectId, uploadId));
            return ResponseEntity.noContent().build();
        });
    }

    @Operation(summary = "Download a project ontology", operationId = "downloadProject")
    @GetMapping("/{id}/download")
    public ResponseEntity<?> download(
            @PathVariable String id,
            @RequestParam(name = "format", required = false) String format,
            @RequestParam(name = "revision", required = false) Long revision) {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId projectId;
        try {
            projectId = ProjectId.of(id);
        } catch (IllegalArgumentException ex) {
            return invalid("project id is not a UUID");
        }
        final DownloadFormat parsed;
        final Optional<RevisionNumber> number;
        try {
            parsed = DownloadFormat.parse(format);
            number = revision == null ? Optional.empty() : Optional.of(RevisionNumber.of(revision));
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
        ProjectDownload file = bus.execute(user, new GetProjectDownload(projectId, number, parsed));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(file.fileName()))
                .body(file.body());
    }

    @Operation(summary = "List hierarchy roots", operationId = "getHierarchyRoots")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(ref = "#/components/schemas/EntityNode"))))
    @GetMapping("/{id}/hierarchies/{kind}/roots")
    public ResponseEntity<?> hierarchyRoots(@PathVariable String id, @PathVariable String kind) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(nodeTags.enrich(
                        projectId, bus.execute(user, new GetHierarchyRoots(projectId, HierarchyKind.parse(kind))))));
    }

    @Operation(summary = "List hierarchy children", operationId = "getHierarchyChildren")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(ref = "#/components/schemas/EntityNode"))))
    @GetMapping("/{id}/hierarchies/{kind}/children")
    public ResponseEntity<?> hierarchyChildren(
            @PathVariable String id, @PathVariable String kind, @RequestParam("parent") String parent) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(nodeTags.enrich(
                        projectId,
                        bus.execute(
                                user,
                                new GetHierarchyChildren(projectId, HierarchyKind.parse(kind), entityIri(parent))))));
    }

    @Operation(summary = "List paths from roots to an entity", operationId = "getHierarchyPaths")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @GetMapping("/{id}/hierarchies/{kind}/paths")
    public ResponseEntity<?> hierarchyPaths(
            @PathVariable String id, @PathVariable String kind, @RequestParam("entity") String entity) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(nodeTags.enrichPaths(
                        projectId,
                        bus.execute(
                                user,
                                new GetHierarchyPaths(projectId, HierarchyKind.parse(kind), entityIri(entity))))));
    }

    @Operation(summary = "List project revisions", operationId = "listRevisions")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = RevisionPage.class)))
    @GetMapping("/{id}/revisions")
    public ResponseEntity<?> revisions(
            @PathVariable String id,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(bus.execute(user, new ListRevisions(projectId, page, size))));
    }

    @Operation(summary = "Get a revision diff", operationId = "getRevisionDiff")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = RevisionDiff.class)))
    @GetMapping("/{id}/revisions/{rev}")
    public ResponseEntity<?> revision(
            @PathVariable String id,
            @PathVariable long rev,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new GetRevisionDiff(projectId, RevisionNumber.of(rev), limit))));
    }

    @Operation(summary = "Revert a revision", operationId = "revertRevision")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = RevisionResponse.class)))
    @PostMapping("/{id}/revisions/{rev}/revert")
    public ResponseEntity<?> revert(@PathVariable String id, @PathVariable long rev) {
        return withProject(id, (user, projectId) -> {
            RevisionNumber created = bus.execute(user, new RevertRevision(projectId, RevisionNumber.of(rev)));
            return ResponseEntity.ok(new RevisionResponse(created.value()));
        });
    }

    @Operation(summary = "List revisions that touched an entity", operationId = "listEntityRevisions")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = RevisionPage.class)))
    @GetMapping("/{id}/entities/history")
    public ResponseEntity<?> entityHistory(
            @PathVariable String id,
            @RequestParam("iri") String iri,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new ListEntityRevisions(projectId, entityIri(iri), page, size))));
    }

    @Operation(summary = "Search entities by name", operationId = "searchEntities")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(ref = "#/components/schemas/EntityNode"))))
    @GetMapping("/{id}/search")
    public ResponseEntity<?> search(
            @PathVariable String id,
            @RequestParam("q") String query,
            @RequestParam(name = "types", required = false) String types,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(nodeTags.enrich(
                        projectId,
                        bus.execute(user, new SearchEntities(projectId, query, SearchTypes.parse(types), limit)))));
    }

    @Operation(summary = "Read a class frame", operationId = "getClassFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ClassFrame")))
    @GetMapping("/{id}/frames/class")
    public ResponseEntity<?> classFrame(@PathVariable String id, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) ->
                        ResponseEntity.ok(bus.execute(user, new GetClassFrame(projectId, entityIri(iri)))));
    }

    @Operation(summary = "Update a class frame", operationId = "updateClassFrame")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @PutMapping(path = "/{id}/frames/class", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateClassFrame(@PathVariable String id, @RequestBody UpdateClassFrame.Request body) {
        if (body == null || body.from() == null || body.to() == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            UpdateClassFrame.Result updated =
                    bus.execute(user, new UpdateClassFrame(projectId, body.from(), body.to()));
            return ResponseEntity.ok(updated.body());
        });
    }

    @Operation(summary = "Read an object property frame", operationId = "getObjectPropertyFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(ref = "#/components/schemas/ObjectPropertyFrame")))
    @GetMapping("/{id}/frames/object-property")
    public ResponseEntity<?> objectPropertyFrame(@PathVariable String id, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) ->
                        ResponseEntity.ok(bus.execute(user, new GetObjectPropertyFrame(projectId, entityIri(iri)))));
    }

    @Operation(summary = "Update an object property frame", operationId = "updateObjectPropertyFrame")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @PutMapping(path = "/{id}/frames/object-property", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateObjectPropertyFrame(
            @PathVariable String id, @RequestBody UpdateObjectPropertyFrame.Request body) {
        if (body == null || body.from() == null || body.to() == null) {
            return invalid("request body is required");
        }
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new UpdateObjectPropertyFrame(projectId, body.from(), body.to()))
                                .body()));
    }

    @Operation(summary = "Read a data property frame", operationId = "getDataPropertyFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(ref = "#/components/schemas/DataPropertyFrame")))
    @GetMapping("/{id}/frames/data-property")
    public ResponseEntity<?> dataPropertyFrame(@PathVariable String id, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) ->
                        ResponseEntity.ok(bus.execute(user, new GetDataPropertyFrame(projectId, entityIri(iri)))));
    }

    @Operation(summary = "Update a data property frame", operationId = "updateDataPropertyFrame")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @PutMapping(path = "/{id}/frames/data-property", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateDataPropertyFrame(
            @PathVariable String id, @RequestBody UpdateDataPropertyFrame.Request body) {
        if (body == null || body.from() == null || body.to() == null) {
            return invalid("request body is required");
        }
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new UpdateDataPropertyFrame(projectId, body.from(), body.to()))
                                .body()));
    }

    @Operation(summary = "Read an annotation property frame", operationId = "getAnnotationPropertyFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(ref = "#/components/schemas/AnnotationPropertyFrame")))
    @GetMapping("/{id}/frames/annotation-property")
    public ResponseEntity<?> annotationPropertyFrame(@PathVariable String id, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new GetAnnotationPropertyFrame(projectId, entityIri(iri)))));
    }

    @Operation(summary = "Update an annotation property frame", operationId = "updateAnnotationPropertyFrame")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @PutMapping(path = "/{id}/frames/annotation-property", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateAnnotationPropertyFrame(
            @PathVariable String id, @RequestBody UpdateAnnotationPropertyFrame.Request body) {
        if (body == null || body.from() == null || body.to() == null) {
            return invalid("request body is required");
        }
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new UpdateAnnotationPropertyFrame(projectId, body.from(), body.to()))
                                .body()));
    }

    @Operation(summary = "Read a named individual frame", operationId = "getNamedIndividualFrame")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(ref = "#/components/schemas/NamedIndividualFrame")))
    @GetMapping("/{id}/frames/individual")
    public ResponseEntity<?> individualFrame(@PathVariable String id, @RequestParam("iri") String iri) {
        return withProject(
                id,
                (user, projectId) ->
                        ResponseEntity.ok(bus.execute(user, new GetNamedIndividualFrame(projectId, entityIri(iri)))));
    }

    @Operation(summary = "Update a named individual frame", operationId = "updateNamedIndividualFrame")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json"))
    @PutMapping(path = "/{id}/frames/individual", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateIndividualFrame(
            @PathVariable String id, @RequestBody UpdateNamedIndividualFrame.Request body) {
        if (body == null || body.from() == null || body.to() == null) {
            return invalid("request body is required");
        }
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new UpdateNamedIndividualFrame(projectId, body.from(), body.to()))
                                .body()));
    }

    @Operation(summary = "List individuals of a type", operationId = "listIndividualsByType")
    @ApiResponse(
            responseCode = "200",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = IndividualPage.class)))
    @GetMapping("/{id}/individuals")
    public ResponseEntity<?> individuals(
            @PathVariable String id,
            @RequestParam("type") String type,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        return withProject(
                id,
                (user, projectId) -> ResponseEntity.ok(
                        bus.execute(user, new ListIndividualsByType(projectId, entityIri(type), page, size))));
    }

    @Operation(summary = "Create entities", operationId = "createEntities")
    @ApiResponse(
            responseCode = "201",
            description = "Entities created",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CreateEntities.Body.class)))
    @PostMapping(path = "/{id}/entities", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createEntities(@PathVariable String id, @RequestBody CreateEntitiesRequest body) {
        if (body == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            CreateEntities.Result created = bus.execute(
                    user,
                    new CreateEntities(
                            projectId,
                            EntityActions.parse(body.entityType()),
                            names(body.names()),
                            language(body.lang()),
                            iris(body.parents())));
            return ResponseEntity.status(HttpStatus.CREATED).body(created.body());
        });
    }

    @Operation(summary = "Delete entities", operationId = "deleteEntities")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = RevisionResponse.class)))
    @DeleteMapping(path = "/{id}/entities", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> deleteEntities(@PathVariable String id, @RequestBody DeleteEntitiesRequest body) {
        if (body == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            RevisionNumber revision = bus.execute(user, new DeleteEntities(projectId, iris(body.iris())));
            return ResponseEntity.ok(new RevisionResponse(revision.value()));
        });
    }

    @Operation(summary = "Merge entities into a target", operationId = "mergeEntities")
    @ApiResponse(
            responseCode = "200",
            description = "Entities merged",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MergeEntities.Body.class)))
    @PostMapping(path = "/{id}/entities/merge", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> mergeEntities(@PathVariable String id, @RequestBody MergeEntitiesRequest body) {
        if (body == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            MergeEntities.Result merged = bus.execute(
                    user,
                    new MergeEntities(
                            projectId,
                            iris(body.sources()),
                            entityIri(body.target()),
                            treatment(body.treatment()),
                            body.description()));
            return ResponseEntity.ok(merged.body());
        });
    }

    @Operation(summary = "Get my permissions on a project", operationId = "getMyProjectPermissions")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = MyProjectPermissionsResponse.class)))
    @GetMapping("/{id}/permissions/me")
    public ResponseEntity<?> myPermissions(@PathVariable String id) {
        return withProject(id, (user, projectId) -> {
            ProjectAccess access = bus.execute(user, new GetMyProjectPermissions(projectId));
            return ResponseEntity.ok(MyProjectPermissionsResponse.from(projectId, access));
        });
    }

    @Operation(summary = "Get project details", operationId = "getProject")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable String id) {
        return withProject(id, (user, projectId) -> {
            ProjectDetails details = bus.execute(user, new GetProjectDetails(projectId));
            return ResponseEntity.ok(ProjectResponse.from(details));
        });
    }

    @Operation(summary = "Update project details", operationId = "updateProject")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> update(@PathVariable String id, @RequestBody UpdateProjectRequest body) {
        if (body == null) {
            return invalid("request body is required");
        }
        return withProject(id, (user, projectId) -> {
            ProjectDetails details =
                    bus.execute(user, new UpdateProjectDetails(projectId, body.name(), body.description()));
            return ResponseEntity.ok(ProjectResponse.from(details));
        });
    }

    @Operation(summary = "Move a project to trash", operationId = "trashProject")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @PostMapping("/{id}/trash")
    public ResponseEntity<?> trash(@PathVariable String id) {
        return withProject(id, (user, projectId) -> {
            ProjectDetails details = bus.execute(user, new MoveProjectToTrash(projectId));
            return ResponseEntity.ok(ProjectResponse.from(details));
        });
    }

    @Operation(summary = "Restore a project from trash", operationId = "restoreProject")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ProjectResponse.class)))
    @DeleteMapping("/{id}/trash")
    public ResponseEntity<?> restore(@PathVariable String id) {
        return withProject(id, (user, projectId) -> {
            ProjectDetails details = bus.execute(user, new RestoreProjectFromTrash(projectId));
            return ResponseEntity.ok(ProjectResponse.from(details));
        });
    }

    private ResponseEntity<?> withProject(String id, ProjectAction action) {
        UserId user = currentUser();
        if (user == null) {
            return ApiProblems.of(ApiProblems.authenticationRequired());
        }
        final ProjectId projectId;
        try {
            projectId = ProjectId.of(id);
        } catch (IllegalArgumentException ex) {
            return invalid("project id is not a UUID");
        }
        try {
            return action.run(user, projectId);
        } catch (IllegalArgumentException ex) {
            return invalid(ex.getMessage());
        }
    }

    /** {@code filename*} carries the Unicode name. The quoted filename stays ISO-8859-1 for Tomcat. */
    private static String contentDisposition(String fileName) {
        return ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8)
                .build()
                .toString();
    }

    private static ResponseEntity<ProblemDetail> invalid(String detail) {
        ProblemDetail problem = ApiProblems.badRequest(detail);
        problem.setProperty("code", ProblemDetailsAdvice.VALIDATION_FAILED);
        return ApiProblems.of(problem);
    }

    private static List<String> names(List<String> names) {
        if (names == null || names.isEmpty()) {
            throw new IllegalArgumentException("names must not be empty");
        }
        return List.copyOf(names);
    }

    private static Optional<String> language(String lang) {
        if (lang == null || lang.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(lang.strip());
    }

    private static Set<IRI> iris(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<IRI> iris = new LinkedHashSet<>();
        for (String value : raw) {
            iris.add(entityIri(value));
        }
        return Set.copyOf(iris);
    }

    private static IRI entityIri(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("IRI is required");
        }
        final IRI iri;
        try {
            iri = IRI.create(raw.strip());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("IRI is invalid");
        }
        if (!iri.isAbsolute()) {
            throw new IllegalArgumentException("IRI must be absolute");
        }
        return iri;
    }

    private static Optional<IRI> ontologyIri(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(IRI.create(raw.strip()));
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("ontology IRI is invalid");
        }
    }

    private static UserId currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        try {
            return new UserId(authentication.getName());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @FunctionalInterface
    private interface ProjectAction {
        ResponseEntity<?> run(UserId user, ProjectId projectId);
    }

    public record CreateProjectRequest(String name, String description, String ontologyIri) {}

    public record UpdateProjectRequest(String name, String description) {}

    public record CreateEntitiesRequest(String entityType, List<String> names, String lang, List<String> parents) {}

    public record DeleteEntitiesRequest(List<String> iris) {}

    public record MergeEntitiesRequest(List<String> sources, String target, String treatment, String description) {}

    public record ApplyUploadMergeRequest(long baseRevision, String description) {}

    @Schema(name = "RevisionResponse")
    public record RevisionResponse(long revision) {}

    private static UploadMergeMode mergeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("mode is required");
        }
        try {
            return UploadMergeMode.valueOf(raw.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("mode must be NEW_VERSION or ADDITIONS");
        }
    }

    private static Optional<OntologyKey> mergeTarget(UploadMergeMode mode, String raw) {
        if (mode == UploadMergeMode.ADDITIONS) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("targetOntology is required for ADDITIONS");
            }
            return Optional.of(new OntologyKey(raw.strip()));
        }
        if (raw != null && !raw.isBlank()) {
            throw new IllegalArgumentException("targetOntology is only used with ADDITIONS");
        }
        return Optional.empty();
    }

    private static MergedEntityTreatment treatment(String raw) {
        if (raw == null || raw.isBlank()) {
            return MergedEntityTreatment.DEPRECATE_MERGED_ENTITY;
        }
        try {
            return MergedEntityTreatment.valueOf(raw.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("treatment must be DEPRECATE_MERGED_ENTITY or DELETE_MERGED_ENTITY");
        }
    }
}
