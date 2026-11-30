package com.nforceone.sync.integration;

import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.config.SecurityConfig;
import com.nforceone.sync.statusreport.PocEligibilityService;
import com.nforceone.sync.statusreport.PocEligibilityService.Eligibility;
import com.nforceone.sync.statusreport.PocEligibilityService.Reason;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/integration/status-app/poc-eligibility through the real security configuration (no database): only the machine
 * caller that holds the shared key gets an answer, every answer is 200 with exactly three fields and is never cached, and the
 * path is matched exactly. The decision logic itself is PocEligibilityServiceTest; here the service is a mock.
 */
abstract class StatusAppPocEligibilityBase {

    static final String PATH = "/api/integration/status-app/poc-eligibility";
    static final String QUERY = "?employeeCode=NF-00000002&email=poc@example.test&projectCode=ARENA";

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;
    @MockitoBean PocEligibilityService eligibility;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    @BeforeEach
    void buildMockMvc() {
        // Only the real security chain, as in the running server.
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
    }
}

@WebMvcTest(controllers = StatusAppPocEligibilityController.class,
        properties = "app.integration.status-app.secret=unit-test-sso-secret-0123456789abcdef")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppPocEligibilityEndpointTest extends StatusAppPocEligibilityBase {

    private static final String KEY = "unit-test-sso-secret-0123456789abcdef";

    // ------------------------------------------------------------------------------------------ who may ask

    @Test
    void noKeyIsRefusedAndNeverReachesTheService() throws Exception {
        mvc.perform(get(PATH + QUERY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }

    @Test
    void aWrongOrEmptyKeyIsRefused() throws Exception {
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", KEY.substring(1))).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", "")).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }

    @Test
    void aSignedInPersonIsNotEnough_whateverTheirRole() throws Exception {
        Claims claims = org.mockito.Mockito.mock(Claims.class);
        when(claims.getSubject()).thenReturn("superadmin@example.test");
        when(claims.get("role", String.class)).thenReturn("SUPERADMIN");
        when(jwtService.validateToken("a-valid-token")).thenReturn(claims);
        mvc.perform(get(PATH + QUERY).header("Authorization", "Bearer a-valid-token")).andExpect(status().isForbidden());
        verifyNoInteractions(eligibility);
    }

    // ------------------------------------------------------------------------------------------ the answer

    @Test
    void theRightKeyGetsExactlyThreeFields_withNoStoreAndTheQuestionPassedThrough() throws Exception {
        when(eligibility.check("NF-00000002", "poc@example.test", "ARENA")).thenReturn(new Eligibility(true, Reason.OK, true));
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                // strict: exactly these three fields, nothing else (no names, emails or ids)
                .andExpect(content().json("{\"allowed\":true,\"reason\":\"OK\",\"enforced\":true}", true));
        verify(eligibility).check("NF-00000002", "poc@example.test", "ARENA");
    }

    @Test
    void everyRefusalIsStillA200WithTheReason() throws Exception {
        for (Reason r : Reason.values()) {
            if (r == Reason.OK) continue;
            when(eligibility.check(any(), any(), any())).thenReturn(new Eligibility(false, r, false));
            mvc.perform(get(PATH + QUERY).header("X-Integration-Key", KEY))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", containsString("no-store")))
                    .andExpect(content().json("{\"allowed\":false,\"reason\":\"" + r.name() + "\",\"enforced\":false}", true));
        }
    }

    @Test
    void enforcedFollowsWhatTheServiceSays() throws Exception {
        when(eligibility.check(any(), any(), any())).thenReturn(new Eligibility(true, Reason.OK, false));
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", KEY))
                .andExpect(content().json("{\"allowed\":true,\"reason\":\"OK\",\"enforced\":false}", true));
    }

    @Test
    void eitherIdentityAloneIsEnough() throws Exception {
        when(eligibility.check(any(), any(), any())).thenReturn(new Eligibility(true, Reason.OK, false));
        mvc.perform(get(PATH + "?employeeCode=NF-00000002&projectCode=ARENA").header("X-Integration-Key", KEY)).andExpect(status().isOk());
        mvc.perform(get(PATH + "?email=poc@example.test&projectCode=ARENA").header("X-Integration-Key", KEY)).andExpect(status().isOk());
        verify(eligibility).check("NF-00000002", null, "ARENA");
        verify(eligibility).check(null, "poc@example.test", "ARENA");
    }

    // ------------------------------------------------------------------------------------------ an incomplete question

    @Test
    void aMissingProjectCodeIs400_andNothingIsEchoedBack() throws Exception {
        MvcResult r = mvc.perform(get(PATH + "?employeeCode=NF-00000002&email=poc@example.test").header("X-Integration-Key", KEY))
                .andExpect(status().isBadRequest()).andReturn();
        assertFalse(r.getResponse().getContentAsString().contains("poc@example.test"));
        assertFalse(r.getResponse().getContentAsString().contains("NF-00000002"));
        verifyNoInteractions(eligibility);
    }

    @Test
    void neitherEmployeeCodeNorEmailIs400_blankCountsAsMissing() throws Exception {
        mvc.perform(get(PATH + "?projectCode=ARENA").header("X-Integration-Key", KEY)).andExpect(status().isBadRequest());
        // .param(): a URL template would be re-encoded by MockMvc, so a literal blank is sent as a parameter value instead
        mvc.perform(get(PATH).param("projectCode", "ARENA").param("employeeCode", "").param("email", "   ")
                .header("X-Integration-Key", KEY)).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("X-Integration-Key", KEY)).andExpect(status().isBadRequest());
        verifyNoInteractions(eligibility);
    }

    @Test
    void aBlankButPresentProjectCodeIsAnAnswerNotAnError() throws Exception {
        when(eligibility.check("NF-00000002", null, "")).thenReturn(new Eligibility(false, Reason.UNKNOWN_PROJECT, false));
        mvc.perform(get(PATH + "?employeeCode=NF-00000002&projectCode=").header("X-Integration-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"allowed\":false,\"reason\":\"UNKNOWN_PROJECT\",\"enforced\":false}", true));
    }

    // ------------------------------------------------------------------------------------------ the path is matched exactly

    @Test
    void aTrailingSlashDoesNotMatchTheKeyOrTheRule() throws Exception {
        mvc.perform(get(PATH + "/" + QUERY).header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "//" + QUERY).header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }

    @Test
    void aSemicolonSuffixIsRefusedByTheFirewallBeforeAnythingElse() throws Exception {
        mvc.perform(get(PATH + ";jsessionid=ABC" + QUERY).header("X-Integration-Key", KEY)).andExpect(status().isBadRequest());
        verifyNoInteractions(eligibility);
    }

    @Test
    void aQueryStringDoesNotChangeTheMatch_theKeyIsStillRequired() throws Exception {
        mvc.perform(get(PATH + QUERY + "&extra=1")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY + "&extra=1").header("X-Integration-Key", KEY + "x")).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }

    @Test
    void anotherCaseOrASuffixIsNotThePath() throws Exception {
        mvc.perform(get(PATH.toUpperCase() + QUERY).header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + ".json" + QUERY).header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }
}

/** A secret shorter than 32 characters leaves the integration switched off: even a header equal to it is refused. */
@WebMvcTest(controllers = StatusAppPocEligibilityController.class,
        properties = "app.integration.status-app.secret=0123456789abcdef0123456789abcde")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppPocEligibilityShortSecretTest extends StatusAppPocEligibilityBase {

    @Test
    void aTooShortSecretMeansNobodyGetsAnAnswer() throws Exception {
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", "0123456789abcdef0123456789abcde")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }
}

/** No secret at all (the default): switched off too, whatever header is sent. */
@WebMvcTest(controllers = StatusAppPocEligibilityController.class, properties = "app.integration.status-app.secret=")
@Import(SecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class StatusAppPocEligibilityNoSecretTest extends StatusAppPocEligibilityBase {

    @Test
    void anUnsetSecretMeansNobodyGetsAnAnswer() throws Exception {
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", "")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY).header("X-Integration-Key", "anything-at-all")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + QUERY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(eligibility);
    }
}
