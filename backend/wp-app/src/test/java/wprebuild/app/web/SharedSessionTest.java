package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.app.web.JdbcSessionInstances.CookieClient;
import wprebuild.app.web.JdbcSessionInstances.Exchange;
import wprebuild.app.web.JdbcSessionInstances.Node;

/**
 * A session cookie issued by instance A authenticates instance B, including CSRF writes (P10-05).
 */
@Testcontainers
class SharedSessionTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void session_cookie_and_csrf_from_a_work_on_b() throws Exception {
        Node a = JdbcSessionInstances.start(postgres, "a");
        Node b = JdbcSessionInstances.start(postgres, "b");
        try (CookieClient onA = new CookieClient(a.port());
                CookieClient onB = new CookieClient(b.port())) {
            onA.login(JdbcSessionInstances.ADMIN, JdbcSessionInstances.ADMIN_PASSWORD);
            onB.withCookiesFrom(onA);

            Exchange me = onB.get("/api/auth/me");
            assertThat(me.status()).as(me.body()).isEqualTo(200);
            assertThat(JdbcSessionInstances.JSON
                            .readTree(me.body())
                            .path("userId")
                            .asString())
                    .isEqualTo(JdbcSessionInstances.ADMIN);

            Exchange created =
                    onB.post("/api/projects", Map.of("name", "shared-session", "description", "from-b"), true);
            assertThat(created.status()).as(created.body()).isEqualTo(201);
        } finally {
            JdbcSessionInstances.closeQuietly(b);
            JdbcSessionInstances.closeQuietly(a);
        }
    }
}
