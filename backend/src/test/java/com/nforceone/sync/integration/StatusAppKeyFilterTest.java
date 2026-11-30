package com.nforceone.sync.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.*;

/** The machine-caller filter: only the right key, only on the listed path, and never with a weak or missing secret. */
class StatusAppKeyFilterTest {

    private static final String SECRET = "unit-test-sso-secret-0123456789abcdef"; // 32 characters
    private static final String HOLIDAYS = "/api/integration/status-app/holidays";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private Authentication run(StatusAppKeyFilter filter, String path, String key) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        if (key != null) req.addHeader(StatusAppKeyFilter.HEADER, key);
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void theRightKeyAuthenticatesAsTheMachineCaller() throws Exception {
        Authentication auth = run(new StatusAppKeyFilter(SECRET), HOLIDAYS, SECRET);
        assertNotNull(auth);
        assertEquals("status-app", auth.getName());
        assertTrue(auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(StatusAppKeyFilter.ROLE)));
    }

    @Test
    void noKeyAndAWrongKeyAuthenticateNobody() throws Exception {
        assertNull(run(new StatusAppKeyFilter(SECRET), HOLIDAYS, null));
        assertNull(run(new StatusAppKeyFilter(SECRET), HOLIDAYS, "not-the-key"));
        assertNull(run(new StatusAppKeyFilter(SECRET), HOLIDAYS, SECRET + "x"));
        assertNull(run(new StatusAppKeyFilter(SECRET), HOLIDAYS, ""));
    }

    @Test
    void aMissingOrShortSecretSwitchesTheIntegrationOff() throws Exception {
        // even an exactly matching header gets nothing when the secret is unset or weaker than single sign-on allows
        assertNull(run(new StatusAppKeyFilter(""), HOLIDAYS, ""));
        assertNull(run(new StatusAppKeyFilter(null), HOLIDAYS, "anything"));
        assertNull(run(new StatusAppKeyFilter("short-secret"), HOLIDAYS, "short-secret"));
    }

    @Test
    void thePocEligibilityPathIsListedAndMatchedExactly() throws Exception {
        String path = "/api/integration/status-app/poc-eligibility";
        StatusAppKeyFilter filter = new StatusAppKeyFilter(SECRET);
        assertNotNull(run(filter, path, SECRET));
        SecurityContextHolder.clearContext();
        assertNull(run(filter, path, "wrong"));
        assertNull(run(filter, path + "/", SECRET));
        assertNull(run(filter, path + "/extra", SECRET));
        assertNull(run(filter, path.toUpperCase(), SECRET));
        assertNull(run(new StatusAppKeyFilter(""), path, ""));
    }

    @Test
    void theKeyOpensNothingOutsideTheListedPath() throws Exception {
        StatusAppKeyFilter filter = new StatusAppKeyFilter(SECRET);
        assertNull(run(filter, "/api/auth/me", SECRET));
        assertNull(run(filter, "/api/admin/business-rules/holidays", SECRET));
        assertNull(run(filter, "/api/integration/status-app/holidays/extra", SECRET));
        assertNull(run(filter, "/api/integration/status-app/users", SECRET)); // that one checks the key in its own controller
    }
}
