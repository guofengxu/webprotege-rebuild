package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import wprebuild.app.access.UserService;
import wprebuild.app.web.JdbcSessionInstances.CookieClient;
import wprebuild.app.web.JdbcSessionInstances.Exchange;
import wprebuild.app.web.JdbcSessionInstances.Node;

/**
 * Deleting a user on A invalidates that user's JDBC sessions so B rejects both cookies (P10-05).
 */
@Testcontainers
class DeletedUserSessionsTest {

    private static final String USER_PASSWORD = "user-password-12";

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void deleting_user_on_a_rejects_both_sessions_on_b() throws Exception {
        Node a = JdbcSessionInstances.start(postgres, "a");
        Node b = JdbcSessionInstances.start(postgres, "b");
        String userId = "session-target-" + UUID.randomUUID().toString().substring(0, 8);
        try (CookieClient adminA = new CookieClient(a.port());
                CookieClient userA = new CookieClient(a.port());
                CookieClient userB = new CookieClient(b.port());
                CookieClient replayA = new CookieClient(b.port());
                CookieClient replayB = new CookieClient(b.port())) {
            a.context()
                    .getBean(UserService.class)
                    .create(userId, userId, userId + "@example.com", USER_PASSWORD, List.of("PROJECT_CREATOR"));
            userA.login(userId, USER_PASSWORD);
            userB.login(userId, USER_PASSWORD);
            assertThat(userA.sessionId()).isNotEqualTo(userB.sessionId());
            assertThat(sessionCount(userId)).isEqualTo(2);

            adminA.login(JdbcSessionInstances.ADMIN, JdbcSessionInstances.ADMIN_PASSWORD);
            Exchange deleted = adminA.delete("/api/admin/users/" + userId);
            assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);
            assertThat(sessionCount(userId)).isZero();

            replayA.withCookiesFrom(userA);
            replayB.withCookiesFrom(userB);
            Exchange rejectedA = replayA.get("/api/auth/me");
            Exchange rejectedB = replayB.get("/api/auth/me");
            assertThat(rejectedA.status()).as(rejectedA.body()).isEqualTo(401);
            assertThat(rejectedB.status()).as(rejectedB.body()).isEqualTo(401);
        } finally {
            JdbcSessionInstances.closeQuietly(b);
            JdbcSessionInstances.closeQuietly(a);
        }
    }

    private static int sessionCount(String userId) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUsername(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        Integer count = new JdbcTemplate(dataSource)
                .queryForObject("select count(*) from spring_session where principal_name = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }
}
