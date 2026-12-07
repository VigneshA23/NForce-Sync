package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * "May this person file Status Reports for this project right now?" — the answer Project Status asks Sync for, read fresh
 * from the database on every call (nothing cached here) and judged on the business day.
 *
 * <p>It always applies the FILING rule, {@link PocValidity#isFilingValid}: the project is ACTIVE (an ON_HOLD or closed
 * project is not), the person is the project's stored POC, they are ACTIVE and not deleted, and they are allocated to the
 * project today. It does so whether or not enforcement is switched on; {@code enforced} in the answer only reports Sync's
 * {@code STATUS_REPORT_POC_ENFORCED} flag so that Project Status never keeps a second copy of that setting.
 *
 * <p><b>Who is asking about</b>: the employee code first, then the email (trimmed, lower-cased, as at sign-in). A person whose
 * email was renamed in Sync is still found through the code. When both are given and they name two different people the answer
 * is {@code IDENTITY_MISMATCH}. A live account wins over a soft-deleted one that once had the same code or email.
 *
 * <p><b>Which project</b>: by Sync's project code, ignoring case (the status-app's {@code sync_code} is this same field).
 * Blank or unknown is {@code UNKNOWN_PROJECT}.
 *
 * <p>The answer deliberately carries no names, emails or ids, and nothing here logs what it was asked about.
 */
@Service
@Transactional(readOnly = true)
public class PocEligibilityService {

    /** Why the answer is what it is. {@code OK} is the only one that allows filing. */
    public enum Reason {
        OK, NOT_POC, NO_POC, PROJECT_NOT_ACTIVE, USER_INACTIVE, NOT_ALLOCATED, UNKNOWN_USER, UNKNOWN_PROJECT, IDENTITY_MISMATCH
    }

    /** The whole response: exactly these three fields and nothing else. */
    public record Eligibility(boolean allowed, Reason reason, boolean enforced) {
    }

    private final ProjectRepository projects;
    private final AppUserRepository users;
    private final PocValidity validity;
    private final StatusReportPocProperties properties;

    public PocEligibilityService(ProjectRepository projects, AppUserRepository users, PocValidity validity,
                                 StatusReportPocProperties properties) {
        this.projects = projects;
        this.users = users;
        this.validity = validity;
        this.properties = properties;
    }

    public Eligibility check(String employeeCode, String email, String projectCode) {
        boolean enforced = properties.isEnforced();
        Project project = findProject(projectCode);
        if (project == null) {
            return answer(Reason.UNKNOWN_PROJECT, enforced);
        }

        String code = blankToNull(employeeCode);
        String mail = blankToNull(email) == null ? null : email.trim().toLowerCase(Locale.ROOT);
        Optional<AppUser> byCode = code == null ? Optional.empty() : findByCode(code);
        Optional<AppUser> byMail = mail == null ? Optional.empty() : findByMail(mail);
        if (byCode.isPresent() && byMail.isPresent() && !byCode.get().getId().equals(byMail.get().getId())) {
            return answer(Reason.IDENTITY_MISMATCH, enforced);
        }
        AppUser user = byCode.or(() -> byMail).orElse(null);
        if (user == null) {
            return answer(Reason.UNKNOWN_USER, enforced);
        }

        if (project.getStatus() != Project.Status.ACTIVE) {
            return answer(Reason.PROJECT_NOT_ACTIVE, enforced);
        }
        if (project.getStatusReportPocId() == null) {
            return answer(Reason.NO_POC, enforced);
        }
        if (!project.getStatusReportPocId().equals(user.getId())) {
            return answer(Reason.NOT_POC, enforced);
        }
        LocalDate today = validity.today();
        Optional<PocValidity.Failure> failure = validity.failure(project, user, today);
        if (failure.isPresent()) {
            return answer(switch (failure.get()) {
                case USER_DELETED, USER_INACTIVE -> Reason.USER_INACTIVE;
                case PROJECT_CLOSED -> Reason.PROJECT_NOT_ACTIVE;
                case NOT_ALLOCATED -> Reason.NOT_ALLOCATED;
            }, enforced);
        }
        // The single source of truth has the last word: it is the rule the menu flag uses too.
        return validity.isFilingValid(project, user, today) ? answer(Reason.OK, enforced) : answer(Reason.NOT_POC, enforced);
    }

    private static Eligibility answer(Reason reason, boolean enforced) {
        return new Eligibility(reason == Reason.OK, reason, enforced);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** The project with this code, ignoring case; if two differ only by case, the exact-case one; otherwise none. */
    private Project findProject(String projectCode) {
        String code = blankToNull(projectCode);
        if (code == null) {
            return null;
        }
        List<Project> found = projects.findByCodeIgnoreCase(code);
        if (found.size() == 1) {
            return found.get(0);
        }
        List<Project> exact = found.stream().filter(p -> code.equals(p.getCode())).toList();
        return exact.size() == 1 ? exact.get(0) : null;
    }

    private Optional<AppUser> findByCode(String code) {
        Optional<AppUser> live = users.findByEmployeeCodeAndDeletedAtIsNull(code);
        if (live.isPresent()) {
            return live;
        }
        List<AppUser> any = users.findAllByEmployeeCode(code);
        return any.size() == 1 ? Optional.of(any.get(0)) : Optional.empty();
    }

    private Optional<AppUser> findByMail(String mail) {
        Optional<AppUser> live = users.findByEmailAndDeletedAtIsNull(mail);
        if (live.isPresent()) {
            return live;
        }
        List<AppUser> any = users.findAllByEmail(mail);
        return any.size() == 1 ? Optional.of(any.get(0)) : Optional.empty();
    }
}
