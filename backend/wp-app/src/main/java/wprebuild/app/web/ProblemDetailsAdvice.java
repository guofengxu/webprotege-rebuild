package wprebuild.app.web;

import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.integration.WebhookRejectedException;
import wprebuild.app.ontology.ManchesterSyntaxErrorBody;
import wprebuild.app.ontology.ManchesterSyntaxProblemException;
import wprebuild.app.ontology.OntologyParseException;
import wprebuild.app.ontology.dto.EntityNode;
import wprebuild.app.revision.ProjectFencedException;
import wprebuild.app.shared.ConflictException;
import wprebuild.app.shared.NotFoundException;
import wprebuild.app.shared.PermissionDeniedException;
import wprebuild.kernel.generator.MergeEntitiesException;
import wprebuild.kernel.iri.CreatePermissionDeniedException;
import wprebuild.kernel.mansyntax.ManchesterForeignAxiomException;
import wprebuild.kernel.mansyntax.ManchesterSyntaxError;
import wprebuild.kernel.mansyntax.ManchesterSyntaxException;
import wprebuild.kernel.revision.ConcurrentAppendException;
import wprebuild.kernel.runtime.ProjectRuntimeCorruptedException;

/** Maps application failures to RFC 9457 bodies. {@code code} is a top-level extension. */
@RestControllerAdvice
public class ProblemDetailsAdvice {

    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";

    public static final String ONTOLOGY_PARSE_FAILED = "ONTOLOGY_PARSE_FAILED";

    public static final String ENTITY_NOT_FOUND = "ENTITY_NOT_FOUND";

    public static final String INVALID_MERGE = "INVALID_MERGE";

    public static final String CONCURRENT_APPEND = "CONCURRENT_APPEND";

    public static final String PROJECT_OWNED_ELSEWHERE = ProjectOwnedElsewhereException.CODE;

    public static final String PROJECT_MOVING = "PROJECT_MOVING";

    public static final String MANCHESTER_SYNTAX_ERROR = "MANCHESTER_SYNTAX_ERROR";

