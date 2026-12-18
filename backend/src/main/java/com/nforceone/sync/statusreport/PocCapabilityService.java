package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * What a signed-in user can do with Status Reports, computed fresh on every read ({@code /api/auth/me}, login, change-password)
 * — never cached and never taken from the stored POC alone, so a POC who stopped qualifying loses it on their next read even
 * before the daily re-check has cleared the row.
 *
 * <p><b>Two rules, deliberately different</b> (see {@link PocValidity}):
 * <ul>
 *   <li><b>Retention</b> — a project keeps its POC while the POC is active, not deleted, allocated today, and the project is
 *       ACTIVE or ON_HOLD. That is what the sweep and the hooks apply.</li>
 *   <li><b>Filing</b> — the right to file status reports needs the project to be ACTIVE. An ON_HOLD project keeps its POC but
 *       its POC cannot file, so it is NOT in {@code pocProjectIds}. Used here, and by the status-app endpoint later.</li>
 * </ul>
 *
 * <p>{@code statusReportMenuVisible}: with {@code STATUS_REPORT_POC_ENFORCED} off it is today's per-role visibility, unchanged
 * (ADMIN, PM and EMPLOYEE see the Status Reports menu, SUPERADMIN does not; copied from nav.ts in commit 75521a8,
 * APPLICATION_ITEMS). With it on, it is "pocProjectIds is not empty" for every role. Nothing consumes it until the bring-over.
 */
@Service
@Transactional(readOnly = true)
public class PocCapabilityService {

    /** The projects this user may file status reports for, and whether the Status Report menu is shown to them. */
    public record PocCapability(List<Long> pocProjectIds, boolean statusReportMenuVisible, List<Long> pocViewProjectIds) {
        public PocCapability(List<Long> pocProjectIds, boolean statusReportMenuVisible) {
            this(pocProjectIds, statusReportMenuVisible, pocProjectIds);
        }

        public static PocCapability none() {
            return new PocCapability(List.of(), false, List.of());
        }
    }

    private final ProjectRepository projectRepository;
    private final PocValidity validity;
    private final StatusReportPocProperties properties;

    public PocCapabilityService(ProjectRepository projectRepository, PocValidity validity, StatusReportPocProperties properties) {
        this.projectRepository = projectRepository;
        this.validity = validity;
        this.properties = properties;
    }

    public PocCapability forUser(AppUser user) {
        List<Project> kept = keptProjects(user, validity.today());                 // one lookup serves both lists
        List<Long> view = kept.stream().map(Project::getId).sorted(Comparator.naturalOrder()).toList();
        List<Long> ids = kept.stream().filter(p -> p.getStatus() == Project.Status.ACTIVE).map(Project::getId).sorted(Comparator.naturalOrder()).toList();
        return new PocCapability(ids, menuVisible(user, ids), view);      // the menu flag stays a FILING rule (the legacy status-app launch reads it); view-only access is pocViewProjectIds
    }

    /**
     * SYNC-922: ascending ids of the projects this user is the stored POC of and still keeps (retention rule), in ANY status. A superset of
     * {@link #pocProjectIds}: an On Hold, Inactive or Completed project is here, so its POC keeps the Status Reports page in view-only mode.
     */
    public List<Long> pocViewProjectIds(AppUser user, LocalDate today) {
        return keptProjects(user, today).stream().map(Project::getId).sorted(Comparator.naturalOrder()).toList();
    }

    /** The projects this user is the stored POC of and keeps under the retention rule, whatever their status. */
    private List<Project> keptProjects(AppUser user, LocalDate today) {
        List<Long> stored = projectRepository.findProjectIdsWherePocIs(user.getId());   // one cheap query; empty for most users
        if (stored.isEmpty()) {
            return List.of();
        }
        return projectRepository.findAllById(stored).stream()
                .filter(project -> validity.failure(project, user, today).isEmpty())
                .toList();
    }

    /** Ascending ids of the projects where this user is POC AND may file today (filing validity). Empty for a non-POC. */
    public List<Long> pocProjectIds(AppUser user, LocalDate today) {
        List<Long> stored = projectRepository.findProjectIdsWherePocIs(user.getId());   // one cheap query; empty for most users
        if (stored.isEmpty()) {
            return List.of();
        }
        return projectRepository.findAllById(stored).stream()
                .filter(project -> validity.isFilingValid(project, user, today))
                .map(Project::getId)
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    boolean menuVisible(AppUser user, List<Long> pocProjectIds) {
        if (properties.isEnforced()) {
            return !pocProjectIds.isEmpty();
        }
        return legacyMenuVisible(user.getRole());
    }

    /** Today's per-role visibility of the Status Reports menu (flag off). Unknown roles see nothing. */
    static boolean legacyMenuVisible(AppUser.Role role) {
        return role == AppUser.Role.ADMIN || role == AppUser.Role.PM || role == AppUser.Role.EMPLOYEE;
    }
}
