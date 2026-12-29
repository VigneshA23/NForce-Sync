package com.nforceone.sync.ai.data;

import com.nforceone.sync.ai.contract.AssistantRequestContext;
import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.auth.AppUserRepository;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.PocCapabilityService;
import com.nforceone.sync.statusreport.admin.AdminStatusReportDtos;
import com.nforceone.sync.statusreport.admin.AdminStatusReportService;
import com.nforceone.sync.statusreport.daily.DailyReportDtos.ReviewRow;
import com.nforceone.sync.statusreport.daily.StatusReportReviewService;
import com.nforceone.sync.statusreport.daily.WeeklyReportDtos;
import com.nforceone.sync.statusreport.daily.WeeklyReportService;
import com.nforceone.sync.statusreport.views.MyStatusHistoryService;
import com.nforceone.sync.statusreport.views.ScopedStatusReportDtos;
import com.nforceone.sync.statusreport.views.ScopedStatusReportService;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Daily and Weekly Status Report live-data providers (SYNC-832). Read-only. Each one calls the SAME service method the matching screen
 * calls, with only the caller's own email, so the screens' access rules (project scope, POC validity, replaced-Team-Lead rule, drafts)
 * apply unchanged. The one exception is the Admin list, whose service has no actor check of its own: that provider is gated on the
 * ADMIN / SUPERADMIN role instead. A 403 from a screen service means "nothing this user may see" and contributes no section.
 *
 * <p>Provider ids use one family per access capacity ({@code srpoc}, {@code srlead}, {@code srpm}, {@code srweekly}, {@code sradmin})
 * so the per-turn diversity rule gives each capacity of a multi-role user a slot.
 */
final class StatusReportDataProviders {

    private StatusReportDataProviders() {
    }

    static final String MODULE = "status-report";
    /** Most rows put in the prompt per provider; the rest is summarised as a count. */
    static final int MAX_ROWS = 15;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private static final String SCOPE_NOTE = "These are the only status reports this user may see. For any other project or report, say you cannot share that information.";

    static String date(LocalDate d) {
        return d == null ? "?" : d.format(DATE);
    }

    static String state(String raw) {
        if (raw == null) return "unknown";
        return switch (raw) {
            case "DRAFT" -> "Draft";
            case "SUBMITTED", "PENDING" -> "Pending approval";
            case "PENDING_TL" -> "Pending Team Lead";
            case "PENDING_PM" -> "Pending PM (the POC is the Team Lead)";
            case "ESCALATED", "ESCALATED_PM" -> "Escalated to the PM (no decision within the configured escalation time)";
            case "APPROVED" -> "Approved";
            case "SENT_BACK", "REJECTED" -> "Rejected";
            default -> raw;
        };
    }

    private static String decided(String by, String role, java.time.Instant at) {
        if (by == null || by.isBlank()) return "";
        StringBuilder s = new StringBuilder(" by ").append(by);
        if (role != null && !role.isBlank()) s.append(" (").append(role).append(')');
        if (at != null) s.append(" on ").append(at.atZone(java.time.ZoneId.of("UTC")).toLocalDate().format(DATE));
        return s.toString();
    }

    /** Per type and project state totals over EVERY row (not just the listed ones), so a model cannot read "all Approved" off a capped list. */
    static final class Tally {
        private final java.util.Map<String, java.util.Map<String, Integer>> byKey = new java.util.TreeMap<>();

        void add(String type, String project, String stateLabel) {
            byKey.computeIfAbsent(type + " | " + project, k -> new java.util.LinkedHashMap<>()).merge(stateLabel, 1, Integer::sum);
        }

