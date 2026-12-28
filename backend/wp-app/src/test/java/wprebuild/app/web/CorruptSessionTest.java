package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.UserService;
import wprebuild.app.support.DatabaseTest;

/** Unreadable session attributes are dropped and the next API call is 401 (P10-05). */
@DatabaseTest
@AutoConfigureMockMvc
class CorruptSessionTest {

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String SESSION_COOKIE = "JSESSIONID";

    private static final String PASSWORD = "corrupt-password-12";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final JdbcClient jdbc;

    CorruptSessionTest(MockMvc mockMvc, JsonMapper json, UserService users, JdbcClient jdbc) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.jdbc = jdbc;
    }

    @Test
    void corrupt_session_attributes_return_401_and_delete_the_row() throws Exception {
        String userId = "corrupt-session-" + UUID.randomUUID().toString().substring(0, 8);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));

        Cookie csrf = csrf();
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(userId, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        String sessionId = cookieValue(login);
        assertThat(sessionId).isNotBlank();
        assertThat(sessionCount(sessionId)).isEqualTo(1);

        int updated = jdbc.sql("""
                        update spring_session_attributes
                        set attribute_bytes = ?
                        where session_primary_id = (
                            select primary_id from spring_session where session_id = ?
                        )
                        """)
                .param(new byte[] {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef})
                .param(sessionId)
                .update();
        assertThat(updated).isGreaterThan(0);

        MvcResult rejected = mockMvc.perform(get("/api/auth/me").cookie(new Cookie(SESSION_COOKIE, sessionId)))
                .andReturn();
        assertThat(rejected.getResponse().getStatus()).isEqualTo(401);
        assertThat(rejected.getResponse().getContentType()).contains("application/problem+json");
        assertThat(sessionCount(sessionId)).isZero();
    }

    @Test
    void corrupt_session_still_serves_the_spa() throws Exception {
        String userId = "corrupt-spa-" + UUID.randomUUID().toString().substring(0, 8);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));

        Cookie csrf = csrf();
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(userId, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        String sessionId = cookieValue(login);
        assertThat(sessionId).isNotBlank();

        jdbc.sql("""
                        update spring_session_attributes
                        set attribute_bytes = ?
                        where session_primary_id = (
                            select primary_id from spring_session where session_id = ?
                        )
                        """)
                .param(new byte[] {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef})
                .param(sessionId)
                .update();

        MvcResult spa = mockMvc.perform(get("/index.html").cookie(new Cookie(SESSION_COOKIE, sessionId)))
                .andReturn();
        assertThat(spa.getResponse().getStatus()).isEqualTo(200);
        assertThat(spa.getResponse().getContentAsString()).contains("spa-fallback-index");
        assertThat(sessionCount(sessionId)).isZero();
    }

    private Cookie csrf() throws Exception {
        MvcResult primed = mockMvc.perform(get("/api/auth/me")).andReturn();
        Cookie csrf = primed.getResponse().getCookie(CSRF_COOKIE);
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private int sessionCount(String sessionId) {
        return jdbc.sql("select count(*) from spring_session where session_id = ?")
                .param(sessionId)
                .query((rs, row) -> rs.getInt(1))
                .single();
    }

    private static String cookieValue(MvcResult result) {
        Cookie cookie = result.getResponse().getCookie(SESSION_COOKIE);
        if (cookie != null) {
            return cookie.getValue();
        }
        for (String header : result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)) {
            if (header.startsWith(SESSION_COOKIE + "=")) {
                return header.substring(SESSION_COOKIE.length() + 1).split(";", 2)[0];
            }
        }
        return null;
    }

    private record Login(String username, String password) {}
}
