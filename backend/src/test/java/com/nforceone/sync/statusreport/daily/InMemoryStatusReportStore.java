package com.nforceone.sync.statusreport.daily;

import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A faithful in-memory stand-in for the V121 tables, for the service tests: same guards (state, version, superseded), same
 * one-live-report-per-project-per-day uniqueness (it throws DuplicateKeyException like the unique index would), same
 * "SUBMITTED / APPROVED, live, same project" rule for identical content.
 */
final class InMemoryStatusReportStore implements StatusReportStore {

    static final class Rec {
        long id, projectId, ownerId;
        String state = "DRAFT";
        LocalDate period;
        String title;
        int version;
        boolean superseded;
        DailyReportBody body;
        String hash;
        Long decidedBy;
        String reviewComment;
        Long approverId;
        Instant escalatedAt;
        Instant submittedAt;
    }

    int slaHours = 48;
    final Map<Long, List<DailyReportDtos.Sprint>> sprints = new HashMap<>();

    @Override public List<DailyReportDtos.Sprint> sprintPlan(long projectId) { return sprints.getOrDefault(projectId, List.of()); }

    /** Pretends the report was submitted at this moment (the in-memory store has no clock of its own). */
    void submittedAt(long id, Instant at) { recs.get(id).submittedAt = at; }

    @Override public boolean hasEvent(long reportId, String action) {
        return events.stream().anyMatch(e -> e.startsWith(action + ":") && e.split(":")[2].equals(String.valueOf(reportId)));
    }

    @Override public int escalationSlaHours() { return slaHours; }

    @Override
    public List<Stale> staleForEscalation(Instant cutoff) {
        List<Stale> out = new ArrayList<>();
        for (Rec r : recs.values()) {
            if (!r.state.equals("SUBMITTED") || r.superseded || r.escalatedAt != null || r.submittedAt == null || r.submittedAt.isAfter(cutoff)) continue;
            out.add(new Stale(r.id, r.projectId, r.ownerId, userNames.getOrDefault(r.ownerId, "User " + r.ownerId), r.title, r.approverId));
        }
        return out;
    }

    @Override
    public boolean markEscalated(long id, long escalatedToId) {
        Rec r = recs.get(id);
        if (r == null || !r.state.equals("SUBMITTED") || r.superseded || r.escalatedAt != null) return false;
        r.escalatedAt = Instant.parse("2026-11-28T05:00:00Z");
        return true;
    }

    /** What the 48-hour job does to a stale report: marks it escalated so the PM may decide it too. */
    void escalate(long id) { recs.get(id).escalatedAt = Instant.parse("2026-11-28T05:00:00Z"); }

    final Map<Long, Rec> recs = new LinkedHashMap<>();
    final Map<Long, String> projectNames = new HashMap<>();
    final Map<Long, String> userNames = new HashMap<>();
    final Map<Long, Set<LocalDate>> excused = new HashMap<>();
    final List<String> events = new ArrayList<>();
    private long next = 100;

    @Override public void requireSchema() {}

    @Override
    public long insert(long projectId, long ownerId, String title, DailyReportBody b, String hash) {
        LocalDate date = DailyReportValidator.parseDate(b.date());
        checkUnique(projectId, date, null);
        Rec r = new Rec();
        r.id = next++;
        r.projectId = projectId; r.ownerId = ownerId; r.title = title; r.period = date; r.body = b; r.hash = hash;
        recs.put(r.id, r);
        return r.id;
    }

    private void checkUnique(long projectId, LocalDate date, Long self) {
        if (date == null) return;
        for (Rec o : recs.values()) {
            if (o.projectId == projectId && date.equals(o.period) && !o.superseded && (self == null || o.id != self)) {
                throw new DuplicateKeyException("uq_status_report_live_day");
            }
        }
    }

    private StoredReport view(Rec r) {
        DailyReportBody b = r.body;
        DailyReportBody withVersion = new DailyReportBody(b.projectId(), b.sprint(), b.sprintStart(), b.sprintEnd(), b.date(), b.preparedBy(), b.reviewedBy(),
                b.status(), b.summary(), b.scope(), b.devSummary(), b.qaSummary(), b.tests(), b.defects(), b.blockers(), b.plan(), (long) r.version);
        return new StoredReport(r.id, r.projectId, projectNames.getOrDefault(r.projectId, "P" + r.projectId), r.ownerId,
                userNames.getOrDefault(r.ownerId, "User " + r.ownerId), r.state, r.period, r.title, r.version, r.superseded, withVersion,
                r.decidedBy, r.reviewComment, null, null, Instant.EPOCH, Instant.EPOCH, r.approverId, r.escalatedAt);
    }

