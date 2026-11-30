package com.nforceone.sync.integration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

/**
 * Lets Project Status (a server, not a person) call a few Sync endpoints with the shared integration secret, inside
 * Spring Security: a request that carries the right {@code X-Integration-Key} is authenticated as the machine caller
 * {@code ROLE_STATUS_APP}; anything else is left unauthenticated and the security chain answers 401 before any controller
 * runs. It is the same secret as the SSO signing key (STATUS_APP_SSO_SECRET / SSO_SHARED_SECRET).
 *
 * <p>Only the paths listed in {@link #PATHS} are looked at, so the key opens nothing else. A secret that is missing or
 * shorter than 32 characters switches the integration off (nobody can authenticate), exactly as for single sign-on.
 *
 * <p>Not a {@code @Component}: declared as a bean in SecurityConfig so it only runs inside the security chain.
 */
public class StatusAppKeyFilter extends OncePerRequestFilter {

    /** The authority this filter grants. Endpoints require it with {@code hasRole("STATUS_APP")}. */
    public static final String ROLE = "ROLE_STATUS_APP";
    public static final String HEADER = "X-Integration-Key";
    /**
     * Exact paths this filter authenticates (compared with the request path only: no prefix, no trailing slash, no case folding;
     * a query string is not part of the path and a {@code ;} suffix is already refused by the firewall). The two older
     * endpoints (users, projects) check the key in their controller.
     */
    static final Set<String> PATHS = Set.of(
            "/api/integration/status-app/holidays",
            "/api/integration/status-app/poc-eligibility");

    private final byte[] secret;

    public StatusAppKeyFilter(String secret) {
        this.secret = secret != null && secret.length() >= 32 ? secret.getBytes(StandardCharsets.UTF_8) : null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        if (secret != null && presented != null
                && MessageDigest.isEqual(secret, presented.getBytes(StandardCharsets.UTF_8))) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    "status-app", null, List.of(new SimpleGrantedAuthority(ROLE))));
        }
        chain.doFilter(request, response);
    }
}
