package com.nforceone.sync.statusreport;

import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The daily re-check with its collaborators mocked: what it asks for, in what order, per-project isolation, and how it is
 * scheduled and switched off. The real clearing (the SQL, the audit rows, the notices) is the database-backed tests'.
 */
class PocValiditySweepTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    ProjectRepository projects = mock(ProjectRepository.class);
    PocAutoClearer clearer = mock(PocAutoClearer.class);
    PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    // 00:30 IST on the 25th = 19:00 UTC on the 24th: only a business-zone "today" gives the 25th
    BusinessClock clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(Instant.parse("2026-11-24T19:00:00Z"), ZoneOffset.UTC));
    PocValiditySweep sweep = new PocValiditySweep(projects, clearer, clock, tx);

    @Test
    void reChecksEveryProjectThatHasAPocInAscendingIdOrderAndCountsTheCleared() {
        when(projects.findProjectIdsWithPoc()).thenReturn(List.of(3L, 5L, 9L));
        when(clearer.revalidate(5L, TODAY)).thenReturn(true);

        assertEquals(1, sweep.sweep(TODAY));

        var order = inOrder(clearer);
        order.verify(clearer).revalidate(3L, TODAY);
        order.verify(clearer).revalidate(5L, TODAY);
        order.verify(clearer).revalidate(9L, TODAY);
    }

    @Test
    void eachProjectGetsItsOwnNewTransaction() {
        when(projects.findProjectIdsWithPoc()).thenReturn(List.of(3L, 5L));
        sweep.sweep(TODAY);
        ArgumentCaptor<TransactionDefinition> captor = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(tx, times(2)).getTransaction(captor.capture());
        for (TransactionDefinition d : captor.getAllValues()) {
            assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, d.getPropagationBehavior());
        }
    }

    @Test
    void oneProjectFailingDoesNotStopTheOthers() {
        when(projects.findProjectIdsWithPoc()).thenReturn(List.of(3L, 5L, 9L));
        when(clearer.revalidate(3L, TODAY)).thenThrow(new IllegalStateException("boom"));
        when(clearer.revalidate(9L, TODAY)).thenReturn(true);

        assertEquals(1, sweep.sweep(TODAY));

        verify(clearer).revalidate(5L, TODAY);
        verify(clearer).revalidate(9L, TODAY);
    }

    @Test
    void runUsesTheBusinessDayNotTheJvmDayAndNeverThrows() {
        when(projects.findProjectIdsWithPoc()).thenReturn(List.of(3L));
        sweep.run("daily");
        verify(clearer).revalidate(3L, TODAY);                       // the 25th, although it is still the 24th in UTC

        when(projects.findProjectIdsWithPoc()).thenThrow(new IllegalStateException("database down"));
        assertDoesNotThrow(() -> sweep.run("startup"));
    }

    @Test
    void aProjectWithNoPocIsNeverAskedAbout() {
        when(projects.findProjectIdsWithPoc()).thenReturn(List.of());
        assertEquals(0, sweep.sweep(TODAY));
        verify(clearer, times(0)).revalidate(anyLong(), org.mockito.ArgumentMatchers.any());
    }

    // ------------------------------------------------------------------ how it is scheduled and switched off

    @Test
    void itRunsAtFiveMinutesPastMidnightInTheBusinessZoneProperty() throws Exception {
        Scheduled scheduled = PocValiditySweep.class.getMethod("daily").getAnnotation(Scheduled.class);
        assertNotNull(scheduled);
        assertEquals("0 5 0 * * *", scheduled.cron());
        assertTrue(scheduled.zone().startsWith("${app.business-zone:"), "the zone must come from the same property BusinessClock reads");
        assertTrue(scheduled.zone().contains(BusinessClock.DEFAULT_ZONE));
    }

    @Test
    void theBusinessZonePropertyNameIsTheOneBusinessClockReads() throws Exception {
        // BusinessClock's constructor parameter is annotated with the property it reads; if that is renamed this must follow
        var ctor = BusinessClock.class.getConstructor(String.class);
        var value = ctor.getParameters()[0].getAnnotation(org.springframework.beans.factory.annotation.Value.class);
        assertNotNull(value);
        assertTrue(value.value().startsWith("${app.business-zone:"));
    }

    @Test
    void bothBeansAreBehindTheEnabledPropertyWhichDefaultsToOn() {
        for (Class<?> c : List.of(PocValiditySweep.class, PocValiditySweepStartup.class)) {
            ConditionalOnProperty cond = c.getAnnotation(ConditionalOnProperty.class);
            assertNotNull(cond, c.getSimpleName());
            assertEquals("app.status-report-poc.sweep.enabled", cond.name()[0]);
            assertEquals("true", cond.havingValue());
            assertTrue(cond.matchIfMissing());
        }
    }

    @Test
    void theSwitchReallyRemovesTheBeans() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(ProjectRepository.class, () -> projects)
                .withBean(PocAutoClearer.class, () -> clearer)
                .withBean(BusinessClock.class, () -> clock)
                .withBean(PlatformTransactionManager.class, () -> tx)
                .withUserConfiguration(PocValiditySweep.class, PocValiditySweepStartup.class);

        runner.run(ctx -> {                                          // property absent: on by default
            assertEquals(1, ctx.getBeansOfType(PocValiditySweep.class).size());
            assertEquals(1, ctx.getBeansOfType(PocValiditySweepStartup.class).size());
        });
        runner.withPropertyValues("app.status-report-poc.sweep.enabled=true")
                .run(ctx -> assertEquals(1, ctx.getBeansOfType(PocValiditySweep.class).size()));
        runner.withPropertyValues("app.status-report-poc.sweep.enabled=false").run(ctx -> {
            assertEquals(0, ctx.getBeansOfType(PocValiditySweep.class).size());
            assertEquals(0, ctx.getBeansOfType(PocValiditySweepStartup.class).size());
        });
    }

    /** What to put in cmd before start-backend.bat: the property as an environment variable. */
    @Test
    void theEnvironmentVariableAppStatusReportPocSweepEnabledSetToFalseSwitchesItOff() {
        new ApplicationContextRunner()
                .withBean(ProjectRepository.class, () -> projects)
                .withBean(PocAutoClearer.class, () -> clearer)
                .withBean(BusinessClock.class, () -> clock)
                .withBean(PlatformTransactionManager.class, () -> tx)
                .withInitializer(ctx -> org.springframework.boot.test.util.TestPropertyValues
                        .of("APP_STATUS_REPORT_POC_SWEEP_ENABLED=false")
                        .applyTo(ctx.getEnvironment(), org.springframework.boot.test.util.TestPropertyValues.Type.SYSTEM_ENVIRONMENT))
                .withUserConfiguration(PocValiditySweep.class, PocValiditySweepStartup.class)
                .run(ctx -> {
                    assertEquals(0, ctx.getBeansOfType(PocValiditySweep.class).size());
                    assertEquals(0, ctx.getBeansOfType(PocValiditySweepStartup.class).size());
                });
    }

    @Test
    void theStartupCatchUpRunsOnApplicationReadyAndNothingElseDoes() throws Exception {
        EventListener listener = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                PocValiditySweepStartup.class.getMethod("onReady"), EventListener.class);
        assertNotNull(listener);
        assertEquals(List.of(ApplicationReadyEvent.class), List.of(listener.classes()));

        PocValiditySweep mockSweep = mock(PocValiditySweep.class);
        new PocValiditySweepStartup(mockSweep).onReady();
        verify(mockSweep).run("startup");
    }

    @Test
    void theTestResourcesTurnTheSweepOffSoNoTestContextEverRunsItAtStartup() throws Exception {
        String props = new String(new ClassPathResource("application.properties").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(props.contains("app.status-report-poc.sweep.enabled=false"));
    }
}
