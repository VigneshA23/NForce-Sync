package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.Excuse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

/**
 * Admin and Super Admin only: excuse a missed day of a project (for example while it was On Hold), and take the excuse back.
 *
 * <p>An excuse is one row per project and day with a required reason. It is accepted only for a day that is not in the future
 * (BusinessClock, never the JVM date) and not before the project's first owed day ({@link ReportingWindow}). An excused day is no
 * longer "missing": the calendar shows it as excused and it stops blocking the days after it. Every excuse and every un-excuse
 * writes its own event row (EXCUSE / UNEXCUSE) with the actor and the capacity.
 *
 * <p>The role is checked here as well as by the controller, so no other caller can bypass it.
 */
@Service
@Transactional
public class StatusReportExcuseService {

    public static final int MAX_REASON = 500;

    private final AppUserRepository users;
    private final ProjectRepository projects;
    private final StatusReportStore store;
    private final BusinessClock clock;
    private final ReportingWindow window;

    public StatusReportExcuseService(AppUserRepository users, ProjectRepository projects, StatusReportStore store, BusinessClock clock,
                                     ReportingWindow window) {
        this.users = users;
        this.projects = projects;
        this.store = store;
        this.clock = clock;
        this.window = window;
    }

    @Transactional(readOnly = true)
    public List<Excuse> list(String email, long projectId, String from, String to) {
        store.requireSchema();
        admin(email);
        Project project = project(projectId);
        LocalDate today = clock.today();
        LocalDate lo = from == null ? window.from(project, today) : date(from);
        LocalDate hi = to == null ? today : date(to);
        return store.excuses(projectId, lo, hi).stream()
                .map(e -> new Excuse(e.date(), e.reason(), e.excusedBy(), e.excusedByName(), e.createdAt())).toList();
    }

    public Excuse excuse(String email, DailyReportDtos.ExcuseRequest req) {
        store.requireSchema();
        AppUser actor = admin(email);
        if (req == null || req.projectId() == null) throw StatusReportRejection.unprocessable("PROJECT_REQUIRED", "projectId is required.");
        Project project = project(req.projectId());
        LocalDate day = date(req.date());
        LocalDate today = clock.today();
        if (day.isAfter(today)) throw StatusReportRejection.unprocessable("FUTURE_DATE", "A day that has not happened yet cannot be excused.");
        LocalDate from = window.from(project, today);
        if (day.isBefore(from)) {
            throw StatusReportRejection.unprocessable("OUTSIDE_WINDOW", "That day is before reporting started for this project (from " + from + "), so nothing is owed for it.");
        }
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty()) throw StatusReportRejection.unprocessable("REASON_REQUIRED", "A reason is required to excuse a day.");
        if (reason.length() > MAX_REASON) throw StatusReportRejection.unprocessable("REASON_TOO_LONG", "The reason is too long (max " + MAX_REASON + " characters).");
        if (reason.indexOf('\u0000') >= 0) throw StatusReportRejection.unprocessable("REASON_INVALID", "The reason contains an invalid character.");

        if (!store.addExcuse(project.getId(), day, reason, actor.getId())) {
            throw StatusReportRejection.conflict("ALREADY_EXCUSED", "That day is already excused.");
        }
        store.addEvent(project.getId(), null, actor.getId(), "EXCUSE", "admin_override", day + ": " + reason);
        return new Excuse(day, reason, actor.getId(), actor.getFullName(), null);
    }

    public void unexcuse(String email, long projectId, String dateIso) {
        store.requireSchema();
        AppUser actor = admin(email);
        Project project = project(projectId);
        LocalDate day = date(dateIso);
        String reason = store.removeExcuse(project.getId(), day)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "That day is not excused."));
        store.addEvent(project.getId(), null, actor.getId(), "UNEXCUSE", "admin_override", day + " (was: " + reason + ")");
    }

    private AppUser admin(String email) {
        AppUser u = users.findByEmailAndDeletedAtIsNull(email).orElse(null);
        if (!StatusReportPolicy.isAdminGroup(u)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an Admin or Super Admin can do that.");
        return u;
    }

    private Project project(long id) {
        return projects.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
    }

    private static LocalDate date(String iso) {
        LocalDate d = DailyReportValidator.parseDate(iso);
        if (d == null) throw StatusReportRejection.unprocessable("INVALID_DATE", "date must be a valid date (yyyy-MM-dd).");
        return d;
    }
}
