package com.nforceone.sync.statusreport.admin;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocValidity;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Filters;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingProject;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.MissingToday;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos.Summary;
import com.nforceone.sync.statusreport.daily.DailyReportCalendar;
import com.nforceone.sync.statusreport.daily.ReportingWindow;
import com.nforceone.sync.statusreport.daily.StatusReportStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The read-only "Status summary" tiles above the Daily list on the Admin / Super Admin Status Reports page. Counting only: no write, no
 * table, no migration. The caller's role is enforced by {@code @PreAuthorize} on the controller (Admin and Super Admin).
 *
 * <ul>
 *   <li><b>Submitted today</b>: {@code submitted_at} on today's date in the business zone ({@link BusinessDayBounds}, from
 *       BusinessClock). Ignores the date range; honours the other filters. The same {@code WHERE} as the list.</li>
 *   <li><b>Pending / Approved / Rejected</b>: the list's own grouped counts ({@code AdminStatusReportRepository.counts}), same filters
 *       and date range, so each equals the number of rows in the list it opens. Drafts and superseded reports never count.</li>
 *   <li><b>Missing today</b>: a project that OWES today's Daily report and has no live submitted, approved or sent-back report for
 *       today. It owes it when today is a working day (not a weekend or holiday), not excused and not before the project start
 *       ({@link DailyReportCalendar#isOwed}, the one definition the calendar uses) AND the project has a valid filing POC today
 *       ({@link PocValidity#isFilingValid}: active project, active and allocated POC, so an On Hold project is out). A draft counts as
 *       missing; a sent-back report does not (a report exists). Ignores the date range; honours project, POC, Team Lead and PM, not
 *       text search.</li>
 * </ul>
 * "Pending with TL" and "Escalated to PM" have no source yet (no TL review or escalation flow), so they are always 0 and the page only
 * shows them when {@code app.status-reports.escalated-enabled} is on.
 */
@Service
public class AdminStatusSummaryService {

    private final AdminStatusReportRepository repository;
    private final StatusReportStore store;
    private final ProjectRepository projects;
    private final AppUserRepository users;
    private final HolidayRepository holidays;
    private final ReportingWindow window;
    private final PocValidity validity;
    private final BusinessClock clock;
    private final boolean escalatedEnabled;

    public AdminStatusSummaryService(AdminStatusReportRepository repository, StatusReportStore store, ProjectRepository projects,
                                     AppUserRepository users, HolidayRepository holidays, ReportingWindow window, PocValidity validity,
                                     BusinessClock clock, @Value("${app.status-reports.escalated-enabled:false}") boolean escalatedEnabled) {
        this.repository = repository;
        this.store = store;
        this.projects = projects;
        this.users = users;
        this.holidays = holidays;
        this.window = window;
        this.validity = validity;
        this.clock = clock;
        this.escalatedEnabled = escalatedEnabled;
    }

    @Transactional(readOnly = true)
    public Summary summary(String type, Filters filters) {
        requireDaily(type);
        store.requireSchema();
        Filters f = AdminStatusReportService.validated(filters).withoutSubmittedToday();
        BusinessDayBounds today = BusinessDayBounds.of(clock.today(), clock.zone());

        int submittedToday = repository.countSubmittedToday("DAILY", f.forSubmittedToday(today));
        Map<String, Integer> counts = repository.counts("DAILY", f);
        MissingToday missing = missing(f);
        return new Summary(clock.instant(), clock.zone().getId(), escalatedEnabled, missing.workingDay(), submittedToday,
                counts.getOrDefault("PENDING", 0), counts.getOrDefault("APPROVED", 0), counts.getOrDefault("REJECTED", 0),
                counts.getOrDefault("ESCALATED", 0), 0, missing.projects().size());
    }

    @Transactional(readOnly = true)
    public MissingToday missingToday(String type, Filters filters) {
        requireDaily(type);
        store.requireSchema();
        return missing(AdminStatusReportService.validated(filters));
    }

    /** The one place "missing today" is computed: the summary's count and the missing list are the same list, so they cannot differ. */
    private MissingToday missing(Filters f) {
        LocalDate today = clock.today();
        Set<LocalDate> holidayDates = holidays.findByHolidayDateBetween(today, today).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
        if (!DailyReportCalendar.isWorkingDay(today, holidayDates)) {
            return new MissingToday(clock.instant(), clock.zone().getId(), false, List.of());   // a weekend or a company holiday: nothing is owed
        }
        Set<Long> filed = repository.projectIdsWithFiledDailyOn(today);
        List<MissingProject> out = new ArrayList<>();
        for (MissingProject c : repository.missingCandidates(f)) {
            if (filed.contains(c.projectId())) continue;
            Project project = projects.findById(c.projectId()).orElse(null);
            AppUser poc = users.findById(c.pocId()).orElse(null);
            if (project == null || poc == null) continue;
            Set<LocalDate> excused = store.excusedDates(project.getId(), today, today);
            if (!DailyReportCalendar.isOwed(today, window.from(project, today), holidayDates, excused)) continue;   // start date, excuse
            if (!validity.isFilingValid(project, poc, today)) continue;                                            // On Hold, inactive or unallocated POC
            out.add(c);
        }
        return new MissingToday(clock.instant(), clock.zone().getId(), true, out);
    }

    private static void requireDaily(String type) {
        if (type != null && !type.isBlank() && !"daily".equalsIgnoreCase(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The status summary is for Daily reports only.");
        }
    }
}
