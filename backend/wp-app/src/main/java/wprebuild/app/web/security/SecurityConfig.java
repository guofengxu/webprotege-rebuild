package wprebuild.app.web.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.session.SessionManagementFilter;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.json.JsonMapper;
import wprebuild.app.access.AccessTokenService;
import wprebuild.app.access.ApiKeyService;
import wprebuild.app.access.UserService;
import wprebuild.app.web.ApiProblems;

/**
 * Session login for {@code /api/**}. {@code spa()} installs the handler that accepts the raw cookie value;
 * the repository is set afterwards so the cookie path is {@code /} and HttpOnly stays false.
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties({CorsProperties.class, SecurityProperties.class, OidcProperties.class})
public class SecurityConfig {

    @Bean
    CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookiePath("/");
        return repository;
    }

    /**
     * Spring Session defaults to cookie name {@code SESSION}. Pin {@code JSESSIONID} so MockMvc (no
     * embedded server) and the real servlet container match {@code server.servlet.session.cookie}.
     */
    @Bean
    DefaultCookieSerializer cookieSerializer() {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName("JSESSIONID");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setSameSite("Lax");
        serializer.setCookiePath("/");
        serializer.setUseBase64Encoding(false);
        return serializer;
    }

    @Bean
    DeletedAccountFilter deletedAccountFilter(UserService users, JsonMapper json, SecurityProperties properties) {
        return new DeletedAccountFilter(users, json, properties);
    }

    /**
     * After {@link SessionRepositoryFilter} ({@code Integer.MIN_VALUE + 50}) so JDBC session attributes
     * are already loaded. Cluster routing stays earlier at {@code Integer.MIN_VALUE + 40}.
     */
    @Bean
    FilterRegistrationBean<CorruptSessionFilter> corruptSessionFilter(JsonMapper json) {
        FilterRegistrationBean<CorruptSessionFilter> registration =
                new FilterRegistrationBean<>(new CorruptSessionFilter(json));
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER + 2);
        return registration;
    }

    /** Keeps the filter off the servlet chain; {@link #apiSecurity} installs it in the security chain only. */
    @Bean
    FilterRegistrationBean<DeletedAccountFilter> deletedAccountFilterRegistration(DeletedAccountFilter filter) {
        FilterRegistrationBean<DeletedAccountFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    DeletedUserSessionListener deletedUserSessionListener(
            FindByIndexNameSessionRepository<? extends Session> sessions, DeletedAccountFilter deletedAccounts) {
        return new DeletedUserSessionListener(sessions, deletedAccounts);
    }

    @Bean
    @Order(0)
    SecurityFilterChain apiSecurity(
            HttpSecurity http,
            CookieCsrfTokenRepository csrfTokens,
            CorsProperties cors,
            JsonMapper json,
            ApiKeyService apiKeys,
            AccessTokenService accessTokens,
            UserService users,
            DeletedAccountFilter deletedAccounts)
            throws Exception {
        http.securityMatcher("/api/**")
                .cors(config -> config.configurationSource(corsConfiguration(cors)))
                .authorizeHttpRequests(auth -> auth.requestMatchers(
                                HttpMethod.POST, "/api/auth/login", "/api/auth/tokens", "/api/auth/tokens/refresh")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/providers")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                // ADR-010: a bearer token or API key is not a browser form field. The token posts carry the secret
                // in JSON, so a mobile client can call them without a CSRF cookie.
                .csrf(csrf -> csrf.spa()
                        .csrfTokenRepository(csrfTokens)
                        .ignoringRequestMatchers(
                                ApiKeyAuthenticationFilter::carriesApiKey,
                                BearerTokenAuthenticationFilter::carriesBearer)
                        .ignoringRequestMatchers(
                                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/auth/tokens"),
                                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/auth/tokens/refresh")))
                .addFilterAfter(deletedAccounts, SecurityContextHolderFilter.class)
                // After session management: a non-transient token here would be saved and outlive revoke.
                // Bearer runs last so an Authorization header is not replaced by a session or an API key.
                .addFilterAfter(new ApiKeyAuthenticationFilter(apiKeys, users), SessionManagementFilter.class)
                .addFilterAfter(
                        new BearerTokenAuthenticationFilter(accessTokens, users), ApiKeyAuthenticationFilter.class)
                .addFilterAfter(new ApiKeyCapabilityFilter(json), BearerTokenAuthenticationFilter.class)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new ProblemDetailEntryPoint(json))
                        .accessDeniedHandler(new ProblemDetailAccessDenied(json)))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    /**
     * MCP Streamable HTTP ({@code /mcp}). API keys only: session cookies and bearer tokens are ignored on this
     * chain so a browser session cannot call tools. {@code Origin}, when present, must be in
     * {@link CorsProperties}.
     */
    @Bean
    @Order(1)
    SecurityFilterChain mcpSecurity(
            HttpSecurity http, CorsProperties cors, JsonMapper json, ApiKeyService apiKeys, UserService users)
            throws Exception {
        http.securityMatcher("/mcp", "/mcp/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .addFilterAfter(new McpOriginFilter(cors), SessionManagementFilter.class)
                .addFilterAfter(new ApiKeyAuthenticationFilter(apiKeys, users), McpOriginFilter.class)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new ProblemDetailEntryPoint(json))
                        .accessDeniedHandler(new ProblemDetailAccessDenied(json)))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    /**
     * OIDC authorization-code endpoints. Registered only when {@code wp.oidc.enabled=true}; client
     * registrations come from {@code spring.security.oauth2.client.*}. Success replaces the OAuth2
     * token with the same session shape as password login.
     */
    @Bean
    @Order(2)
    @ConditionalOnProperty(prefix = "wp.oidc", name = "enabled", havingValue = "true")
    SecurityFilterChain oidcLogin(
            HttpSecurity http, OidcLoginSuccessHandler successHandler, OidcLoginFailureHandler failureHandler)
            throws Exception {
        http.securityMatcher("/oauth2/**", "/login/oauth2/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .csrf(AbstractHttpConfigurer::disable)
                .oauth2Login(oauth2 -> oauth2.successHandler(successHandler).failureHandler(failureHandler))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    /**
     * Actuator: health probes are anonymous; metrics require {@code SYSTEM_ADMIN}; everything else is
     * denied (P10-10 / ADR-017 §8). Ordered before {@link #staticContent}.
     */
    @Bean
    @Order(3)
    SecurityFilterChain actuatorSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/actuator/**")
                .authorizeHttpRequests(auth -> auth.requestMatchers("/actuator/health", "/actuator/health/**")
                        .permitAll()
                        .requestMatchers("/actuator/metrics", "/actuator/metrics/**")
                        .hasAuthority("SYSTEM_ADMIN")
                        .anyRequest()
                        .denyAll())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.NEVER))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(cache -> cache.disable());
        return http.build();
    }

    /**
     * Pages outside {@code /api/**} are static GET. They stay anonymous, but they still need the default
     * clickjacking and content-type headers. Cache-Control is left to the resource handler so {@code index.html}
     * can be revalidated and hashed {@code assets/*} can be cached. Ordered after {@link #oidcLogin} (when
     * present) and {@link #mcpSecurity} so {@code /oauth2/**} and {@code /mcp} are not treated as anonymous
     * static content. Actuator is matched first by {@link #actuatorSecurity}.
     */
    @Bean
    @Order(4)
    SecurityFilterChain staticContent(HttpSecurity http) throws Exception {
        http.securityMatcher("/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .headers(headers -> headers.cacheControl(cache -> cache.disable()));
        return http.build();
    }

    /**
     * Not a bean: MVC already publishes a {@link CorsConfigurationSource}, and a second one makes injection
     * ambiguous. An empty allow-list still publishes a configuration so the processor rejects the preflight;
     * a missing configuration would let the request finish as 200 without CORS headers.
     */
    private static CorsConfigurationSource corsConfiguration(CorsProperties cors) {
        CorsConfiguration configuration = new CorsConfiguration();
        if (cors.allowedOrigins().isEmpty()) {
            configuration.setAllowedOrigins(List.of());
        } else {
            configuration.setAllowedOrigins(cors.allowedOrigins());
            configuration.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"));
            configuration.setAllowedHeaders(
                    List.of("Authorization", "Content-Type", "Accept", "X-XSRF-TOKEN", "X-API-Key"));
            configuration.setMaxAge(CorsProperties.preflightMaxAge());
        }
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    /** Stops Spring Boot from publishing a generated user and password. Login is the JSON endpoint. */
    @Bean
    UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("sign in through POST /api/auth/login");
        };
    }

    private static final class ProblemDetailEntryPoint implements AuthenticationEntryPoint {

        private final JsonMapper json;

        private ProblemDetailEntryPoint(JsonMapper json) {
            this.json = json;
        }

        @Override
        public void commence(
                HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
                throws IOException, ServletException {
            ApiProblems.write(response, ApiProblems.authenticationRequired(), json);
        }
    }

    private static final class ProblemDetailAccessDenied implements AccessDeniedHandler {

        private final JsonMapper json;

        private ProblemDetailAccessDenied(JsonMapper json) {
            this.json = json;
        }

        @Override
        public void handle(
                HttpServletRequest request, HttpServletResponse response, AccessDeniedException accessDeniedException)
                throws IOException, ServletException {
            ApiProblems.write(response, ApiProblems.accessDenied(), json);
        }
    }
}
