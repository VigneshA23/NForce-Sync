package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.businessrules.Holiday;
import com.nforceone.sync.businessrules.HolidayRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import com.nforceone.sync.statusreport.PocValidity;
import com.nforceone.sync.statusreport.StatusReportPocProperties;
import com.nforceone.sync.teamlead.LeadAccessService;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A small world for the service and policy tests: people, projects, allocations, holidays and a clock, wired to the REAL
 * PocValidity, PocCapabilityService, StatusReportPolicy and StatusReportService over an in-memory store. Only the repositories
 * are mocks. All addresses are @example.test.
 */
final class StatusReportWorld {

    static final Instant TEN_THIRTY_IST_26_NOV = Instant.parse("2026-11-26T05:00:00Z"); // Thursday 26 Nov 2026

    final Map<Long, AppUser> usersById = new HashMap<>();
    final Map<String, AppUser> usersByEmail = new HashMap<>();
    final Map<Long, Project> projectsById = new HashMap<>();
    final Set<String> allocated = new HashSet<>();
    final Set<LocalDate> holidayDates = new HashSet<>();

    final AppUserRepository users = mock(AppUserRepository.class);
    final ProjectRepository projects = mock(ProjectRepository.class);
    final HolidayRepository holidays = mock(HolidayRepository.class);
    final AllocationRepository allocations = mock(AllocationRepository.class);
    final LeadAccessService leads = mock(LeadAccessService.class);
    final InMemoryStatusReportStore store = new InMemoryStatusReportStore();

    BusinessClock clock;
    PocValidity validity;
    StatusReportPolicy policy;
    PocCapabilityService capability;
    StatusReportService service;
    WeeklyReportService weekly;
    /** First owed week for the next at(): the Monday on or after it. Default: the Monday of the week that holds the default clock (23 Nov 2026). */
    String weeklyOwedFrom = "2026-11-23";
    StatusReportReviewService review;
    ReportingWindow window;
    StatusReportExcuseService excuses;
    /** Everything the services published (notices), in order; delivery after commit is the notifier's own test. */
    final List<Object> published = new ArrayList<>();
    final org.springframework.context.ApplicationEventPublisher publisher = published::add;
    /** The cutover property value for the next at(): empty = unset. */
    String cutover = "";

    final AppUser a, b, pm1, lead1, pm2, lead2, admin, superAdmin;
    final Project p1, p2, p3, p4, p6;

    StatusReportWorld() { this(TEN_THIRTY_IST_26_NOV); }

