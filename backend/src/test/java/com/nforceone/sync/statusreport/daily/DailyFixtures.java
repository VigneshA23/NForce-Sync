package com.nforceone.sync.statusreport.daily;

import java.util.List;

/** Test data: a complete, valid Daily Report body. No real-looking names or addresses anywhere. */
final class DailyFixtures {

    private DailyFixtures() {}

    static DailyReportBody valid(Long projectId, String date) {
        return new DailyReportBody(projectId, "3", "2026-11-02", "2026-11-27", date, "Dev Emp A", "Dev Lead", "Green",
                "Summary for " + date, "Scope of sprint 3", "Dev summary for " + date, "QA summary for " + date,
                List.of(new DailyReportBody.TestRow("Login", "10", "8", "6", "1", "1", "On track")),
                new DailyReportBody.Defects("2", "1", "3", "1", "Two new, one closed"),
                List.of(), List.of("Continue sprint 3 work"), null);
    }

    /** The empty form the page starts with: one empty test row, nothing else. */
    static DailyReportBody emptyForm() {
        return new DailyReportBody(null, null, null, null, null, null, null, null, null, null, null, null,
                List.of(new DailyReportBody.TestRow(null, null, null, null, null, null, null)), null, List.of(), List.of(""), null);
    }

    static DailyReportBody draftOnly(Long projectId, String date) {
        return new DailyReportBody(projectId, null, null, null, date, null, null, null, null, null, null, null,
                List.of(), null, List.of(), List.of(), null);
    }
}
