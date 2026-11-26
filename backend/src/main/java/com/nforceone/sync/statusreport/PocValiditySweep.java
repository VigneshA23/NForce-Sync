package com.nforceone.sync.statusreport;

import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.ProjectRepository;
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

/**
 * The backstop for Status Report POCs: once a day, re-checks EVERY project that has one against the full rule
 * ({@link PocValidity}: person not deleted and ACTIVE, project ACTIVE or ON_HOLD, allocated today) and clears the ones that no
 * longer qualify. Catches everything the hooks cannot: an allocation that simply ran out at midnight, a change made by SQL or
 * by a teammate's backend that does not have the hooks (the shared database is used by mixed builds), a missed trigger.
 *
 * <p>Runs at 00:05 in the BUSINESS zone ({@code app.business-zone}, the same property BusinessClock reads), shortly after
 * the day an allocation ended on has turned over. {@link PocValiditySweepStartup} also runs it once when the application
 * starts, to catch up after downtime. Between midnight and 00:05 (and after any downtime) a stored POC may still be one that no
 * longer qualifies, so anything that must not trust a stale POC applies {@link PocValidity} when it reads.
 *
 * <p>Each project is cleared in its OWN new transaction: one failure does not stop or undo the others. The clear goes through
 * the same compare-and-increment as every other change (actor: the system), so if a person or another instance changed the
 * POC first, this one writes nothing — no audit row, no notice. Turn the whole thing off with
 * {@code app.status-report-poc.sweep.enabled=false} (default true); the test resources do.
 */
@Component
@ConditionalOnProperty(name = PocValiditySweep.ENABLED_PROPERTY, havingValue = "true", matchIfMissing = true)
public class PocValiditySweep {

    public static final String ENABLED_PROPERTY = "app.status-report-poc.sweep.enabled";

    private static final Logger log = LoggerFactory.getLogger(PocValiditySweep.class);

    private final ProjectRepository projectRepository;
    private final PocAutoClearer clearer;
    private final BusinessClock clock;
    private final TransactionTemplate perProject;

    public PocValiditySweep(ProjectRepository projectRepository, PocAutoClearer clearer, BusinessClock clock,
                            PlatformTransactionManager transactionManager) {
        this.projectRepository = projectRepository;
        this.clearer = clearer;
        this.clock = clock;
        this.perProject = new TransactionTemplate(transactionManager);
        this.perProject.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 00:05 every day, business zone. The zone is the BusinessClock property, never the JVM's. */
    @Scheduled(cron = "0 5 0 * * *", zone = "${app.business-zone:" + BusinessClock.DEFAULT_ZONE + "}")
    public void daily() {
        run("daily");
    }

    /** Runs now for the business day; used by the daily trigger and the startup catch-up. Never throws. */
    public void run(String trigger) {
        try {
            int cleared = sweep(clock.today());
            log.info("Status Report POC re-check ({}): {} cleared", trigger, cleared);
        } catch (Exception e) {
            log.error("Status Report POC re-check ({}) failed: {}", trigger, e.toString(), e);
        }
    }

    /**
     * Re-checks every project that has a POC as of {@code today}; returns how many were cleared. Projects are taken in ascending
     * id, each in its own transaction; one that fails is logged and skipped.
     */
    public int sweep(LocalDate today) {
        List<Long> projectIds = projectRepository.findProjectIdsWithPoc();
        int cleared = 0;
        for (Long projectId : projectIds) {
            try {
                Boolean did = perProject.execute(status -> clearer.revalidate(projectId, today));
                if (Boolean.TRUE.equals(did)) cleared++;
            } catch (Exception e) {
                log.error("Status Report POC re-check of project {} failed: {}", projectId, e.toString(), e);
            }
        }
        return cleared;
    }
}
