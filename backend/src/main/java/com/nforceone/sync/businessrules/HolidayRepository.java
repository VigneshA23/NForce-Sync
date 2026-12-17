package com.nforceone.sync.businessrules;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HolidayRepository extends JpaRepository<Holiday, Long> {
    List<Holiday> findAllByOrderByHolidayDateAsc();
    boolean existsByHolidayDate(java.time.LocalDate date);
    Optional<Holiday> findByHolidayDate(java.time.LocalDate date);
    List<Holiday> findByHolidayDateBetween(java.time.LocalDate from, java.time.LocalDate to);

    /**
     * SYNC-920: removes the placeholder "Holiday" EOD rows employees' first visit recorded on a date that is no longer a holiday
     * (same shape as EodService.isAutoHoliday: APPROVED, never submitted, no approval pieces). Anything that went through
     * the approval workflow, or any entry with real work, is left alone. Returns how many rows were removed.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.data.jpa.repository.Query("""
        DELETE FROM EodEntry e
        WHERE e.entryDate = :date
          AND e.dayType = com.nforceone.sync.eod.EodEntry.DayType.HOLIDAY
          AND e.status = com.nforceone.sync.eod.EodEntry.Status.APPROVED
          AND e.submittedAt IS NULL
          AND NOT EXISTS (SELECT 1 FROM EodProjectApproval p WHERE p.eodEntry = e)
        """)
    int deleteAutoRecordedHolidayEntries(@org.springframework.data.repository.query.Param("date") java.time.LocalDate date);
}
