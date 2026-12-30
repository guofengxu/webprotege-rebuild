package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;

/**
 * Actuator probes, metrics names, and endpoint security (P10-10).
 *
 * <p>GateGuard facts: Surefire {@code ActuatorHealthTest} via
 * tasks/P10/P10-10-actuator-health-drain.md lines 35 and 54; Glob found none; no data files; user
 * asked {@code 完成 P10-10-actuator-health-drain}.
 */
@DatabaseTest
@AutoConfigureMockMvc
@Transactional
class ActuatorHealthTest {

    private static final String CSRF_COOKIE = "XSRF-TOKEN";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";
    private static final String ADMIN_PASSWORD = "admin-password";

    private final MockMvc mockMvc;
    private final JsonMapper json;
    private final UserService users;

    ActuatorHealthTest(MockMvc mockMvc, JsonMapper json, UserService users) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
    }

    @Test
    void anonymous_liveness_and_readiness_are_up_without_details() throws Exception {
        assertProbeHasNoDetails("/actuator/health/liveness");
        assertProbeHasNoDetails("/actuator/health/readiness");
    }

    @Test
    void anonymous_metrics_are_forbidden() throws Exception {
        int status = mockMvc.perform(get("/actuator/metrics"))
                .andReturn()
                .getResponse()
                .getStatus();
        assertThat(status).isIn(401, 403);
    }

    @Test
    void system_admin_can_list_runtime_and_command_metric_names() throws Exception {
        users.create("root", "Root", "root@example.com", ADMIN_PASSWORD, List.of("SYSTEM_ADMIN"));
        MockHttpSession admin = login(mockMvc, json, "root", ADMIN_PASSWORD);
        Cookie csrf = csrf(mockMvc, admin);
        assertThat(mockMvc.perform(post("/api/projects")
                                .session(admin)
                                .cookie(csrf)
                                .header(CSRF_HEADER, csrf.getValue())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"metrics\",\"description\":\"actuator\"}"))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(201);

        MvcResult result = mockMvc.perform(get("/actuator/metrics").session(admin))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(metricNames(json, result)).contains("wp.runtime.load", "wp.command");
    }

    @Test
    void env_endpoint_is_not_reachable() throws Exception {
        users.create("root", "Root", "root@example.com", ADMIN_PASSWORD, List.of("SYSTEM_ADMIN"));
        MockHttpSession admin = login(mockMvc, json, "root", ADMIN_PASSWORD);

        int anonymous =
                mockMvc.perform(get("/actuator/env")).andReturn().getResponse().getStatus();
        int asAdmin = mockMvc.perform(get("/actuator/env").session(admin))
                .andReturn()
                .getResponse()
                .getStatus();
        assertThat(anonymous).isNotEqualTo(200);
        assertThat(asAdmin).isNotEqualTo(200);
    }

    private void assertProbeHasNoDetails(String path) throws Exception {
        MvcResult result = mockMvc.perform(get(path)).andExpect(status().isOk()).andReturn();
        String body = result.getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        assertThat(node.path("status").asString()).isEqualTo("UP");
        assertThat(body).doesNotContain("components");
        assertThat(node.path("components").isMissingNode()
                        || node.path("components").isEmpty())
                .isTrue();
    }

    private record Login(String username, String password) {}

    /**
     * Cluster meters are only registered when {@code wp.cluster.enabled=true}. DatabaseTest does not
     * rewrite {@code spring.datasource.url}, so LISTEN cannot connect; this nested context only checks
     * metric names, not readiness.
     */
    @Nested
    @DatabaseTest
    @AutoConfigureMockMvc
    @Transactional
    @TestPropertySource(properties = {"wp.cluster.enabled=true", "wp.cluster.advertised-url=http://127.0.0.1:1"})
    class ClusterEnabled {

        private final MockMvc mockMvc;
        private final JsonMapper json;
        private final UserService users;

        ClusterEnabled(MockMvc mockMvc, JsonMapper json, UserService users) {
            this.mockMvc = mockMvc;
            this.json = json;
            this.users = users;
        }

        @Test
        void system_admin_can_list_cluster_metric_names() throws Exception {
            users.create("root", "Root", "root@example.com", ADMIN_PASSWORD, List.of("SYSTEM_ADMIN"));
            MockHttpSession admin = login(mockMvc, json, "root", ADMIN_PASSWORD);

            MvcResult result = mockMvc.perform(get("/actuator/metrics").session(admin))
                    .andExpect(status().isOk())
                    .andReturn();
            List<String> names = metricNames(json, result);
            assertThat(names).anyMatch(name -> name.startsWith("wp.cluster."));
        }
    }

    private static MockHttpSession login(MockMvc mockMvc, JsonMapper json, String username, String password)
            throws Exception {
        MockHttpSession session = new MockHttpSession();
        Cookie csrf = csrf(mockMvc, session);
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(username, password))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        return session;
    }

    private static Cookie csrf(MockMvc mockMvc, MockHttpSession session) throws Exception {
        MvcResult primed = mockMvc.perform(get("/api/auth/me").session(session)).andReturn();
        Cookie cookie = primed.getResponse().getCookie(CSRF_COOKIE);
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private static List<String> metricNames(JsonMapper json, MvcResult result) throws Exception {
        JsonNode names =
                json.readTree(result.getResponse().getContentAsString()).path("names");
        List<String> values = new ArrayList<>();
        names.forEach(node -> values.add(node.asString()));
        return values;
    }
}
