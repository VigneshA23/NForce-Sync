package com.nforceone.sync.auth;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** SYNC-932: a still-valid token must stop working the moment its account is deactivated or deleted. */
class JwtFilterActiveUserTest {

    private static final JwtService JWT = new JwtService("unit-test-secret-unit-test-secret-unit-test-secret-1234");

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private static String tokenFor(String email) {
        AppUser u = new AppUser();
        u.setEmail(email);
        u.setRole(AppUser.Role.EMPLOYEE);
        return JWT.generateToken(u);
    }

    private static boolean run(JwtFilter filter, String email) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/eod/1/submit");
        req.addHeader("Authorization", "Bearer " + tokenFor(email));
        AtomicBoolean chained = new AtomicBoolean();
        FilterChain chain = (r, s) -> chained.set(true);
        filter.doFilter(req, new MockHttpServletResponse(), chain);
        return chained.get();
    }

    @Test
    void activeAccountIsAuthenticated() throws Exception {
        assertEquals(true, run(new JwtFilter(JWT, e -> true), "a@example.test"));
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void deactivatedAccountIsLeftUnauthenticatedEvenWithAValidToken() throws Exception {
        assertEquals(true, run(new JwtFilter(JWT, e -> false), "a@example.test"));   // passed on, so Spring Security answers 401
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void theCheckIsMadeForTheTokenSubjectOnEveryRequest() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        JwtFilter f = new JwtFilter(JWT, e -> { calls.incrementAndGet(); return e.equals("a@example.test"); });
        run(f, "a@example.test");
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        SecurityContextHolder.clearContext();
        run(f, "b@example.test");
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertEquals(2, calls.get());
    }
}
