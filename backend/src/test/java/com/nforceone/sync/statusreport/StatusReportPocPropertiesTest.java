package com.nforceone.sync.statusreport;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The STATUS_REPORT_POC_ENFORCED flag: one bean, default off, fed from the environment variable of that name. */
class StatusReportPocPropertiesTest {

    ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(StatusReportPocConfig.class);

    @Test
    void itIsOffByDefaultAndThereIsExactlyOneBean() {
        runner.run(ctx -> {
            assertEquals(1, ctx.getBeansOfType(StatusReportPocProperties.class).size());
            assertFalse(ctx.getBean(StatusReportPocProperties.class).isEnforced());
        });
    }

    @Test
    void thePropertyTurnsItOn() {
        runner.withPropertyValues("app.status-report-poc.enforced=true")
                .run(ctx -> assertTrue(ctx.getBean(StatusReportPocProperties.class).isEnforced()));
    }

    @Test
    void theSweepSwitchUnderTheSamePrefixDoesNotBreakTheBinding() {
        runner.withPropertyValues("app.status-report-poc.sweep.enabled=false", "app.status-report-poc.enforced=false")
                .run(ctx -> assertFalse(ctx.getBean(StatusReportPocProperties.class).isEnforced()));
    }

    @Test
    void theEnvironmentVariableStatusReportPocEnforcedIsWhatApplicationYmlReads() throws Exception {
        String yml = new String(new ClassPathResource("application.yml").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(yml.contains("enforced: ${STATUS_REPORT_POC_ENFORCED:false}"), "application.yml must map the variable, defaulting to false");

        // the same placeholder, resolved against a real-environment-style source, turns the bean on
        new ApplicationContextRunner().withUserConfiguration(StatusReportPocConfig.class)
                .withInitializer(ctx -> TestPropertyValues.of("STATUS_REPORT_POC_ENFORCED=true")
                        .applyTo(ctx.getEnvironment(), TestPropertyValues.Type.SYSTEM_ENVIRONMENT))
                .withPropertyValues("app.status-report-poc.enforced=${STATUS_REPORT_POC_ENFORCED:false}")
                .run(ctx -> assertTrue(ctx.getBean(StatusReportPocProperties.class).isEnforced()));
        new ApplicationContextRunner().withUserConfiguration(StatusReportPocConfig.class)
                .withPropertyValues("app.status-report-poc.enforced=${STATUS_REPORT_POC_ENFORCED:false}")
                .run(ctx -> assertFalse(ctx.getBean(StatusReportPocProperties.class).isEnforced()));
    }
}
