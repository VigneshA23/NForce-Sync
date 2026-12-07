package com.nforceone.sync.statusreport.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * The instants that bound ONE business day, for "submitted today". Pure: the day and the zone come in as arguments (from
 * {@code BusinessClock}, never the JVM's default zone), and the answer is a half-open range {@code [start, end)} of absolute
 * instants. The SQL compares the {@code TIMESTAMPTZ} column with these two values, so the database session's own time zone never
 * decides which day a submission belongs to: 23:59 in the business zone is still that day, 00:00 is the next one, whatever zone the
 * server, the JVM or the database runs in.
 */
public record BusinessDayBounds(Instant start, Instant end) {

    public static BusinessDayBounds of(LocalDate day, ZoneId zone) {
        return new BusinessDayBounds(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant());
    }

    /** {@code start <= instant < end}. */
    public boolean contains(Instant instant) {
        return !instant.isBefore(start) && instant.isBefore(end);
    }
}
