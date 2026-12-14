package com.nforceone.sync.statusreport.daily;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Persistence for Daily Reports (V121). An interface so the service's rules are tested against an in-memory fake; the real one
 * is {@link JdbcStatusReportStore} (plain JDBC, no JPA entity: a backend without V121 breaks nothing else).
 * Every date here is a business-day DATE chosen by the caller; no method reads the database's clock for a business rule.
 */
public interface StatusReportStore {

    /**
     * {@code periodDate} is the day for a Daily report and the week-ending FRIDAY for a Weekly one (whose Monday is
     * {@code periodDate - 4}); {@code reportType} is "DAILY" or "WEEKLY". A Weekly report's {@code body.date()} is its MONDAY.
     */
    record StoredReport(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                        String title, int version, boolean superseded, DailyReportBody body, Long decidedBy, String reviewComment,
                        Instant submittedAt, Instant decidedAt, Instant createdAt, Instant updatedAt, String reportType,
                        Long approverId, Instant escalatedAt) {}

    /**
     * {@code approverId} / {@code escalatedAt} (V123) say who must decide a submitted report and whether it has escalated;
     * {@code decidedByName} / {@code reviewComment} are who decided it and what they wrote. The list fills all four; the reviewers'
     * queue fills the first two.
     */
    record Row(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
               String title, Instant updatedAt, Long approverId, Instant escalatedAt, String decidedByName, String reviewComment,
               Instant submittedAt, Instant decidedAt) {

        /** The shape every list built before the reviewers' queue grew submit / decide times: those two are null. */
        public Row(long id, long projectId, String projectName, long ownerId, String ownerName, String state, LocalDate periodDate,
                   String title, Instant updatedAt, Long approverId, Instant escalatedAt, String decidedByName, String reviewComment) {
            this(id, projectId, projectName, ownerId, ownerName, state, periodDate, title, updatedAt, approverId, escalatedAt,
                    decidedByName, reviewComment, null, null);
        }
    }

    record SameContent(long id, String title, String ownerName) {}

    /** The reason the screen needs this: V121 is not in this database. Throws a 503; cheap once it has answered yes. */
    void requireSchema();

    long insert(long projectId, long ownerId, String title, DailyReportBody body, String contentHash);

    Optional<StoredReport> find(long id);

    /** Saves a Draft / Sent-back, LIVE report whose version is {@code expectedVersion}; false when nothing matched. */
    boolean update(long id, int expectedVersion, String title, DailyReportBody body, String contentHash);

    /** Deletes a Draft / Sent-back report; false when it is in any other state. */
    boolean delete(long id);

    /**
     * DRAFT / SENT_BACK -> SUBMITTED for a live report at {@code expectedVersion}; false when nothing matched. Stores who must decide
     * it ({@code approverId}, fixed now: a later change of Team Lead does not move it) and clears any earlier escalation, so the 48-hour
     * clock starts again from this submit.
     */
    boolean markSubmitted(long id, int expectedVersion, Long approverId);

    /**
     * SUBMITTED -> DRAFT for a LIVE report at {@code expectedVersion}: the POC takes back a report that nobody has decided yet. Clears the
     * submit time, the approver and any escalation, so the next submit starts the approval (and the 48-hour clock) afresh. False when
     * nothing matched (already decided, superseded, or a stale version).
     */
    boolean markWithdrawn(long id, int expectedVersion);

    /**
     * Hands a Daily DRAFT or SENT_BACK report to {@code newOwnerId} (the project's new POC taking over what the previous POC left).
     * Does not change the version, so the editor that is open keeps its place. False when the report is not live or not editable.
     */
    boolean reassignOwner(long id, long newOwnerId);

    /**
     * SUBMITTED -> APPROVED or SENT_BACK for a LIVE report at {@code expectedVersion}; false when nothing matched (wrong state,
     * superseded, or a stale version). {@code comment} is stored for a send-back and cleared for an approval.
     */
    boolean decide(long id, int expectedVersion, String newState, long decidedBy, String comment);

    /**
     * The reviewers' view: LIVE, never-draft reports (SUBMITTED, APPROVED, SENT_BACK). {@code projectIds} null = every project,
     * empty = none. {@code state} null = all three. Superseded reports are not in it.
     */
    default List<Row> reviewQueue(Collection<Long> projectIds, String state, Long projectFilter, String query) {
        return reviewQueue("DAILY", projectIds, state, projectFilter, query);
    }