    @Override public Optional<StoredReport> find(long id) { return Optional.ofNullable(recs.get(id)).map(this::view); }

    @Override
    public boolean update(long id, int expectedVersion, String title, DailyReportBody b, String hash) {
        Rec r = recs.get(id);
        if (r == null || r.version != expectedVersion || r.superseded || !(r.state.equals("DRAFT") || r.state.equals("SENT_BACK"))) return false;
        LocalDate date = DailyReportValidator.parseDate(b.date());
        checkUnique(r.projectId, date, id);
        r.period = date; r.title = title; r.body = b; r.hash = hash; r.version++;
        return true;
    }

    @Override
    public boolean delete(long id) {
        Rec r = recs.get(id);
        if (r == null || !(r.state.equals("DRAFT") || r.state.equals("SENT_BACK"))) return false;
        recs.remove(id);
        return true;
    }

    @Override
    public boolean markSubmitted(long id, int expectedVersion, Long approverId) {
        Rec r = recs.get(id);
        if (r == null || r.version != expectedVersion || r.superseded || !(r.state.equals("DRAFT") || r.state.equals("SENT_BACK"))) return false;
        r.state = "SUBMITTED"; r.version++; r.decidedBy = null; r.reviewComment = null; r.approverId = approverId; r.escalatedAt = null;
        return true;
    }

    @Override
    public boolean decide(long id, int expectedVersion, String newState, long decidedBy, String comment) {
        Rec r = recs.get(id);
        if (r == null || r.version != expectedVersion || r.superseded || !r.state.equals("SUBMITTED")) return false;
        r.state = newState; r.version++; r.decidedBy = decidedBy; r.reviewComment = "SENT_BACK".equals(newState) ? comment : null;
        return true;
    }

    @Override
    public List<Row> reviewQueue(Collection<Long> projectIds, String state, Long projectFilter, String query) {
        if (projectIds != null && projectIds.isEmpty()) return List.of();
        List<Row> out = new ArrayList<>();
        for (Rec r : recs.values()) {
            if (r.superseded || r.state.equals("DRAFT")) continue;
            if (state != null && !r.state.equals(state)) continue;
            if (projectIds != null && !projectIds.contains(r.projectId)) continue;
            if (projectFilter != null && r.projectId != projectFilter) continue;
            String pn = projectNames.getOrDefault(r.projectId, "P" + r.projectId);
            String un = userNames.getOrDefault(r.ownerId, "User " + r.ownerId);
            String q = query == null ? "" : query.toLowerCase();
            if (!q.isBlank() && !((r.title == null ? "" : r.title).toLowerCase().contains(q) || pn.toLowerCase().contains(q) || un.toLowerCase().contains(q))) continue;
            out.add(new Row(r.id, r.projectId, pn, r.ownerId, un, r.state, r.period, r.title, Instant.EPOCH, r.approverId, r.escalatedAt, null, null));
        }
        out.sort((x, y) -> (x.state().equals("SUBMITTED") ? 0 : 1) - (y.state().equals("SUBMITTED") ? 0 : 1));
        return out;
    }

    final Map<String, Excuse> excuseRows = new LinkedHashMap<>();

    @Override
    public boolean addExcuse(long projectId, LocalDate date, String reason, long excusedBy) {
        String key = projectId + ":" + date;
        if (excuseRows.containsKey(key)) return false;
        excuseRows.put(key, new Excuse(date, reason, excusedBy, userNames.getOrDefault(excusedBy, "User " + excusedBy), Instant.EPOCH));
        excuse(projectId, date);
        return true;
    }

    @Override
    public Optional<String> removeExcuse(long projectId, LocalDate date) {
        Excuse e = excuseRows.remove(projectId + ":" + date);
        unexcuse(projectId, date);
        return Optional.ofNullable(e).map(Excuse::reason);
    }

    @Override
    public List<Excuse> excuses(long projectId, LocalDate from, LocalDate to) {
        List<Excuse> out = new ArrayList<>();
        for (Map.Entry<String, Excuse> e : excuseRows.entrySet()) {
            if (e.getKey().startsWith(projectId + ":") && !e.getValue().date().isBefore(from) && !e.getValue().date().isAfter(to)) out.add(e.getValue());
        }
        return out;
    }

