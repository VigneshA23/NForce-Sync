package com.nforceone.sync.integration;

import com.nforceone.sync.auth.JwtService;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.SecurityConfig;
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

import java.time.LocalDate;
import java.util.List;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Holiday Calendar endpoint for Project Status, through the real security configuration (no database needed):
 * it must refuse everyone except the machine caller that holds the shared integration key, and return only date and name.
 */
@WebMvcTest(controllers = StatusAppHolidayController.class,
        properties = "app.integration.status-app.secret=unit-test-sso-secret-0123456789abcdef")
@Import(SecurityConfig.class)
// MockMvc is built by hand below with ONLY the real security filter chain. The auto-configured one would also register the
// JwtFilter and StatusAppKeyFilter beans as plain servlet filters in an arbitrary order; in the running server the security
// chain runs first and those two run inside it.
@AutoConfigureMockMvc(addFilters = false)
class StatusAppHolidayEndpointTest {

    private static final String URL = "/api/integration/status-app/holidays";
    private static final String KEY = "unit-test-sso-secret-0123456789abcdef";

    @Autowired WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") Filter securityFilterChain;
    MockMvc mvc;
    @MockitoBean HolidayRepository holidays;
    @MockitoBean JwtService jwtService;
    @MockitoBean UserDetailsService userDetailsService;

    @BeforeEach
    void buildMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilterChain).build();
    }

    private Holiday holiday(String date, String name) {
        return Holiday.builder().id(7L).holidayDate(LocalDate.parse(date)).name(name).build();
    }

    @Test
    void anonymousCallersAreRefusedAndNeverReachTheData() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized()).andExpect(content().json("{\"error\":\"Unauthorized\"}"));
        verifyNoInteractions(holidays);
    }

    @Test
    void aWrongKeyIsRefused() throws Exception {
        mvc.perform(get(URL).header("X-Integration-Key", KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).header("X-Integration-Key", "")).andExpect(status().isUnauthorized());
        verifyNoInteractions(holidays);
    }

    @Test
    void aSignedInPersonIsNotEnough() throws Exception {
        // a perfectly valid employee token, no integration key: refused (403), the calendar is for the machine caller only
        Claims claims = org.mockito.Mockito.mock(Claims.class);
        when(claims.getSubject()).thenReturn("employee@example.test");
        when(claims.get("role", String.class)).thenReturn("SUPERADMIN");
        when(jwtService.validateToken("a-valid-token")).thenReturn(claims);
        mvc.perform(get(URL).header("Authorization", "Bearer a-valid-token")).andExpect(status().isForbidden());
        verifyNoInteractions(holidays);
    }

    @Test
    void theRightKeyGetsOnlyDateAndName() throws Exception {
        when(holidays.findAllByOrderByHolidayDateAsc()).thenReturn(List.of(
                holiday("2026-12-25", "Christmas"), holiday("2027-01-26", "Republic Day")));
        mvc.perform(get(URL).header("X-Integration-Key", KEY))
                .andExpect(status().isOk())
                // strict: exactly these two fields, no id and no timestamps
                .andExpect(content().json("[{\"date\":\"2026-12-25\",\"name\":\"Christmas\"},{\"date\":\"2027-01-26\",\"name\":\"Republic Day\"}]", true));
    }

    @Test
    void theKeyOpensNothingElse() throws Exception {
        mvc.perform(get("/api/auth/me").header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/business-rules/holidays").header("X-Integration-Key", KEY)).andExpect(status().isUnauthorized());
    }
}
