package com.nforceone.sync.integration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Whether the Project Status connection is switched on in this process: an address AND a secret of at least 32 characters
 * ({@code app.integration.status-app.url} / {@code .secret}). Until both are set nothing about Project Status is offered:
 * the launch endpoint answers "not configured" and the left menu hides its section (the {@code statusAppConfigured}
 * capability sent with the signed-in user). One definition, used by both, so they cannot disagree.
 */
@Component
public class StatusAppSettings {

    /** The same minimum as the single sign-on signing key and the integration key filter. */
    static final int MIN_SECRET_LENGTH = 32;

    private final boolean configured;

    public StatusAppSettings(@Value("${app.integration.status-app.url:}") String url,
                             @Value("${app.integration.status-app.secret:}") String secret) {
        this.configured = isConfigured(url, secret);
    }

    public boolean configured() {
        return configured;
    }

    /** Pure rule: a non-blank address and a secret of at least 32 characters. */
    public static boolean isConfigured(String url, String secret) {
        return url != null && !url.isBlank() && secret != null && secret.length() >= MIN_SECRET_LENGTH;
    }
}
