package wprebuild.app.web.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.cluster.ProjectOwnedElsewhereException;
import wprebuild.app.revision.ProjectFencedException;
import wprebuild.app.web.ProblemDetailsAdvice;
import wprebuild.kernel.id.ProjectId;

/**
 * Cluster ownership failures become MCP tool errors with retry seconds (P10-04).
 *
 * <p>GateGuard facts: Surefire {@code McpOwnedElsewhereErrorTest} via
 * tasks/P10/P10-04-mcp-request-routing.md lines 40 and 59; Glob found no McpOwnedElsewhereErrorTest;
 * no data files; user asked {@code 完成任务卡 P10-04}.
 */
class McpOwnedElsewhereErrorTest {

    private static final ProjectId PROJECT = ProjectId.of("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void project_owned_elsewhere_is_a_tool_error_with_code_and_retry_seconds() {
        CallToolResult result = McpToolErrors.from(
                new ProjectOwnedElsewhereException(PROJECT, "owner-b", "http://127.0.0.1:8081", Duration.ofSeconds(7)),
                JSON);

        JsonNode body = body(result);
        assertThat(result.isError()).isEqualTo(Boolean.TRUE);
        assertThat(body.path("code").asString()).isEqualTo(ProjectOwnedElsewhereException.CODE);
        assertThat(body.path("retryAfterSeconds").asInt()).isEqualTo(7);
        assertThat(body.path("message").asString()).isNotBlank();
    }

    @Test
    void project_fenced_is_a_tool_error_with_moving_code() {
        CallToolResult result = McpToolErrors.from(new ProjectFencedException(PROJECT), JSON);

        JsonNode body = body(result);
        assertThat(result.isError()).isEqualTo(Boolean.TRUE);
        assertThat(body.path("code").asString()).isEqualTo(ProblemDetailsAdvice.PROJECT_MOVING);
        assertThat(body.path("retryAfterSeconds").asInt()).isEqualTo(1);
    }

    private static JsonNode body(CallToolResult result) {
        assertThat(result.content()).isNotEmpty();
        assertThat(result.content().getFirst()).isInstanceOf(TextContent.class);
        return JSON.readTree(((TextContent) result.content().getFirst()).text());
    }
}
