package com.nforceone.sync.integration;

import com.nforceone.sync.businessrules.HolidayRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * The company Holiday Calendar (Admin > Business Rules > Holidays) for Project Status, so its weekend and holiday rules use
 * the one calendar and never keep a second copy of their own.
 *
 * <p>Only Project Status can call it: it needs the shared integration secret (see {@link StatusAppKeyFilter}); a signed-in
 * person's token is not enough, and neither is an anonymous request. It returns the date and the name of each holiday and
 * nothing else (no ids, no timestamps), oldest first.
 */
@RestController
@RequestMapping("/api/integration/status-app")
public class StatusAppHolidayController {

    private final HolidayRepository holidayRepository;

    public StatusAppHolidayController(HolidayRepository holidayRepository) {
        this.holidayRepository = holidayRepository;
    }

    @GetMapping("/holidays")
    @PreAuthorize("hasRole('STATUS_APP')")
    @Transactional(readOnly = true)
    public List<Map<String, String>> holidays() {
        return holidayRepository.findAllByOrderByHolidayDateAsc().stream()
                .map(h -> Map.of("date", h.getHolidayDate().toString(), "name", h.getName()))
                .toList();
    }
}