    /** The same queue for one report type ("DAILY" or "WEEKLY"); a Weekly row's {@code periodDate} is its Friday. */
    default List<Row> reviewQueue(String reportType, Collection<Long> projectIds, String state, Long projectFilter, String query) {
        return reviewQueue(reportType, projectIds, state, projectFilter, query, null, null);
    }

    /**
     * The queue limited to report days in [{@code from}, {@code to}] (either may be null = open); rows carry the submit time, the
     * decider and the decision time. Newest day first, the ones still waiting before the decided ones.
     */
    default List<Row> reviewQueue(String reportType, Collection<Long> projectIds, String state, Long projectFilter, String query, LocalDate from, LocalDate to) {
        return reviewQueue(reportType, projectIds, null, state, projectFilter, query, from, to);
    }

    /**
     * SYNC-773: the same queue, plus - on top of {@code projectIds} - every report still waiting (SUBMITTED) on {@code approverId} as the approver
     * fixed at submit time, whatever project it is on and whoever leads that project now. A change of Team Lead must not strand a pending report
     * with the person it was routed to. {@code approverId} null = no such extra grant. With a non-null {@code approverId} an empty
     * {@code projectIds} is NOT an empty queue.
     */
    List<Row> reviewQueue(String reportType, Collection<Long> projectIds, Long approverId, String state, Long projectFilter, String query, LocalDate from, LocalDate to);

    /** SYNC-773: the projects with a live SUBMITTED report of this type still waiting on {@code approverId} (the approver fixed at submit time). */
    java.util.Set<Long> approverPendingProjectIds(long approverId, String reportType);

    /**
     * SYNC-843: has this person ever been the stored approver of a submitted report of the project (any type, any state)? A Team Lead who
     * was replaced keeps READING the whole project, not only the reports routed to them; deciding stays with {@code canDecide}.
     */
    boolean wasApproverIn(long userId, long projectId);

    /** One event of a report's audit trail, oldest first in {@link #history}. */
    record HistoryEvent(String action, String actorName, String capacity, String detail, Instant at) {}

    /** The audit trail of one report: submit, escalation, approve, reject (with the full comment), in order. */
    List<HistoryEvent> history(long reportId);

    /* ------------------------------------------------------------------------------------- earlier versions (V124) -------
     * Each time a report is rejected, the content that was rejected is kept as an earlier ("Superseded") version, with its rejection
     * comment. The table is optional: without it these methods do nothing / answer empty, so rejecting a report never depends on it.
     */

    /** An earlier version: the content as it was rejected, who rejected it, when, and the comment. {@code bodyJson} is the report body as JSON. */
    record VersionRecord(int versionNo, String title, String bodyJson, Instant submittedAt, Instant decidedAt, Long decidedBy,
                         String decidedByName, String comment) {}

    /**
     * Keeps the report's current decision as its next earlier version: {@code bodyJson} is the content that was decided, and the title,
     * submit time, decision time, decider and comment are copied from the report row, which must already hold the rejection.
     * Does nothing when the version table is not in this database.
     */
    default void saveVersion(long reportId, String bodyJson) {}

    /** The report's earlier versions, oldest first (empty when none, or when the table is not there). */
    default List<VersionRecord> versions(long reportId) { return List.of(); }

    /** One earlier version by its number (1 = the first rejected). */
    default Optional<VersionRecord> version(long reportId, int versionNo) { return Optional.empty(); }

    /** How many earlier versions each of these reports has (a report with none is absent from the map). */
    default Map<Long, Integer> versionCounts(Collection<Long> reportIds) { return Map.of(); }

    record Excuse(LocalDate date, String reason, long excusedBy, String excusedByName, Instant createdAt) {}

    /** Records an excuse; false when that project and day already has one. */
    boolean addExcuse(long projectId, LocalDate date, String reason, long excusedBy);

    /** Removes an excuse, answering the reason it had; empty when there was none. */
    Optional<String> removeExcuse(long projectId, LocalDate date);

    List<Excuse> excuses(long projectId, LocalDate from, LocalDate to);

    /** Retires an orphaned Draft / Sent-back report (it stays, read-only, with its owner). */
    void supersede(long id);

