package com.nforceone.sync.integration;

import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.ProjectRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/integration/status-app/users and /projects are open to the security chain (permitAll, because Project Status's
 * server has no user sign-in) and are protected ONLY by the shared key checked inside the controller. This pins that:
 * no key, a wrong key and a signed-in person without the key are all refused with 401 and never reach the data, the right
 * key gets the data, and a missing or too-short secret switches the endpoints off (401 even when a header is sent).
 *
 * Runs through the real security configuration with no database. Deliberately self-contained: it does not use the
 * key filter or the holiday endpoint test. The keys below are throw-away test values and are never put in a message.
 */
abstract class StatusAppUsersProjectsKeyBase {

    static final String[] URLS = {"/api/integration/status-app/users", "/api/integration/status-app/projects"};

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;
    @MockitoBean AppUserRepository userRepository;
    @MockitoBean ProjectRepository projectRepository;
    @MockitoBean AllocationRepository allocationRepository;
    @MockitoBean com.nforceone.sync.statusreport.PocCapabilityService pocCapabilityService; // the launch endpoint's filing rule
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    @BeforeEach
    void buildMockMvc() {
        // Only the real security chain, as in the running server (the auto-configured MockMvc would also register the JWT
        // filter as a plain servlet filter in an arbitrary order).
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
    }

    void assertNothingRead() {
        // SYNC-932: a signed-in caller's token is checked at most once per request for an active account by the JWT filter; the endpoint itself reads nothing.
        org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.atMost(URLS.length))
                .existsByEmailAndStatusAndDeletedAtIsNull(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoMoreInteractions(userRepository);
        verifyNoInteractions(projectRepository, allocationRepository);
    }
}

@WebMvcTest(controllers = StatusAppSsoController.class,
        properties = "app.integration.status-app.secret=unit-test-sso-secret-0123456789abcdef")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppUsersProjectsKeyTest extends StatusAppUsersProjectsKeyBase {

    private static final String KEY = "unit-test-sso-secret-0123456789abcdef";

    @Test
    void noKeyIsRefused() throws Exception {
        for (String url : URLS) {
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
        }
        assertNothingRead();
    }

    @Test
    void aWrongOrEmptyKeyIsRefused() throws Exception {
        for (String url : URLS) {
            mvc.perform(get(url).header("X-Integration-Key", KEY + "x")).andExpect(status().isUnauthorized());
            mvc.perform(get(url).header("X-Integration-Key", KEY.substring(1))).andExpect(status().isUnauthorized());
            mvc.perform(get(url).header("X-Integration-Key", "")).andExpect(status().isUnauthorized());
        }
        assertNothingRead();
    }

    @Test
    void aSignedInPersonWithoutTheKeyIsRefused() throws Exception {
        // a perfectly valid token for the most powerful role, but no integration key: the key is the only door here
        Claims claims = org.mockito.Mockito.mock(Claims.class);
        when(claims.getSubject()).thenReturn("superadmin@example.test");
        when(claims.get("role", String.class)).thenReturn("SUPERADMIN");
        when(jwtService.validateToken("a-valid-token")).thenReturn(claims);
        for (String url : URLS) {
            mvc.perform(get(url).header("Authorization", "Bearer a-valid-token")).andExpect(status().isUnauthorized());
        }
        assertNothingRead();
    }

    @Test
    void theRightKeyGetsTheData() throws Exception {
        // the mocked repositories return nothing, so the answer is an empty list: what matters is 200 and the JSON array
        for (String url : URLS) {
            mvc.perform(get(url).header("X-Integration-Key", KEY))
                    .andExpect(status().isOk())
                    .andExpect(content().json("[]", true));
        }
    }
}

/** A secret shorter than 32 characters leaves the integration switched off: even a header equal to it is refused. */
@WebMvcTest(controllers = StatusAppSsoController.class,
        properties = "app.integration.status-app.secret=0123456789abcdef0123456789abcde")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppUsersProjectsShortSecretTest extends StatusAppUsersProjectsKeyBase {

    private static final String SHORT = "0123456789abcdef0123456789abcde"; // 31 characters

    @Test
    void aTooShortSecretMeansNobodyGetsIn() throws Exception {
        for (String url : URLS) {
            mvc.perform(get(url).header("X-Integration-Key", SHORT)).andExpect(status().isUnauthorized());
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
        }
        assertNothingRead();
    }
}

/** No secret at all (the default when STATUS_APP_SSO_SECRET is not set): switched off too, whatever header is sent. */
@WebMvcTest(controllers = StatusAppSsoController.class, properties = "app.integration.status-app.secret=")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppUsersProjectsNoSecretTest extends StatusAppUsersProjectsKeyBase {

    @Test
    void anUnsetSecretMeansNobodyGetsIn() throws Exception {
        for (String url : URLS) {
            mvc.perform(get(url).header("X-Integration-Key", "")).andExpect(status().isUnauthorized());
            mvc.perform(get(url).header("X-Integration-Key", "anything-at-all")).andExpect(status().isUnauthorized());
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
        }
        assertNothingRead();
    }
}
