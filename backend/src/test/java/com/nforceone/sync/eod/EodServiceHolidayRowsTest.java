package com.nforceone.sync.eod;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.businessrules.BusinessRuleConfigRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.businessrules.ShiftDefinitionRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.eod.dto.EodEntryDto;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SYNC-919: My EOD History lists a configured holiday as a Holiday row even when the employee never opened that day, so the
 * date is not simply absent from the list. A day that has its own entry is never duplicated.
 */
class EodServiceHolidayRowsTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate HOLIDAY = LocalDate.of(2026, 12, 15);

    private final HolidayRepository holidays = mock(HolidayRepository.class);

    private EodService service(String isoInstant) {
        BusinessClock clock = new BusinessClock(IST, Clock.fixed(Instant.parse(isoInstant), ZoneId.of("UTC")));
        return new EodService(null, null, null, null, null, null, mock(BusinessRuleConfigRepository.class),
                mock(ShiftDefinitionRepository.class), holidays, null, null, null,
                null, null, null, null, null, null, mock(BenchModePolicy.class), clock);
    }

    private static AppUser employee() {
        AppUser e = new AppUser();
        e.setId(1L);
        e.setFullName("Test Employee");
        return e;
    }

    private static Holiday holiday(LocalDate d) {
        return Holiday.builder().id(1L).name("TEST SYNC-919").holidayDate(d).build();
    }

    private static EodEntry entryOn(LocalDate d) {
        EodEntry e = new EodEntry();
        e.setEntryDate(d);
        return e;
    }

    @Test
    void aHolidayWithNoEntryIsListedAsAnApprovedHolidayRowWithoutAnId() {
        when(holidays.findByHolidayDateBetween(any(), any())).thenReturn(List.of(holiday(HOLIDAY)));

        List<EodEntryDto> rows = service("2026-12-17T05:00:00Z")
                .buildHolidayDays(employee(), List.of(), HOLIDAY.minusDays(5), HOLIDAY.plusDays(5));

        assertEquals(1, rows.size());
        assertEquals(HOLIDAY, rows.get(0).entryDate());
        assertEquals("HOLIDAY", rows.get(0).dayType());
        assertEquals("APPROVED", rows.get(0).status());
        assertNull(rows.get(0).id());
        assertTrue(rows.get(0).tasks().isEmpty());
    }

    @Test
    void aHolidayThatAlreadyHasAnEntryIsNotListedTwice() {
        when(holidays.findByHolidayDateBetween(any(), any())).thenReturn(List.of(holiday(HOLIDAY)));

        List<EodEntryDto> rows = service("2026-12-17T05:00:00Z")
                .buildHolidayDays(employee(), List.of(entryOn(HOLIDAY)), HOLIDAY.minusDays(5), HOLIDAY.plusDays(5));

        assertTrue(rows.isEmpty());
    }

    @Test
    void aHolidayStillInTheFutureIsNotListed() {
        // "today" is 17-12; the window the caller asks for is capped at today, so the repository is asked up to 17-12 only
        when(holidays.findByHolidayDateBetween(any(), any())).thenAnswer(i -> {
            LocalDate to = i.getArgument(1);
            return to.isBefore(LocalDate.of(2026, 12, 25)) ? List.of() : List.of(holiday(LocalDate.of(2026, 12, 25)));
        });

        List<EodEntryDto> rows = service("2026-12-17T05:00:00Z")
                .buildHolidayDays(employee(), List.of(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertTrue(rows.isEmpty());
    }
}
