package com.nforceone.sync.statusreport.daily;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WeeklySprintsTest {

    private static DailyReportDtos.Sprint s(int n, String from, String to) {
        return new DailyReportDtos.Sprint(n, LocalDate.parse(from), LocalDate.parse(to));
    }

    private static final List<DailyReportDtos.Sprint> PLAN = List.of(s(8, "2026-10-30", "2026-11-12"), s(9, "2026-11-13", "2026-11-26"));

    @Test
    void aWeekAcrossTwoSprintsShowsBothInOrder_fromTheFirstStartToTheLastEnd() {
        WeeklySprints w = WeeklySprints.of(PLAN, LocalDate.of(2026, 11, 9));          // Mon 9 to Fri 13 Nov
        assertEquals("8, 9", w.sprint());
        assertEquals("2026-10-30", w.start());
        assertEquals("2026-11-26", w.end());
    }

    @Test
    void aWeekInsideOneSprintShowsThatSprintOnly() {
        WeeklySprints w = WeeklySprints.of(PLAN, LocalDate.of(2026, 11, 2));
        assertEquals("8", w.sprint());
        assertEquals("2026-11-12", w.end());
    }

    @Test
    void theNextSprintNotBeingPlannedLeavesOnlyTheLastOne_andNoPlanMeansNothing() {
        assertEquals("8", WeeklySprints.of(List.of(PLAN.get(0)), LocalDate.of(2026, 11, 9)).sprint());
        assertNull(WeeklySprints.of(List.of(), LocalDate.of(2026, 11, 9)).sprint());
        assertNull(WeeklySprints.of(PLAN, LocalDate.of(2027, 3, 1)).start());
        assertNull(WeeklySprints.of(PLAN, null).sprint());
    }
}
