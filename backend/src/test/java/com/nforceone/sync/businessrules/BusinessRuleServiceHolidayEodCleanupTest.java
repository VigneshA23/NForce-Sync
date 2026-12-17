package com.nforceone.sync.businessrules;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.auth.AuditLogRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SYNC-920: a date that stops being a holiday must not keep showing "Holiday" in My EOD History. The rows behind that are the
 * placeholders recorded when employees first opened the day, so deleting a holiday, or moving it to another date, clears the
 * placeholders on the date that was freed.
 */
class BusinessRuleServiceHolidayEodCleanupTest {

    private static final LocalDate OLD = LocalDate.of(2026, 12, 15);
    private static final LocalDate NEW = LocalDate.of(2026, 12, 25);

    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AppUserRepository users = mock(AppUserRepository.class);
    private final BusinessRuleService service = new BusinessRuleService(
            mock(BusinessRuleConfigRepository.class), mock(ShiftDefinitionRepository.class), holidays,
            users, mock(AuditLogRepository.class), new ObjectMapper());

    private Holiday existing() {
        Holiday h = Holiday.builder().id(7L).name("Company day").holidayDate(OLD).createdAt(LocalDateTime.now()).build();
        when(holidays.findById(7L)).thenReturn(Optional.of(h));
        when(holidays.save(any(Holiday.class))).thenAnswer(i -> i.getArgument(0));
        when(users.findByEmailAndDeletedAtIsNull("admin@x.com")).thenReturn(Optional.of(new AppUser()));
        return h;
    }

    @Test
    void deleting_a_holiday_clears_the_placeholders_on_its_date() {
        existing();
        service.deleteHoliday(7L, "admin@x.com");
        verify(holidays).deleteAutoRecordedHolidayEntries(OLD);
    }

    @Test
    void moving_a_holiday_clears_the_placeholders_on_the_old_date_only() {
        existing();
        service.updateHoliday(7L, new UpdateHolidayRequest("Company day", NEW), "admin@x.com");
        verify(holidays).deleteAutoRecordedHolidayEntries(OLD);
        verify(holidays, never()).deleteAutoRecordedHolidayEntries(NEW);
    }

    @Test
    void renaming_a_holiday_without_changing_its_date_clears_nothing() {
        existing();
        service.updateHoliday(7L, new UpdateHolidayRequest("Renamed", OLD), "admin@x.com");
        verify(holidays, never()).deleteAutoRecordedHolidayEntries(any());
    }
}
