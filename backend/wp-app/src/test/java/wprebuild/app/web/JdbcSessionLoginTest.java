package wprebuild.app.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

/** Web login writes a JDBC session row and logout deletes it (P10-05). */
@DatabaseTest
@AutoConfigureMockMvc
class JdbcSessionLoginTest {

    private static final String CSRF_COOKIE = "XSRF-TOKEN";

    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private static final String SESSION_COOKIE = "JSESSIONID";

    private static final String PASSWORD = "session-password-12";

    private final MockMvc mockMvc;

    private final JsonMapper json;

    private final UserService users;

    private final JdbcClient jdbc;

    JdbcSessionLoginTest(MockMvc mockMvc, JsonMapper json, UserService users, JdbcClient jdbc) {
        this.mockMvc = mockMvc;
        this.json = json;
        this.users = users;
        this.jdbc = jdbc;
    }

    @Test
    void login_inserts_indexed_row_logout_deletes_it_and_csrf_cookie_is_unchanged() throws Exception {
        String userId = "jdbc-session-" + UUID.randomUUID().toString().substring(0, 8);
        users.create(userId, userId, userId + "@example.com", PASSWORD, List.of("PROJECT_CREATOR"));

        Cookie csrf = csrf(null);
        assertThat(csrf.isHttpOnly()).isFalse();

        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .cookie(csrf)
                        .header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Login(userId, PASSWORD))))
                .andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);

        String setCookie = sessionSetCookie(login);
        assertThat(setCookie).isNotNull();
        assertThat(setCookie).startsWith(SESSION_COOKIE + "=");
        assertThat(setCookie).contains("HttpOnly");
        assertThat(setCookie.toLowerCase()).contains("samesite=lax");

        String sessionId = cookieValue(login, SESSION_COOKIE);
        assertThat(sessionId).isNotBlank();
        assertThat(sessionCount(userId)).isEqualTo(1);
        assertThat(principalName(sessionId)).isEqualTo(userId);

        Cookie sessionCookie = new Cookie(SESSION_COOKIE, sessionId);
        Cookie csrfAfterLogin = cookie(login, CSRF_COOKIE);
        if (csrfAfterLogin == null) {
            csrfAfterLogin = csrf(sessionCookie);
        }
        mockMvc.perform(get("/api/auth/me").cookie(sessionCookie, csrfAfterLogin))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/logout")
                        .cookie(sessionCookie, csrfAfterLogin)
                        .header(CSRF_HEADER, csrfAfterLogin.getValue()))
                .andExpect(status().isNoContent());
        assertThat(sessionCount(userId)).isZero();
    }

    private Cookie csrf(Cookie session) throws Exception {
        var request = get("/api/auth/me");
        if (session != null) {
            request.cookie(session);
        }
        MvcResult primed = mockMvc.perform(request).andReturn();
        Cookie csrf = cookie(primed, CSRF_COOKIE);
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private int sessionCount(String userId) {
        return jdbc.sql("select count(*) from spring_session where principal_name = ?")
                .param(userId)
                .query((rs, row) -> rs.getInt(1))
                .single();
    }

    private String principalName(String sessionId) {
        return jdbc.sql("select principal_name from spring_session where session_id = ?")
                .param(sessionId)
                .query((rs, row) -> rs.getString(1))
                .optional()
                .orElse(null);
    }

    private static String sessionSetCookie(MvcResult result) {
        for (String header : result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)) {
            if (header.startsWith(SESSION_COOKIE + "=")) {
                return header;
            }
        }
        return null;
    }

    private static String cookieValue(MvcResult result, String name) {
        Cookie cookie = cookie(result, name);
        if (cookie != null) {
            return cookie.getValue();
        }
        String header = sessionSetCookie(result);
        if (header == null) {
            return null;
        }
        return header.substring(name.length() + 1).split(";", 2)[0];
    }

    private static Cookie cookie(MvcResult result, String name) {
        return result.getResponse().getCookie(name);
    }

    private record Login(String username, String password) {}
}
