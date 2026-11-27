package com.nforceone.sync.statusreport;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Runs {@link PocValiditySweep} once when the application has finished starting, to catch up after downtime (the daily run at
 * 00:05 may have been missed). A separate bean from the sweep itself so that anything that builds the sweep by hand — the
 * database-backed tests — never triggers a run at startup. Behind the same property: {@code app.status-report-poc.sweep.enabled}.
 */
@Component
@ConditionalOnProperty(name = PocValiditySweep.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
public class PocValiditySweepStartup {

    private final PocValiditySweep sweep;

    public PocValiditySweepStartup(PocValiditySweep sweep) {
        this.sweep = sweep;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        sweep.run("startup");
    }
}
