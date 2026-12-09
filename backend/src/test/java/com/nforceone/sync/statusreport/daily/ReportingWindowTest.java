package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.project.Project;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The obligation start: the project start, else today. There is no global cutover date. */
class ReportingWindowTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 26);

    private static Project start(LocalDate d) {
        Project p = new Project();
        p.setStartDate(d);
        return p;
    }

    @Test
    void withAProjectStartItIsTheProjectStart() {
        assertEquals(LocalDate.of(2026, 11, 23), new ReportingWindow().from(start(LocalDate.of(2026, 11, 23)), TODAY));
    }

    @Test
    void withNoStartItIsTodaySoNothingIsOwedRetroactively() {
        assertEquals(TODAY, new ReportingWindow().from(start(null), TODAY));
    }
}
