package wprebuild.app.web.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Objects;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;
import wprebuild.app.access.UserAccount;

/**
 * Establishes the browser session used by password login and OIDC: principal is the user id string
 * ({@code Authentication.getName()}) and authorities are the raw app-role names. Spring Session
 * JDBC indexes the principal from the stored {@code SecurityContext}.
 */
@Component
public class SessionLogin {

    private final SecurityContextRepository securityContexts = new HttpSessionSecurityContextRepository();

    public void establish(UserAccount account, HttpServletRequest request, HttpServletResponse response) {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(response, "response");
        // A session id from before authentication must not survive the login.
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        List<GrantedAuthority> authorities = account.appRoles().stream()
                .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                .toList();
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(account.userId().value(), null, authorities);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContexts.saveContext(context, request, response);
        HttpSession session = request.getSession(false);
        if (session == null) {
            throw new IllegalStateException("session missing after saveContext");
        }
    }
}
