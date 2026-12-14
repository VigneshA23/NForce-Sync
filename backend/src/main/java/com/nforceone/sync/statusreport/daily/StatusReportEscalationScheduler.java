package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.Project;
import com.nforceone.sync.project.ProjectRepository;
import com.nforceone.sync.statusreport.daily.StatusReportStore.Stale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Five-minute job: a submitted Status Report that its Team Lead has not decided within
 * {@code business_rule_config.status_report_escalation_sla_hours} (48 by default) is escalated to the project's PM, who may then
 * approve or send it back alongside the Team Lead (the first decision wins).
 *
 * <p>Same shape as the EOD {@code EscalationScheduler}: the clock is the submit time ({@code submitted_at}, restarted by every
 * resubmit), a report is escalated once ({@code escalated_at} is set and never touched again), the PM and the Team Lead are told
 * after commit, and a report that cannot be escalated is skipped with one note on its history, not one per hour:
 * <ul>
 *   <li>the project has no active PM ({@code ESCALATION_SKIPPED_NO_PM});</li>
 *   <li>the PM is the report's owner ({@code ESCALATION_SKIPPED_PM_IS_OWNER}), so nobody else is left to ask;</li>
 *   <li>the PM already is the stored approver (the POC was the Team Lead): nothing to escalate, no note.</li>
 * </ul>
 * Admins and Super Admins never decide, so they are never an escalation target.
 */
@Component
public class StatusReportEscalationScheduler {

    private static final Logger log = LoggerFactory.getLogger(StatusReportEscalationScheduler.class);

    public static final String ACTION_ESCALATE = "ESCALATE";
    public static final String ACTION_SKIPPED_NO_PM = "ESCALATION_SKIPPED_NO_PM";
    public static final String ACTION_SKIPPED_PM_IS_OWNER = "ESCALATION_SKIPPED_PM_IS_OWNER";

    private final StatusReportStore store;
    private final ProjectRepository projects;
    private final BusinessClock clock;
    private final ApplicationEventPublisher events;

    public StatusReportEscalationScheduler(StatusReportStore store, ProjectRepository projects, BusinessClock clock, ApplicationEventPublisher events) {
        this.store = store;
        this.projects = projects;
        this.clock = clock;
        this.events = events;
    }

    /**
     * Every 5 minutes, not hourly (SYNC-842): the SLA clock is the exact submit time, so an hourly run made a report that was
     * 1h old at 15:32 wait until 17:00 (~88 min). Now it is escalated at most 5 minutes after the configured limit. The query is
     * cheap (indexed on state / escalated_at) and {@link StatusReportStore#markEscalated} is idempotent, so more runs are safe.
     */
    @Scheduled(cron = "0 */5 * * * *")
    @Transactional
    public void escalateStaleReports() {
        int n = escalateStale();
        if (n > 0) log.info("StatusReportEscalationScheduler: escalated {} report(s) to the PM.", n);
    }

    /** @return how many reports were escalated by this run */
    @Transactional
    public int escalateStale() {
        store.requireSchema();
        int hours = store.escalationSlaHours();
        Instant cutoff = clock.instant().minus(hours, ChronoUnit.HOURS);
        List<Stale> stale = store.staleForEscalation(cutoff);
        int count = 0;
        for (Stale s : stale) {
            if (tryEscalate(s, hours)) count++;
        }
        return count;
    }

    private boolean tryEscalate(Stale s, int hours) {
        Project project = projects.findById(s.projectId()).orElse(null);
        if (project == null) return false;
        AppUser pm = project.getPm();
        if (!StatusReportPolicy.isActive(pm)) {   // the PM is per project, any system role
            noteSkip(s, ACTION_SKIPPED_NO_PM, "the project has no active Project Manager");
            return false;
        }
        if (s.approverId() != null && s.approverId() == pm.getId()) return false;   // already with the PM
        if (pm.getId() == s.ownerId()) {
            noteSkip(s, ACTION_SKIPPED_PM_IS_OWNER, "the Project Manager owns this report");
            return false;
        }
        if (!store.markEscalated(s.id(), pm.getId())) return false;                 // another run or a decision got there first
        store.addEvent(project.getId(), s.id(), pm.getId(), ACTION_ESCALATE, "system", "no decision after " + hours + "h; escalated to " + pm.getFullName());
        events.publishEvent(new StatusReportNotice(StatusReportNotice.Kind.ESCALATED, s.id(), project.getId(), -1L, "System",
                s.ownerId(), s.ownerName(), s.title(), null, s.approverId(), s.weekly(), null, hours));
        return true;
    }

    /** One note per report and reason: the hourly run meets a skipped report again and again. */
    private void noteSkip(Stale s, String action, String why) {
        if (store.hasEvent(s.id(), action)) return;
        store.addEvent(s.projectId(), s.id(), s.ownerId(), action, "system", "not escalated: " + why);
    }
}
