package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.config.BusinessClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Submitted today" belongs to the BUSINESS day (Asia/Kolkata), never to the server's, the JVM's or the database's zone. The pure
 * function {@link BusinessDayBounds} is checked at 23:59 and 00:01 IST with the JVM default zone set to several very different zones.
 */
class BusinessDayBoundsTest {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final Instant AT_2359_IST_26_NOV = Instant.parse("2026-11-26T18:29:00Z");   // 23:59 IST, Thu 26 Nov
    static final Instant AT_MIDNIGHT_IST    = Instant.parse("2026-11-26T18:30:00Z");   // 00:00 IST, Fri 27 Nov
    static final Instant AT_0001_IST_27_NOV = Instant.parse("2026-11-26T18:31:00Z");   // 00:01 IST, Fri 27 Nov

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "America/Los_Angeles", "Pacific/Auckland", "Asia/Kolkata", "Asia/Tokyo", "Europe/London", "Pacific/Kiritimati"})
    void aSubmissionAt2359AndAt0001IstLandsOnTheRightDayWhateverTheServerZoneIs(String serverZone) {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(serverZone));

            // the business clock says it is still Thursday 26 Nov at 23:59 IST
            BusinessClock thursday = new BusinessClock(IST, Clock.fixed(AT_2359_IST_26_NOV, ZoneOffset.UTC));
            assertEquals(LocalDate.of(2026, 11, 26), thursday.today());
            BusinessDayBounds thu = BusinessDayBounds.of(thursday.today(), thursday.zone());
            assertEquals(Instant.parse("2026-11-25T18:30:00Z"), thu.start());
            assertEquals(Instant.parse("2026-11-26T18:30:00Z"), thu.end());
            assertTrue(thu.contains(AT_2359_IST_26_NOV), "23:59 IST is still the 26th");
            assertFalse(thu.contains(AT_MIDNIGHT_IST), "00:00 IST is the 27th: the end is exclusive");
            assertFalse(thu.contains(AT_0001_IST_27_NOV), "00:01 IST is the 27th");

            // and two minutes later it is Friday 27 Nov
            BusinessClock friday = new BusinessClock(IST, Clock.fixed(AT_0001_IST_27_NOV, ZoneOffset.UTC));
            assertEquals(LocalDate.of(2026, 11, 27), friday.today());
            BusinessDayBounds fri = BusinessDayBounds.of(friday.today(), friday.zone());
            assertTrue(fri.contains(AT_0001_IST_27_NOV));
            assertTrue(fri.contains(AT_MIDNIGHT_IST), "00:00 IST belongs to the day that starts there");
            assertFalse(fri.contains(AT_2359_IST_26_NOV));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void theTwoDaysTileTheTimelineWithNoGapAndNoOverlap() {
        BusinessDayBounds a = BusinessDayBounds.of(LocalDate.of(2026, 11, 26), IST);
        BusinessDayBounds b = BusinessDayBounds.of(LocalDate.of(2026, 11, 27), IST);
        assertEquals(a.end(), b.start());
        assertEquals(24 * 60 * 60, java.time.Duration.between(a.start(), a.end()).getSeconds());   // IST has no daylight saving
    }

    @Test
    void aZoneWithADaylightSavingChangeStillGivesTheRealLengthOfThatDay() {
        // not used by the business zone today, but the function must not assume 24 hours: the day the clocks go forward is 23 hours long
        BusinessDayBounds d = BusinessDayBounds.of(LocalDate.of(2026, 3, 8), ZoneId.of("America/New_York"));
        assertEquals(23 * 60 * 60, java.time.Duration.between(d.start(), d.end()).getSeconds());
    }
}
