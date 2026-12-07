package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The obligation start: the later of the project start and app.status-report.cutover-date, else today. */
class ReportingWindowTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 26);

    private static Project start(LocalDate d) {
        Project p = new Project();
        p.setStartDate(d);
        return p;
    }

    @Test
    void thePropertyNameIsExactlyAppStatusReportCutoverDate() {
        assertEquals("app.status-report.cutover-date", ReportingWindow.PROPERTY);
    }

    @Test
    void unsetWithAProjectStartItIsTheProjectStart() {
        assertEquals(LocalDate.of(2026, 11, 23), new ReportingWindow("").from(start(LocalDate.of(2026, 11, 23)), TODAY));
        assertEquals(LocalDate.of(2026, 11, 23), new ReportingWindow(null).from(start(LocalDate.of(2026, 11, 23)), TODAY));
        assertEquals(LocalDate.of(2026, 11, 23), new ReportingWindow("  ").from(start(LocalDate.of(2026, 11, 23)), TODAY));
    }

    @Test
    void theLaterOfTheTwoWins() {
        assertEquals(LocalDate.of(2026, 11, 25), new ReportingWindow("2026-11-25").from(start(LocalDate.of(2026, 11, 23)), TODAY));
        assertEquals(LocalDate.of(2026, 11, 23), new ReportingWindow("2026-11-01").from(start(LocalDate.of(2026, 11, 23)), TODAY));
        assertEquals(LocalDate.of(2026, 11, 25), new ReportingWindow("2026-11-25").from(start(null), TODAY));
    }

    @Test
    void withNeitherItIsTodaySoNothingIsOwedRetroactively() {
        assertEquals(TODAY, new ReportingWindow("").from(start(null), TODAY));
    }

    @Test
    void anInvalidCutoverFailsAtStartupInsteadOfSilentlyOwingNothing() {
        assertThrows(RuntimeException.class, () -> new ReportingWindow("26/11/2026"));
    }
}
