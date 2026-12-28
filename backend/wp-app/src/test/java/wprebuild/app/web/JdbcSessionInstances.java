package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.WpApplication;

/** Two clustered-off instances sharing one Testcontainers database (P10-05). */
final class JdbcSessionInstances {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static final String ADMIN = "admin";

    static final String ADMIN_PASSWORD = "admin-password";

    private JdbcSessionInstances() {}

    static Node start(PostgreSQLContainer postgres, String name) throws IOException {
        Path dataDir = Files.createTempDirectory("wp-session-" + name + "-");
        int port = freePort();
        ConfigurableApplicationContext context = new SpringApplicationBuilder(WpApplication.class)
                .run(
                        "--server.port=" + port,
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--wp.data-dir=" + dataDir.toAbsolutePath(),
                        "--wp.cluster.enabled=false",
                        "--wp.bootstrap.admin.username=" + ADMIN,
                        "--wp.bootstrap.admin.password=" + ADMIN_PASSWORD,
                        "--wp.bootstrap.admin.email=admin@example.com",
                        "--spring.main.banner-mode=off");
        return new Node(name, port, context);
    }

    static void closeQuietly(Node node) {
        if (node == null || node.context == null) {
            return;
        }
        try {
            node.context.close();
        } catch (RuntimeException ignored) {
            // best-effort shutdown
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    record Node(String name, int port, ConfigurableApplicationContext context) {}

    static final class CookieClient implements AutoCloseable {

        private final int port;

        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        private final Map<String, String> cookies = new LinkedHashMap<>();

        CookieClient(int port) {
            this.port = port;
        }

        CookieClient login(String username, String password) throws Exception {
            get("/api/auth/me");
            Exchange logged = post("/api/auth/login", Map.of("username", username, "password", password), true);
            assertThat(logged.status()).as(logged.body()).isEqualTo(200);
            assertThat(cookies.get("JSESSIONID")).isNotBlank();
            assertThat(cookies.get("XSRF-TOKEN")).isNotBlank();
            return this;
        }

        Exchange get(String path) throws Exception {
            return send(request(path).GET().timeout(Duration.ofSeconds(20)).build());
        }

        Exchange post(String path, Object body, boolean csrf) throws Exception {
            HttpRequest.Builder builder = request(path)
                    .timeout(Duration.ofSeconds(20))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            if (csrf) {
                builder.header("X-XSRF-TOKEN", csrf());
            }
            return send(builder.build());
        }

        Exchange delete(String path) throws Exception {
            return send(request(path)
                    .timeout(Duration.ofSeconds(20))
                    .header("X-XSRF-TOKEN", csrf())
                    .DELETE()
                    .build());
        }

        String sessionId() {
            return cookies.get("JSESSIONID");
        }

        String csrf() {
            String token = cookies.get("XSRF-TOKEN");
            assertThat(token).isNotBlank();
            return token;
        }

        CookieClient withCookiesFrom(CookieClient other) {
            cookies.clear();
            cookies.putAll(other.cookies);
            return this;
        }

        private HttpRequest.Builder request(String path) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
            if (!cookies.isEmpty()) {
                builder.header(
                        HttpHeaders.COOKIE,
                        cookies.entrySet().stream()
                                .map(entry -> entry.getKey() + "=" + entry.getValue())
                                .reduce((left, right) -> left + "; " + right)
                                .orElseThrow());
            }
            return builder;
        }

        private Exchange send(HttpRequest request) throws Exception {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            store(response);
            return new Exchange(response.statusCode(), response.body());
        }

        private void store(HttpResponse<?> response) {
            for (String header : response.headers().allValues("set-cookie")) {
                String pair = header.split(";", 2)[0];
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    String name = pair.substring(0, eq).strip();
                    String value = pair.substring(eq + 1).strip();
                    if (value.isEmpty() || header.toLowerCase().contains("max-age=0")) {
                        cookies.remove(name);
                    } else {
                        cookies.put(name, value);
                    }
                }
            }
        }

        @Override
        public void close() {
            http.close();
        }
    }

    record Exchange(int status, String body) {}
}
