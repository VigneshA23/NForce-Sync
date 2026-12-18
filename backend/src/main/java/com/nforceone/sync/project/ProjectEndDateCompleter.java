package com.nforceone.sync.project;

import com.nforceone.sync.config.BusinessClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * SYNC-924: a project becomes COMPLETED on its configured end date itself. Every 15 minutes (so shortly after midnight in the BUSINESS zone), every
 * ACTIVE or ON_HOLD project whose end date is today or earlier is set to COMPLETED ({@link ProjectEndDateCompleterStartup} also runs it when
 * the application starts, to catch up after downtime). An INACTIVE project is left as it is, and a project with no end date is never touched.
 *
 * <p>Completing a project is the same state an Admin sets in Edit Project, so everything that follows is the existing rules: its Status Report
 * POC is kept (SYNC-922) but can no longer file, and an employee allocated only to it no longer has a project EOD. Pending EOD approvals do
 * not stop it (they do not depend on the project's status), unlike the manual Edit, which asks for them to be resolved first. Each project is
 * done in its OWN new transaction, so one failure does not stop the others. Turn it off with {@code app.project-end-date.auto-complete.enabled=false}.
 */
@Component
@ConditionalOnProperty(name = ProjectEndDateCompleter.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
public class ProjectEndDateCompleter {

    public static final String ENABLED_PROPERTY = "app.project-end-date.auto-complete.enabled";

    private static final Logger log = LoggerFactory.getLogger(ProjectEndDateCompleter.class);
    static final Set<Project.Status> OPEN = Set.of(Project.Status.ACTIVE, Project.Status.ON_HOLD);

    private final ProjectRepository projectRepository;
    private final BusinessClock clock;
    private final TransactionTemplate perProject;

    public ProjectEndDateCompleter(ProjectRepository projectRepository, BusinessClock clock, PlatformTransactionManager transactionManager) {
        this.projectRepository = projectRepository;
        this.clock = clock;
        this.perProject = new TransactionTemplate(transactionManager);
        this.perProject.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Every 15 minutes (business zone), so a project is Completed within minutes of its end date even if the app was down at midnight. */
    @Scheduled(cron = "0 */15 * * * *", zone = "${app.business-zone:" + BusinessClock.DEFAULT_ZONE + "}")
    public void daily() {
        run("daily");
    }

    /** Runs now for the business day; never throws. */
    public void run(String trigger) {
        try {
            int done = complete(clock.today());
            log.info("Project end-date completion ({}): {} completed", trigger, done);
        } catch (Exception e) {
            log.error("Project end-date completion ({}) failed: {}", trigger, e.toString(), e);
        }
    }

    /** Completes every open project whose end date is {@code today} or earlier; returns how many were completed. */
    public int complete(LocalDate today) {
        List<Project> due = projectRepository.findByStatusInAndEndDateLessThanEqual(OPEN, today);
        int done = 0;
        for (Project p : due) {
            Long id = p.getId();
            try {
                Boolean did = perProject.execute(status -> completeOne(id, today));
                if (Boolean.TRUE.equals(did)) done++;
            } catch (Exception e) {
                log.error("Could not complete project {} on its end date: {}", id, e.toString(), e);
            }
        }
        return done;
    }

    private boolean completeOne(Long id, LocalDate today) {
        Project project = projectRepository.findById(id).orElse(null);
        if (project == null || !OPEN.contains(project.getStatus()) || project.getEndDate() == null || project.getEndDate().isAfter(today)) return false;
        project.setStatus(Project.Status.COMPLETED);
        projectRepository.save(project);
        return true;
    }
}
