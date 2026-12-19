package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.TestPropertySource;
import wprebuild.app.support.TestcontainersConfiguration;

/**
 * HTTP size cap for {@code POST /mcp} (P8-05).
 *
 * <p>GateGuard facts: called by Surefire {@code McpRequestSizeFilterTest} via
 * tasks/P8/P8-05-proposal-limits.md line 61; Glob found no existing file; no data files; user asked
 * 完成任务卡 P8-05.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@TestPropertySource(
        properties = {
            "wp.data-dir=${java.io.tmpdir}/webprotege-rebuild-p8-05-size",
            "wp.bootstrap.admin.username=admin",
            "wp.bootstrap.admin.password=admin-password",
            "wp.bootstrap.admin.email=admin@example.com",
            "server.shutdown=immediate"
        })
class McpRequestSizeFilterTest {

    private static final int OVERSIZE = 262145;

    @LocalServerPort
    private int port;

    @Test
    void oversized_body_with_content_length_and_no_key_is_413() throws Exception {
        byte[] body = filled(OVERSIZE);
        HttpResponse<String> response = send(HttpRequest.BodyPublishers.ofByteArray(body));
        assertThat(response.statusCode()).isEqualTo(413);
    }

    @Test
    void oversized_chunked_body_with_no_key_is_413() throws Exception {
        byte[] body = filled(OVERSIZE);
        HttpResponse<String> response =
                send(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)));
        assertThat(response.statusCode()).isEqualTo(413);
    }

    @Test
    void small_unauthenticated_request_is_not_413() throws Exception {
        byte[] body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"
                .getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> response = send(HttpRequest.BodyPublishers.ofByteArray(body));
        assertThat(response.statusCode()).isNotEqualTo(413);
        assertThat(response.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> send(HttpRequest.BodyPublisher publisher) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(15))
                .header(HttpHeaders.ACCEPT, "application/json, text/event-stream")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(publisher)
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static byte[] filled(int size) {
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) 'a');
        return body;
    }
}
