package com.nforceone.sync.statusreport;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Status Report POC settings, bound from {@code app.status-report-poc.*}.
 *
 * <p><b>{@code enforced}</b> — the STATUS_REPORT_POC_ENFORCED switch, fed from the environment variable of that name
 * ({@code app.status-report-poc.enforced: ${STATUS_REPORT_POC_ENFORCED:false}} in application.yml). Default FALSE.
 * Off: the Status Report menu keeps today's per-role visibility and nothing else changes. On: the menu, and later the
 * status-app's gate on who may file, follow the project's POC. It is read per process, with no database table behind it, so
 * turn it on only in an environment the team has agreed on: another backend sharing the same database will not see it.
 *
 * <p>The daily re-check's own switch, {@code app.status-report-poc.sweep.enabled}, is read separately (a
 * {@code @ConditionalOnProperty} on PocValiditySweep); unknown keys under this prefix are ignored by the binding.
 */
@ConfigurationProperties(prefix = "app.status-report-poc")
public class StatusReportPocProperties {

    /** Whether POC enforcement is on. False unless STATUS_REPORT_POC_ENFORCED says otherwise. */
    private boolean enforced = false;

    public boolean isEnforced() {
        return enforced;
    }

    public void setEnforced(boolean enforced) {
        this.enforced = enforced;
    }
}