    /** The live report holding this project and day, other than {@code excludeId} (null = none excluded). */
    Optional<DailyReportCalendar.Filed> liveHolder(long projectId, LocalDate date, Long excludeId);

    /** Live reports of a project between two dates (any owner), by date. */
    Map<LocalDate, DailyReportCalendar.Filed> liveStates(long projectId, LocalDate from, LocalDate to);

    /** Another LIVE, SUBMITTED or APPROVED report of the same project with exactly this content hash. */
    Optional<SameContent> sameContent(long projectId, String contentHash, long excludeId);

    /** Live reports the caller owns, plus every live report of the given projects; optional project filter and search text. */
    List<Row> list(long ownerId, Collection<Long> readableProjectIds, Long projectFilter, String query);

    /**
     * Counts of the owner's live reports by state: DRAFT, SUBMITTED (waiting for the Team Lead), ESCALATED (waiting past the limit, now
     * with the PM too), APPROVED and SENT_BACK (rejected). All five are always present.
     */
    Map<String, Integer> counts(long ownerId, Long projectFilter);

    Set<LocalDate> excusedDates(long projectId, LocalDate from, LocalDate to);

    void addEvent(long projectId, Long reportId, long actorId, String action, String capacity, String detail);

    /** The project's sprint plan (V123), by sprint number; empty when nobody has planned any. */
    List<DailyReportDtos.Sprint> sprintPlan(long projectId);

    /** True when the report already has an event with this action (used to write a skipped-escalation note once, not every hour). */
    boolean hasEvent(long reportId, String action);

    /** How many events with this action the report has (a report's SUBMIT count is how many times it was submitted). */
    int countEvents(long reportId, String action);

    /* ------------------------------------------------------------------------------------- escalation (V123) */

    /** A submitted report that has waited past the limit without a first decision. */
    record Stale(long id, long projectId, long ownerId, String ownerName, String title, Long approverId, boolean weekly) {}

    /** How many hours a submitted report may wait for its Team Lead before the PM is brought in (default 48). */
    int escalationSlaHours();

    /** LIVE reports (Daily and Weekly alike) still SUBMITTED, never escalated, whose submit time is at or before {@code cutoff}. */
    List<Stale> staleForEscalation(Instant cutoff);

    /**
     * Marks the report escalated to the PM. Guarded (still SUBMITTED, live, not yet escalated) so two runs never escalate it twice;
     * it does NOT change the version, because a reviewer who already opened the report must still be able to decide it.
     */
    boolean markEscalated(long id, long escalatedToId);

    /* ------------------------------------------------------------------------------------- Weekly (V122) -------
     * The same table, report_type = 'WEEKLY'. {@code body.date()} is the week's MONDAY (period_start); period_date is that Monday + 4
     * (the Friday). A null / unparsable date is a draft with no week yet. Every query below is scoped to WEEKLY and never returns a
     * Daily row; every Daily query above is scoped to DAILY (see JdbcStatusReportStore).
     */

    long insertWeekly(long projectId, long ownerId, String title, DailyReportBody body, String contentHash);

    /** Saves a Draft / Sent-back, LIVE WEEKLY report at {@code expectedVersion}; false when nothing matched (including a Daily id). */
    boolean updateWeekly(long id, int expectedVersion, String title, DailyReportBody body, String contentHash);

    /** The live WEEKLY report holding this project and week (its Monday), other than {@code excludeId}. */
    Optional<DailyReportCalendar.Filed> weeklyHolder(long projectId, LocalDate monday, Long excludeId);

    /** Live WEEKLY reports of a project whose Monday is in [fromMonday, toMonday], keyed by Monday. */
    Map<LocalDate, DailyReportCalendar.Filed> weeklyStates(long projectId, LocalDate fromMonday, LocalDate toMonday);

    /** Another LIVE, SUBMITTED or APPROVED WEEKLY report of the same project with exactly this content hash. */
    Optional<SameContent> weeklySameContent(long projectId, String contentHash, long excludeId);

    /** Live WEEKLY reports the caller owns plus every live WEEKLY report of the given projects. */
    List<Row> weeklyList(long ownerId, Collection<Long> readableProjectIds, Long projectFilter, String query);

    /** Counts of the owner's live WEEKLY reports by state (DRAFT, SUBMITTED, APPROVED, SENT_BACK always present). */
    Map<String, Integer> weeklyCounts(long ownerId, Long projectFilter);
}
