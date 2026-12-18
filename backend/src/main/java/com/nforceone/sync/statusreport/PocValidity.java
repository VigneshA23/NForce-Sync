package com.nforceone.sync.statusreport;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.config.BusinessClock;
import com.nforceone.sync.project.AllocationRepository;
import com.nforceone.sync.project.Project;

import java.time.LocalDate;
import java.util.Optional;

/**
 * THE validity rule for a Status Report POC, in one place: a person may hold the POC of a project only while
 * <ol>
 *   <li>they are not soft-deleted,</li>
 *   <li>they are ACTIVE,</li>
 *   <li>they are allocated to THAT project today, through ANY of their allocation rows
 *       ({@link AllocationRepository#ALLOCATED_ON}: the window has started and not ended, both ends inclusive) - except on a CLOSED
 *       project (COMPLETED or INACTIVE): SYNC-922, the POC stays as it was, so the allocation is not asked for any more.</li>
 * </ol>
 * The project's status is NOT part of keeping the POC (SYNC-922): an On Hold, Inactive or Completed project keeps its POC, who can still
 * read the reports; only FILING needs the project to be ACTIVE ({@link #isFilingValid}).
 * The failures are reported in exactly that order. Everything that asks the question goes through here, so they cannot
 * disagree: choosing a POC (StatusReportPocPolicy), the Story 3 hooks that clear a POC when its holder stops qualifying, the
 * daily re-check, and — Story 4 — any read that must not trust a stored POC that has not been cleared yet (there is a window
 * between midnight, when an allocation ends, and the daily job).
 *
 * <p>{@code today} is always the business day (BusinessClock), never the JVM's. Stateless: safe to construct more than once.
 */
@org.springframework.stereotype.Component
public class PocValidity {

    /** Why a person does not (or no longer) qualify; the order of the constants is the order the rule checks them. */
    public enum Failure { USER_DELETED, USER_INACTIVE, PROJECT_CLOSED, NOT_ALLOCATED }

    private final AllocationRepository allocationRepository;
    private final BusinessClock clock;

    public PocValidity(AllocationRepository allocationRepository, BusinessClock clock) {
        this.allocationRepository = allocationRepository;
        this.clock = clock;
    }

    /** The business day the rule is judged on. */
    public LocalDate today() {
        return clock.today();
    }

    /** The one "allocated today" question: is this person allocated to this project on {@code day}, through any row? */
    public boolean allocatedOn(Long projectId, Long userId, LocalDate day) {
        return allocationRepository.isAllocatedOn(projectId, userId, day);
    }

    /**
     * The person-level half of the rule: not deleted, ACTIVE, allocated on {@code day}. It says nothing about the project's
     * status — choosing a POC checks that first, on its own (StatusReportPocPolicy.requireChangeable).
     */
    public Optional<Failure> personFailure(Project project, AppUser user, LocalDate day) {
        if (user.getDeletedAt() != null) return Optional.of(Failure.USER_DELETED);
        if (user.getStatus() != AppUser.Status.ACTIVE) return Optional.of(Failure.USER_INACTIVE);
        if (!allocatedOn(project.getId(), user.getId(), day)) return Optional.of(Failure.NOT_ALLOCATED);
        return Optional.empty();
    }

    /** The whole rule: the first thing, in the documented order, that stops this person being this project's POC. A closed project never does (SYNC-922). */
    public Optional<Failure> failure(Project project, AppUser user, LocalDate day) {
        if (user.getDeletedAt() != null) return Optional.of(Failure.USER_DELETED);
        if (user.getStatus() != AppUser.Status.ACTIVE) return Optional.of(Failure.USER_INACTIVE);
        if (isClosed(project)) return Optional.empty();       // history stays with the POC: no allocation needed, nothing is cleared
        if (!allocatedOn(project.getId(), user.getId(), day)) return Optional.of(Failure.NOT_ALLOCATED);
        return Optional.empty();
    }

    /** For the daily re-check's audit reason only: had this person's allocation on the project simply run out before {@code day}? */
    public boolean allocationEndedBefore(Long projectId, Long userId, LocalDate day) {
        return allocationRepository.existsEndedBefore(projectId, userId, day);
    }

    /**
     * FILING validity: may this person file status reports for this project today? The retention rule above PLUS the project
     * must be ACTIVE and not past its end date (SYNC-924) — an ON_HOLD project keeps its POC but nobody files for it. Used by pocProjectIds, the menu flag and the
     * status-app endpoint; the sweep and the hooks keep using {@link #failure}.
     */
    public boolean isFilingValid(Project project, AppUser user, LocalDate day) {
        return project.getStatus() == Project.Status.ACTIVE && !hasEnded(project, day) && failure(project, user, day).isEmpty();
    }

    /** SYNC-924: the project's end date has come (the end date itself counts), so nothing more can be filed even if its status has not been switched yet. */
    public static boolean hasEnded(Project project, LocalDate day) {
        return project.getEndDate() != null && !day.isBefore(project.getEndDate());
    }

    public static boolean isClosed(Project project) {
        return project.getStatus() == Project.Status.COMPLETED || project.getStatus() == Project.Status.INACTIVE;
    }
}
