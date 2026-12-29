package com.nforceone.sync.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.function.Predicate;

// Not @Component — declared as @Bean in SecurityConfig to prevent Spring Boot
// from auto-registering it at the servlet level (outside the security chain).
public class JwtFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    /** SYNC-932: is this e-mail still an active, non-deleted account right now? A signed token alone proves who the caller was at login, not that they are still allowed in. */
    private final Predicate<String> accountIsActive;

    /** Token checks only (no account lookup) — for tests that build the filter by hand. */
    public JwtFilter(JwtService jwtService) {
        this(jwtService, email -> true);
    }

    public JwtFilter(JwtService jwtService, Predicate<String> accountIsActive) {
        this.jwtService = jwtService;
        this.accountIsActive = accountIsActive;
    }

    // The public health probe never needs a token. Skipping it entirely means no Authorization
    // header (or a stale/invalid/must-change-password one) can make this filter answer for it.
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return "/actuator/health".equals(uri) || uri.startsWith("/actuator/health/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = header.substring(7);
        try {
            Claims claims = jwtService.validateToken(token);
            String email = claims.getSubject();
            String role  = claims.get("role", String.class);

            // SYNC-932: a deactivated or deleted user keeps a token that is still validly signed and unexpired. Treat it exactly like an
            // invalid one: no authentication is set, so Spring Security answers 401 and the app signs the person out.
            if (!accountIsActive.test(email)) {
                SecurityContextHolder.clearContext();
                filterChain.doFilter(request, response);
                return;
            }

            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    email,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + role))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);

            // Enforce password change: if mustChangePassword is set in the JWT,
            // block all requests except the change-password endpoint itself.
            Boolean mustChange = claims.get("mustChangePassword", Boolean.class);
            String uri = request.getRequestURI();
            boolean isAllowedWhileMustChange =
                    "/api/auth/change-password".equals(uri) ||
                    "/api/auth/me".equals(uri);
            if (Boolean.TRUE.equals(mustChange) && !isAllowedWhileMustChange) {
                response.setContentType("application/json");
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.getWriter().write(
                        "{\"error\":\"Password change required before continuing\"}");
                return;
            }

        } catch (JwtException | IllegalArgumentException e) {
            // Invalid or expired token — clear context and pass through unauthenticated.
            // Spring Security's access rules will reject the request downstream.
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }
}