    @Override
    public void supersede(long id) {
        Rec r = recs.get(id);
        if (r != null && !r.superseded && (r.state.equals("DRAFT") || r.state.equals("SENT_BACK"))) r.superseded = true;
    }

    @Override
    public Optional<DailyReportCalendar.Filed> liveHolder(long projectId, LocalDate date, Long excludeId) {
        return recs.values().stream().filter(r -> r.projectId == projectId && date.equals(r.period) && !r.superseded && (excludeId == null || r.id != excludeId))
                .findFirst().map(r -> new DailyReportCalendar.Filed(r.id, r.state, r.ownerId, r.escalatedAt != null));
    }

    @Override
    public Map<LocalDate, DailyReportCalendar.Filed> liveStates(long projectId, LocalDate from, LocalDate to) {
        Map<LocalDate, DailyReportCalendar.Filed> out = new HashMap<>();
        for (Rec r : recs.values()) {
            if (r.projectId == projectId && !r.superseded && r.period != null && !r.period.isBefore(from) && !r.period.isAfter(to)) {
                out.put(r.period, new DailyReportCalendar.Filed(r.id, r.state, r.ownerId, r.escalatedAt != null));
            }
        }
        return out;
    }

    @Override
    public Optional<SameContent> sameContent(long projectId, String hash, long excludeId) {
        return recs.values().stream().filter(r -> r.projectId == projectId && hash.equals(r.hash) && r.id != excludeId && !r.superseded
                        && (r.state.equals("SUBMITTED") || r.state.equals("APPROVED")))
                .map(r -> new SameContent(r.id, r.title, userNames.getOrDefault(r.ownerId, "User " + r.ownerId))).findFirst();
    }

    @Override
    public List<Row> list(long ownerId, Collection<Long> readable, Long projectFilter, String query) {
        List<Row> out = new ArrayList<>();
        for (Rec r : recs.values()) {
            if (r.superseded) continue;
            if (!(r.ownerId == ownerId || readable.contains(r.projectId))) continue;
            if (projectFilter != null && r.projectId != projectFilter) continue;
            String pn = projectNames.getOrDefault(r.projectId, "P" + r.projectId);
            if (query != null && !query.isBlank() && !((r.title == null ? "" : r.title).toLowerCase().contains(query.toLowerCase()) || pn.toLowerCase().contains(query.toLowerCase()))) continue;
            out.add(new Row(r.id, r.projectId, pn, r.ownerId, userNames.getOrDefault(r.ownerId, "User " + r.ownerId), r.state, r.period, r.title, Instant.EPOCH, r.approverId, r.escalatedAt,
                    r.decidedBy == null ? null : userNames.get(r.decidedBy), r.reviewComment));
        }
        return out;
    }

    @Override
    public Map<String, Integer> counts(long ownerId, Long projectFilter) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String s : new String[]{"DRAFT", "SUBMITTED", "ESCALATED", "APPROVED", "SENT_BACK"}) out.put(s, 0);
        for (Rec r : recs.values()) {
            if (r.ownerId != ownerId || r.superseded || (projectFilter != null && r.projectId != projectFilter)) continue;
            out.merge("SUBMITTED".equals(r.state) && r.escalatedAt != null ? "ESCALATED" : r.state, 1, Integer::sum);
        }
        return out;
    }

    @Override
    public Set<LocalDate> excusedDates(long projectId, LocalDate from, LocalDate to) {
        Set<LocalDate> out = new HashSet<>();
        for (LocalDate d : excused.getOrDefault(projectId, Set.of())) if (!d.isBefore(from) && !d.isAfter(to)) out.add(d);
        return out;
    }

    @Override
    public void addEvent(long projectId, Long reportId, long actorId, String action, String capacity, String detail) {
        events.add(action + ":" + projectId + ":" + reportId + ":" + actorId + ":" + capacity + ":" + detail);
    }

    /* ---------------------------------------------------------------------------- test helpers (not on the interface) */

    void force(long id, String state) { recs.get(id).state = state; }

    void excuse(long projectId, LocalDate d) { excused.computeIfAbsent(projectId, k -> new HashSet<>()).add(d); }

    void unexcuse(long projectId, LocalDate d) { excused.getOrDefault(projectId, new HashSet<>()).remove(d); }
}