    StatusReportWorld(Instant now) {
        a = user(1, "Emp A", "a@example.test", AppUser.Role.EMPLOYEE);
        b = user(2, "Emp B", "b@example.test", AppUser.Role.EMPLOYEE);
        pm1 = user(3, "PM One", "pm1@example.test", AppUser.Role.PM);
        lead1 = user(4, "Lead One", "lead1@example.test", AppUser.Role.EMPLOYEE);
        pm2 = user(5, "PM Two", "pm2@example.test", AppUser.Role.PM);
        lead2 = user(6, "Lead Two", "lead2@example.test", AppUser.Role.EMPLOYEE);
        admin = user(7, "Admin", "admin@example.test", AppUser.Role.ADMIN);
        superAdmin = user(8, "Super", "super@example.test", AppUser.Role.SUPERADMIN);

        p1 = project(10, "P1", LocalDate.of(2026, 11, 23), pm1, lead1);
        p2 = project(20, "P2", LocalDate.of(2026, 11, 23), pm2, lead2);
        p3 = project(30, "P3", LocalDate.of(2026, 11, 23), pm1, lead1);
        p4 = project(40, "P4", LocalDate.of(2026, 11, 26), pm1, lead1);   // first owed day is 26 Nov
        p6 = project(60, "P6", LocalDate.of(2026, 11, 1), pm1, lead1);    // a long-running project

        when(users.findByEmailAndDeletedAtIsNull(anyString())).thenAnswer(i -> Optional.ofNullable(usersByEmail.get((String) i.getArgument(0))));
        when(users.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(usersById.get((Long) i.getArgument(0))));
        when(projects.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(projectsById.get((Long) i.getArgument(0))));
        when(projects.findProjectIdsWherePocIs(anyLong())).thenAnswer(i -> {
            List<Long> ids = new ArrayList<>();
            for (Project p : projectsById.values()) if (p.getStatusReportPocId() != null && p.getStatusReportPocId().equals(i.getArgument(0))) ids.add(p.getId());
            return ids;
        });
        when(projects.findAllById(any())).thenAnswer(i -> {
            List<Project> out = new ArrayList<>();
            for (Object id : (Iterable<?>) i.getArgument(0)) out.add(projectsById.get((Long) id));
            return out;
        });
        when(holidays.findByHolidayDateBetween(any(), any())).thenAnswer(i -> {
            LocalDate from = i.getArgument(0), to = i.getArgument(1);
            List<Holiday> out = new ArrayList<>();
            for (LocalDate d : holidayDates) if (!d.isBefore(from) && !d.isAfter(to)) { Holiday h = new Holiday(); h.setHolidayDate(d); h.setName("Holiday"); out.add(h); }
            return out;
        });
        when(allocations.isAllocatedOn(anyLong(), anyLong(), any())).thenAnswer(i -> allocated.contains(i.getArgument(0) + ":" + i.getArgument(1)));
        when(projects.findByPmIdOrderByNameAsc(anyLong())).thenAnswer(i -> {
            List<Project> out = new ArrayList<>();
            for (Project p : projectsById.values()) if (p.getPm() != null && p.getPm().getId().equals(i.getArgument(0))) out.add(p);
            return out;
        });
        when(leads.ledProjectIds(anyLong())).thenAnswer(i -> {
            Set<Long> out = new HashSet<>();
            for (Project p : projectsById.values()) if (p.getLead() != null && p.getLead().getId().equals(i.getArgument(0))) out.add(p.getId());
            return out;
        });
        when(leads.leadsThisProject(anyLong(), anyLong())).thenAnswer(i -> {
            Project p = projectsById.get((Long) i.getArgument(1));
            return p != null && p.getLead() != null && p.getLead().getId().equals(i.getArgument(0));
        });

        at(now);
        for (Project p : projectsById.values()) store.projectNames.put(p.getId(), p.getName());
        // SYNC-755: a daily report cannot be submitted until the PM has planned a sprint. Every project here has sprint 3, the one DailyFixtures files under.
        for (Project p : projectsById.values()) store.sprints.put(p.getId(), List.of(new DailyReportDtos.Sprint(3, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 27))));
        for (AppUser u : usersById.values()) store.userNames.put(u.getId(), u.getFullName());
    }

    /** Rebuilds the clock-dependent beans so a test can move the business clock. */
    StatusReportWorld at(Instant now) {
        clock = new BusinessClock(ZoneId.of("Asia/Kolkata"), Clock.fixed(now, ZoneOffset.UTC));
        validity = new PocValidity(allocations, clock);
        policy = new StatusReportPolicy(validity, leads);
        capability = new PocCapabilityService(projects, validity, new StatusReportPocProperties());
        window = new ReportingWindow(cutover);
        service = new StatusReportService(users, projects, holidays, clock, policy, capability, store, window, publisher);
        weekly = new WeeklyReportService(users, projects, holidays, clock, policy, capability, store, window,
                new WeeklySettings(weeklyOwedFrom), publisher);
        review = new StatusReportReviewService(users, projects, store, policy, leads, publisher, new tools.jackson.databind.ObjectMapper());
        excuses = new StatusReportExcuseService(users, projects, store, clock, window);
        return this;
    }

    private AppUser user(long id, String name, String email, AppUser.Role role) {
        AppUser u = new AppUser();
        u.setId(id);
        u.setFullName(name);
        u.setEmail(email);
        u.setRole(role);
        u.setStatus(AppUser.Status.ACTIVE);
        usersById.put(id, u);
        usersByEmail.put(email, u);
        return u;
    }

    private Project project(long id, String name, LocalDate start, AppUser pm, AppUser lead) {
        Project p = new Project();
        p.setId(id);
        p.setCode(name);
        p.setName(name);
        p.setStatus(Project.Status.ACTIVE);
        p.setStartDate(start);
        p.setPm(pm);
        p.setLead(lead);
        projectsById.put(id, p);
        return p;
    }

    void setPoc(Project p, AppUser u) {
        ReflectionTestUtils.setField(p, "statusReportPocId", u == null ? null : u.getId());
    }

    void allocate(Project p, AppUser u) {
        allocated.add(p.getId() + ":" + u.getId());
    }

    void deallocate(Project p, AppUser u) {
        allocated.remove(p.getId() + ":" + u.getId());
    }

    /** The usual start: Emp A is POC of P1 and allocated to it. */
    StatusReportWorld withPocA() {
        setPoc(p1, a);
        allocate(p1, a);
        return this;
    }
}