    /** A handler rejected its own return value. That is a server fault, not a client error. */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsAdvice.class);

    @ExceptionHandler(NotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(NotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, exception.code(), exception.getMessage());
    }

    @ExceptionHandler(PermissionDeniedException.class)
    ResponseEntity<ProblemDetail> denied(PermissionDeniedException exception) {
        return problem(HttpStatus.FORBIDDEN, exception.code(), exception.getMessage());
    }

    /** BS-05: minting checks create permission inside the write pipeline, after the bus check. */
    @ExceptionHandler(CreatePermissionDeniedException.class)
    ResponseEntity<ProblemDetail> createDenied(CreatePermissionDeniedException exception) {
        log.info("create permission denied for entity type {}", exception.entityType());
        return problem(HttpStatus.FORBIDDEN, PermissionDeniedException.CODE, "permission denied");
    }

    @ExceptionHandler(ConflictException.class)
    ResponseEntity<ProblemDetail> conflict(ConflictException exception) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
        body.setProperty("code", exception.code());
        exception.properties().forEach(body::setProperty);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(WebhookRejectedException.class)
    ResponseEntity<ProblemDetail> webhookRejected(WebhookRejectedException exception) {
        return problem(HttpStatus.BAD_REQUEST, exception.code(), exception.getMessage());
    }

    @ExceptionHandler(ConcurrentAppendException.class)
    ResponseEntity<ProblemDetail> concurrent(ConcurrentAppendException exception) {
        return problem(HttpStatus.CONFLICT, CONCURRENT_APPEND, exception.getMessage());
    }

    @ExceptionHandler(ProjectOwnedElsewhereException.class)
    ResponseEntity<ProblemDetail> ownedElsewhere(ProjectOwnedElsewhereException exception) {
        long seconds = Math.max(1, exception.retryAfter().toSeconds());
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
        body.setProperty("code", PROJECT_OWNED_ELSEWHERE);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(ProjectFencedException.class)
    ResponseEntity<ProblemDetail> fenced(ProjectFencedException exception) {
        return moving(exception.getMessage());
    }

    @ExceptionHandler(ProjectRuntimeCorruptedException.class)
    ResponseEntity<ProblemDetail> runtimeCorrupted(ProjectRuntimeCorruptedException exception) {
        return moving(exception.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> illegalState(IllegalStateException exception) {
        if (runtimeUnavailable(exception.getMessage())) {
            return moving(exception.getMessage());
        }
        throw exception;
    }

    private static boolean runtimeUnavailable(String message) {
        return message != null
                && (message.contains("project runtime is corrupted")
                        || message.contains("project runtime is not loaded")
                        || message.contains("reloaded project runtime is corrupted"));
    }

    private static ResponseEntity<ProblemDetail> moving(String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail);
        body.setProperty("code", PROJECT_MOVING);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    /** {@link org.springframework.web.bind.MethodArgumentNotValidException} is a {@link BindException}. */
    @ExceptionHandler(BindException.class)
    ResponseEntity<ProblemDetail> invalid(BindException exception) {
        return problem(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, bindingDetail(exception));
    }

    @ExceptionHandler(ManchesterSyntaxProblemException.class)
    ResponseEntity<ProblemDetail> manchesterSyntaxProblem(ManchesterSyntaxProblemException exception) {
        return syntaxProblem(exception.getMessage(), exception.error());
    }

    @ExceptionHandler(ManchesterSyntaxException.class)
    ResponseEntity<ProblemDetail> manchesterSyntax(ManchesterSyntaxException exception) {
        ManchesterSyntaxError error = exception.error();
        return syntaxProblem(
                exception.getMessage(),
                ManchesterSyntaxErrorBody.from(
                        error,
                        error.ambiguousEntities().stream()
                                .map(entity -> new EntityNode(
                                        entity.getIRI().toString(),
                                        ManchesterSyntaxErrorBody.apiName(entity.getEntityType()),
                                        entity.getIRI()
                                                .getRemainder()
                                                .orElseGet(() -> entity.getIRI().toString()),
                                        false,
                                        false))
                                .toList()));
    }

    @ExceptionHandler(ManchesterForeignAxiomException.class)
    ResponseEntity<ProblemDetail> manchesterForeign(ManchesterForeignAxiomException exception) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
        body.setProperty("code", exception.code());
        body.setProperty("foreignAxiom", exception.renderedText());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(OntologyParseException.class)
    ResponseEntity<ProblemDetail> parseFailed(OntologyParseException exception) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
        body.setProperty("code", ONTOLOGY_PARSE_FAILED);
        if (exception.line() != null) {
            body.setProperty("line", exception.line());
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    /** BS-13: merge validation failures from {@link MergeEntitiesException}. */
    @ExceptionHandler(MergeEntitiesException.class)
    ResponseEntity<ProblemDetail> mergeFailed(MergeEntitiesException exception) {
        if (exception.reason() == MergeEntitiesException.Reason.UNKNOWN_ENTITY) {
            return problem(HttpStatus.NOT_FOUND, ENTITY_NOT_FOUND, exception.getMessage());
        }
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
        body.setProperty("code", INVALID_MERGE);
        body.setProperty("reason", exception.reason().name());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ProblemDetail> tooLarge(MaxUploadSizeExceededException exception) {
        return ApiProblems.of(ApiProblems.payloadTooLarge());
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ProblemDetail> invalidMethod(HandlerMethodValidationException exception) {
        if (exception.isForReturnValue()) {
            log.error("response validation failed", exception);
            return problem(HttpStatus.INTERNAL_SERVER_ERROR, INTERNAL_ERROR, "response validation failed");
        }
        return problem(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, methodDetail(exception));
    }

    private static ResponseEntity<ProblemDetail> syntaxProblem(String detail, ManchesterSyntaxErrorBody error) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        body.setProperty("code", MANCHESTER_SYNTAX_ERROR);
        body.setProperty("line", error.line());
        body.setProperty("column", error.column());
        body.setProperty("offset", error.offset());
        if (error.token() != null) {
            body.setProperty("token", error.token());
        }
        body.setProperty("expectedEntityTypes", error.expectedEntityTypes());
        body.setProperty("expectedKeywords", error.expectedKeywords());
        body.setProperty("ambiguousEntities", error.ambiguousEntities());
        body.setProperty("ontologyLocator", error.ontologyLocator());
        body.setProperty("message", error.message());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static String bindingDetail(BindingResult result) {
        String fields = result.getFieldErrors().stream()
                .map(error -> error.getField() + ": " + text(error))
                .collect(Collectors.joining(", "));
        if (!fields.isBlank()) {
            return fields;
        }
        ObjectError global = result.getGlobalError();
        if (global != null) {
            return text(global);
        }
        return "validation failed";
    }

    private static String methodDetail(HandlerMethodValidationException exception) {
        String details = Stream.concat(
                        exception.getParameterValidationResults().stream()
                                .flatMap(result -> result.getResolvableErrors().stream()),
                        exception.getCrossParameterValidationResults().stream())
                .map(MessageSourceResolvable::getDefaultMessage)
                .filter(text -> text != null && !text.isBlank())
                .collect(Collectors.joining(", "));
        if (!details.isBlank()) {
            return details;
        }
        String reason = exception.getReason();
        if (reason == null || reason.isBlank()) {
            return "validation failed";
        }
        return reason;
    }

    private static String text(ObjectError error) {
        String message = error.getDefaultMessage();
        if (message == null || message.isBlank()) {
            return "invalid";
        }
        return message;
    }
}