        String line() {
            if (byKey.isEmpty()) return "";
            StringBuilder s = new StringBuilder("Totals by state per project, counting ALL rows (not only the listed ones): ");
            byKey.forEach((k, v) -> s.append(k).append(" = ").append(v.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).collect(java.util.stream.Collectors.joining(", "))).append("; "));
            s.append("Always mention every state that has a count above zero (for example Rejected as well as Approved); never say all reports are in one state unless the totals show only that state.");
            return s.toString();
        }
    }

    static Optional<String> render(String heading, List<String> lines, Tally tally) {
        return render(tally == null || tally.line().isEmpty() ? heading : heading + "\n" + tally.line(), lines);
    }

    /** Header, up to {@link #MAX_ROWS} lines, then "and N more". Empty input gives no section. */
    static Optional<String> render(String heading, List<String> lines) {
        if (lines.isEmpty()) return Optional.empty();
        StringBuilder out = new StringBuilder(heading).append('\n').append(SCOPE_NOTE);
        lines.stream().limit(MAX_ROWS).forEach(l -> out.append("\n- ").append(l));
        if (lines.size() > MAX_ROWS) out.append("\n- and ").append(lines.size() - MAX_ROWS).append(" more (older) not shown.");
        return Optional.of(out.toString());
    }

    /** A screen 403 means this user has nothing to see there: no section, no hint that anything exists. */
    private static Optional<String> guarded(java.util.function.Supplier<Optional<String>> call) {
        try {
            return call.get();
        } catch (ResponseStatusException e) {
            return Optional.empty();
        }
    }

    private static List<String> map(List<ScopedStatusReportDtos.Row> rows) {
        return rows.stream().map(r -> r.projectName() + " | " + date(r.reportDate()) + " | " + state(r.state()) + " | POC " + r.pocName()
                + (r.decidedByName() != null ? " | decided" + decided(r.decidedByName(), r.decidedByRole(), r.decidedAt()) : "")
                + (r.canDecide() ? " | this user can decide it" : "")
                + (r.rejectionComment() != null && "REJECTED".equals(r.state()) ? " | reason: " + r.rejectionComment() : "")).toList();
    }

    private static Tally tallyOf(List<ScopedStatusReportDtos.Row> rows) {
        Tally t = new Tally();
        rows.forEach(r -> t.add("Daily", r.projectName(), state(r.state())));
        return t;
    }

    private static String counts(Map<String, Integer> counts) {
        return counts == null || counts.isEmpty() ? "" : " Counts: " + counts + ".";
    }

    /* -------------------------------------------------------------------------------------------- POC */

    @Component
    static class PocReportsProvider implements AssistantDataProvider {
        private final MyStatusHistoryService daily;
        private final WeeklyReportService weekly;

        PocReportsProvider(MyStatusHistoryService daily, WeeklyReportService weekly) {
            this.daily = daily;
            this.weekly = weekly;
        }

        @Override public String id() { return "srpoc.mine"; }
        @Override public String title() { return "Your status reports as a POC (Daily and Weekly)"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(); }
        @Override public Set<String> audienceCapabilities() { return Set.of(CAPABILITY_STATUS_POC); }
        @Override public Set<String> modules() { return Set.of(MODULE); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<String> lines = new ArrayList<>();
            Tally tally = new Tally();
            guarded(() -> {
                daily.list(context.email(), new MyStatusHistoryService.Filters(null, null, null, null)).rows().forEach(r -> {
                        tally.add("Daily", r.projectName(), state(r.state()));
                        lines.add("Daily | " + r.projectName() + " | " + date(r.reportDate()) + " | " + state(r.state())
                                + (r.reviewer() != null ? " | reviewer/decided by " + r.reviewer() : "")
                                + (r.rejectionComment() != null ? " | reason: " + r.rejectionComment() : ""));
                });
                return Optional.empty();
            });
            guarded(() -> {
                weekly.list(context.email(), null, null).forEach(r -> {
                        tally.add("Weekly", r.projectName(), state(r.state()));
                        lines.add("Weekly | " + r.projectName() + " | week " + date(r.weekStart()) + " to " + date(r.weekEnd()) + " | " + state(r.state()));
                });
                return Optional.empty();
            });
            return render("Status reports you filed as a POC, newest first.", lines, tally);
        }
    }

    /* ----------------------------------------------------------------------------------- Team Lead / PM */

    @Component
    static class LeadReportsProvider implements AssistantDataProvider {
        private final ScopedStatusReportService scoped;

        LeadReportsProvider(ScopedStatusReportService scoped) {
            this.scoped = scoped;
        }

        @Override public String id() { return "srlead.team"; }
        @Override public String title() { return "Daily status reports of the projects you lead"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(); }
        @Override public Set<String> audienceCapabilities() { return Set.of(CAPABILITY_LEADS_PROJECT); }
        @Override public Set<String> modules() { return Set.of(MODULE); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            return guarded(() -> {
                var res = scoped.list(context.email(), "tl", new ScopedStatusReportDtos.Filters(null, null, null, null, null));
                return render("Daily status reports of the projects you lead as Team Lead." + counts(res.counts()), map(res.rows()), tallyOf(res.rows()));
            });
        }
    }

    @Component
    static class PmReportsProvider implements AssistantDataProvider {
        private final ScopedStatusReportService scoped;

        PmReportsProvider(ScopedStatusReportService scoped) {
            this.scoped = scoped;
        }

        @Override public String id() { return "srpm.team"; }
        @Override public String title() { return "Daily status reports of the projects you manage"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(); }
        @Override public Set<String> audienceCapabilities() { return Set.of(CAPABILITY_MANAGES_PROJECT); }
        @Override public Set<String> modules() { return Set.of(MODULE); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            return guarded(() -> {
                var res = scoped.list(context.email(), "pm", new ScopedStatusReportDtos.Filters(null, null, null, null, null));
                return render("Daily status reports of the projects you manage as PM." + counts(res.counts()), map(res.rows()), tallyOf(res.rows()));
            });
        }
    }

    /** Weekly reports waiting on / decided by the caller as Team Lead or PM: the review queue is the screen's own scope. */
    @Component
    static class WeeklyReviewProvider implements AssistantDataProvider {
        private final StatusReportReviewService review;

        WeeklyReviewProvider(StatusReportReviewService review) {
            this.review = review;
        }

        @Override public String id() { return "srweekly.review"; }
        @Override public String title() { return "Weekly status reports in your review scope"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(); }
        @Override public Set<String> audienceCapabilities() { return Set.of(CAPABILITY_LEADS_PROJECT, CAPABILITY_MANAGES_PROJECT); }
        @Override public Set<String> modules() { return Set.of(MODULE); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            return guarded(() -> {
                List<ReviewRow> rows = review.queue(context.email(), "weekly", null, null, null);
                return render("Weekly status reports of your projects, newest first.", rows.stream().map(r ->
                        r.projectName() + " | week " + date(r.periodStart()) + " to " + date(r.periodDate()) + " | " + state(r.escalated() && "SUBMITTED".equals(r.state()) ? "ESCALATED" : r.state())
                                + " | POC " + r.ownerName()
                                + (r.decidedByName() != null ? " | decided by " + r.decidedByName() : (r.approverName() != null ? " | waiting on " + r.approverName() : ""))
                                + (r.canDecide() ? " | this user can decide it" : "")).toList());
            });
        }
    }

    /* ------------------------------------------------------------------------------- Admin / Super Admin */

    @Component
    static class AdminReportsProvider implements AssistantDataProvider {
        private static final int WINDOW_DAYS = 14;
        private final AdminStatusReportService admin;

        AdminReportsProvider(AdminStatusReportService admin) {
            this.admin = admin;
        }

        @Override public String id() { return "sradmin.all"; }
        @Override public String title() { return "Submitted status reports across all projects (last 14 days)"; }
        @Override public Set<AppUser.Role> audienceRoles() { return Set.of(AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN); }
        @Override public Set<String> modules() { return Set.of(MODULE); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            // the service has no actor check of its own (its controller is @PreAuthorize): gate here too, whatever the registry says
            if (context.role() != AppUser.Role.ADMIN && context.role() != AppUser.Role.SUPERADMIN) return Optional.empty();
            String from = LocalDate.now().minusDays(WINDOW_DAYS).toString();
            List<String> lines = new ArrayList<>();
            Tally tally = new Tally();
            for (String type : List.of("daily", "weekly")) {
                guarded(() -> {
                    AdminStatusReportDtos.ListResponse r = admin.list(type,
                            new AdminStatusReportDtos.Filters(null, null, null, null, null, from, null, null));
                    r.rows().forEach(x -> { tally.add(Character.toUpperCase(type.charAt(0)) + type.substring(1), x.projectName(), state(x.state())); lines.add(Character.toUpperCase(type.charAt(0)) + type.substring(1) + " | " + x.projectName() + " | "
                            + ("weekly".equals(type) ? "week " + date(x.periodStart()) + " to " + date(x.periodDate()) : date(x.periodDate()))
                            + " | " + state(x.state()) + " | POC " + x.pocName() + " | TL " + x.tlName() + " | PM " + x.pmName()
                            + (x.decidedByName() != null ? " | decided" + decided(x.decidedByName(), x.decidedByRole(), x.decidedAt()) : "")); });
                    return Optional.empty();
                });
            }
            return render("Submitted Daily and Weekly status reports of all projects, last " + WINDOW_DAYS + " days. Admins and Super Admins read only; they do not decide reports.", lines, tally);
        }
    }

    /**
     * "Who am I on which project": the caller's own per-project roles (POC, Team Lead, PM). Needed because POC / Team Lead / PM are
     * project assignments, not system roles, so a POC with no reports yet would otherwise be told they are "just an Employee".
     * Own identity only; reads the same sources the nav and the screens use.
     */
    @Component
    static class ProjectRolesProvider implements AssistantDataProvider {
        private final AppUserRepository users;
        private final PocCapabilityService pocCapability;
        private final ProjectRepository projects;

        ProjectRolesProvider(AppUserRepository users, PocCapabilityService pocCapability, ProjectRepository projects) {
            this.users = users;
            this.pocCapability = pocCapability;
            this.projects = projects;
        }

        @Override public String id() { return "srroles.mine"; }
        @Override public String title() { return "My project roles (POC, Team Lead, PM)"; }
        @Override public Set<AppUser.Role> audienceRoles() {
            return Set.of(AppUser.Role.EMPLOYEE, AppUser.Role.PM, AppUser.Role.ADMIN, AppUser.Role.SUPERADMIN);
        }
        @Override public Set<String> modules() { return Set.of(MODULE, "roles"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            Optional<AppUser> user = users.findById(context.userId());
            if (user.isEmpty()) return Optional.empty();
            List<Long> pocIds = pocCapability.forUser(user.get()).pocProjectIds();
            List<String> poc = pocIds.isEmpty() ? List.of()
                    : projects.findAllById(pocIds).stream().map(Project::getName).sorted().toList();
            List<String> lead = projects.findByLeadIdOrderByNameAsc(context.userId()).stream().map(Project::getName).toList();
            List<String> pm = projects.findByPmIdOrderByNameAsc(context.userId()).stream().map(Project::getName).toList();

            StringBuilder s = new StringBuilder("System role: ").append(context.roleLabel()).append(". ");
            if (poc.isEmpty() && lead.isEmpty() && pm.isEmpty()) {
                s.append("This user is not the POC, Team Lead or PM of any project right now.");
            } else {
                s.append("Project assignments right now: ");
                List<String> parts = new ArrayList<>();
                if (!poc.isEmpty()) parts.add("status report POC of " + String.join(", ", poc));
                if (!lead.isEmpty()) parts.add("Team Lead of " + String.join(", ", lead));
                if (!pm.isEmpty()) parts.add("PM of " + String.join(", ", pm));
                s.append(String.join("; ", parts)).append(". POC, Team Lead and PM are per-project roles on top of the system role.");
            }
            return Optional.of(s.toString());
        }
    }
}
