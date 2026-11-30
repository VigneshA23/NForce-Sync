package com.nforceone.sync.integration;

import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Step 1 is inert until the integration is configured: with no address or no (or a short) secret, the launch endpoint says
 * "not configured" without looking at the caller or the database, so nothing about Project Status is offered.
 */
class StatusAppLaunchInertTest {

    private static final String LONG = "unit-test-sso-secret-0123456789abcdef";

    private void assertNotConfigured(String url, String secret) {
        AppUserRepository users = mock(AppUserRepository.class);
        StatusAppSsoController c = new StatusAppSsoController(users, mock(ProjectRepository.class),
                mock(AllocationRepository.class), mock(com.nforceone.sync.statusreport.PocCapabilityService.class), url, secret, true);
        assertEquals(Map.of("configured", false), c.launch("status"));
        verifyNoInteractions(users);
    }

    @Test
    void noAddressMeansNotConfigured() {
        assertNotConfigured("", LONG);
        assertNotConfigured(null, LONG);
        assertNotConfigured("   ", LONG);
    }

    @Test
    void noOrAShortSecretMeansNotConfigured() {
        assertNotConfigured("http://status.example.test", "");
        assertNotConfigured("http://status.example.test", null);
        assertNotConfigured("http://status.example.test", "0123456789abcdef0123456789abcde"); // 31 characters
    }
}
