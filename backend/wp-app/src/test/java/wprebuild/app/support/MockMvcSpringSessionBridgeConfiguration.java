package wprebuild.app.support;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Keeps existing MockMvc tests that pass {@link MockHttpSession} working after Spring Session JDBC
 * replaced the servlet session. Production requests use cookies and never hit this bridge.
 *
 * <p>GateGuard facts: callers are {@code DatabaseTest} {@code @Import} and MockMvc filter chain;
 * this is the only MockMvc session bridge; it maps MockHttpSession ↔ {@code JSESSIONID}. User
 * instruction: 完成 P10-05.
 */
@TestConfiguration(proxyBeanMethods = false)
public class MockMvcSpringSessionBridgeConfiguration {

    static final String COOKIE = "JSESSIONID";

    private static final Map<HttpSession, String> IDS = Collections.synchronizedMap(new WeakHashMap<>());

    @Bean
    FilterRegistrationBean<CookieBridgeFilter> mockMvcSessionCookieBridge() {
        FilterRegistrationBean<CookieBridgeFilter> registration =
                new FilterRegistrationBean<>(new CookieBridgeFilter());
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER - 1);
        return registration;
    }

    @Bean
    FilterRegistrationBean<AttributeBridgeFilter> mockMvcSessionAttributeBridge() {
        FilterRegistrationBean<AttributeBridgeFilter> registration =
                new FilterRegistrationBean<>(new AttributeBridgeFilter());
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER + 1);
        return registration;
    }

    static final class CookieBridgeFilter extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            MockHttpServletRequest mock = unwrap(request);
            MockHttpSession mockSession = mockSession(mock);
            if (mockSession != null && !mockSession.isInvalid()) {
                putCookie(mock, IDS.getOrDefault(mockSession, mockSession.getId()));
            }
            chain.doFilter(request, response);
            String issued = setCookieValue(response);
            if (issued == null) {
                return;
            }
            if (expired(setCookieHeader(response))) {
                if (mockSession != null && !mockSession.isInvalid()) {
                    mockSession.invalidate();
                }
                if (mockSession != null) {
                    IDS.remove(mockSession);
                }
                return;
            }
            if (mockSession != null) {
                IDS.put(mockSession, issued);
                return;
            }
            if (mock != null && mock.getSession(false) == null) {
                mock.setSession(new MockHttpSession(mock.getServletContext(), issued));
            }
        }
    }

    static final class AttributeBridgeFilter extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            MockHttpSession mockSession = mockSession(unwrap(request));
            if (mockSession != null && !mockSession.isInvalid() && hasSecurityContext(mockSession)) {
                copyMissing(mockSession, request.getSession(true));
            }
            try {
                chain.doFilter(request, response);
            } finally {
                if (mockSession == null || mockSession.isInvalid()) {
                    return;
                }
                HttpSession spring = request.getSession(false);
                if (spring == null) {
                    // CSRF priming and other unauthenticated calls do not create a JDBC session.
                    return;
                }
                copyMissing(spring, mockSession);
                IDS.put(mockSession, spring.getId());
            }
        }
    }

    private static boolean hasSecurityContext(HttpSession session) {
        return session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null;
    }

    private static void copyMissing(HttpSession from, HttpSession to) {
        for (String name : Collections.list(from.getAttributeNames())) {
            if (to.getAttribute(name) == null) {
                to.setAttribute(name, from.getAttribute(name));
            }
        }
    }

    private static MockHttpServletRequest unwrap(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            current = wrapper.getRequest();
        }
        return current instanceof MockHttpServletRequest mock ? mock : null;
    }

    private static MockHttpSession mockSession(MockHttpServletRequest mock) {
        if (mock == null) {
            return null;
        }
        HttpSession session = mock.getSession(false);
        return session instanceof MockHttpSession mockSession ? mockSession : null;
    }

    private static void putCookie(MockHttpServletRequest mock, String sessionId) {
        List<Cookie> cookies = new ArrayList<>();
        Cookie[] existing = mock.getCookies();
        if (existing != null) {
            for (Cookie cookie : existing) {
                if (!COOKIE.equals(cookie.getName())) {
                    cookies.add(cookie);
                }
            }
        }
        cookies.add(new Cookie(COOKIE, sessionId));
        mock.setCookies(cookies.toArray(Cookie[]::new));
    }

    private static String setCookieHeader(HttpServletResponse response) {
        for (String header : response.getHeaders(HttpHeaders.SET_COOKIE)) {
            if (header.startsWith(COOKIE + "=")) {
                return header;
            }
        }
        return null;
    }

    private static String setCookieValue(HttpServletResponse response) {
        String header = setCookieHeader(response);
        if (header == null) {
            return null;
        }
        return header.substring(COOKIE.length() + 1).split(";", 2)[0];
    }

    private static boolean expired(String header) {
        if (header == null) {
            return false;
        }
        return header.toLowerCase().contains("max-age=0");
    }
}
