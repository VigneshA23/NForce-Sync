package com.nforceone.sync.businessrules;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** SYNC-913: the work date follows the employee's shift, not the calendar midnight. */
class ShiftScheduleWorkDateTest {

    private static final LocalDate D17 = LocalDate.of(2026, 12, 17);
    private static final LocalDate D18 = LocalDate.of(2026, 12, 18);

    private static ShiftDefinition shift(String start, String end) {
        ShiftDefinition s = new ShiftDefinition();
        s.setStartTime(LocalTime.parse(start));
        s.setEndTime(LocalTime.parse(end));
        return s;
    }

    private static LocalDateTime at(int day, String time) {
        return LocalDateTime.of(2026, 12, day, LocalTime.parse(time).getHour(), LocalTime.parse(time).getMinute());
    }

    @Test
    void eveningShift_followsTheTicketTable() {
        ShiftDefinition evening = shift("15:30", "00:30");
        assertEquals(D17, ShiftSchedule.currentWorkDate(evening, at(17, "16:00")));   // 17th, 4:00 PM
        assertEquals(D17, ShiftSchedule.currentWorkDate(evening, at(18, "00:15")));   // 18th, 12:15 AM
        assertEquals(D17, ShiftSchedule.currentWorkDate(evening, at(18, "15:29")));   // 18th, 3:29 PM
        assertEquals(D18, ShiftSchedule.currentWorkDate(evening, at(18, "15:30")));   // 18th, 3:30 PM
    }

    @Test
    void eveningShift_midnightItselfIsStillTheShiftsStartDay() {
        assertEquals(D17, ShiftSchedule.currentWorkDate(shift("15:30", "00:30"), at(18, "00:00")));
    }

    @Test
    void dayShift_isUnaffected_calendarDateAlways() {
        ShiftDefinition general = shift("09:00", "18:00");
        assertEquals(D18, ShiftSchedule.currentWorkDate(general, at(18, "00:15")));
        assertEquals(D18, ShiftSchedule.currentWorkDate(general, at(18, "08:59")));
        assertEquals(D18, ShiftSchedule.currentWorkDate(general, at(18, "23:59")));
    }

    @Test
    void noShift_isCalendarDate() {
        assertEquals(D18, ShiftSchedule.currentWorkDate(null, at(18, "00:15")));
    }

    @Test
    void eachShiftUsesItsOwnStartTime() {
        ShiftDefinition lateNight = shift("20:00", "05:00");
        assertEquals(D17, ShiftSchedule.currentWorkDate(lateNight, at(18, "15:30")));
        assertEquals(D18, ShiftSchedule.currentWorkDate(lateNight, at(18, "20:00")));
    }
}
