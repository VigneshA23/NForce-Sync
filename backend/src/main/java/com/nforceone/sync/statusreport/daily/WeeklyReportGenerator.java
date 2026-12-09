package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.statusreport.daily.DailyReportBody.BlockerRow;
import com.nforceone.sync.statusreport.daily.DailyReportBody.Defects;
import com.nforceone.sync.statusreport.daily.DailyReportBody.TestRow;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * "Generate": merges the APPROVED Daily reports of one week into the starting text of a Weekly report. Pure (no Spring, no clock, no
 * database); the service decides WHICH days to merge (it refuses the week unless every owed working day is approved).
 *
 * <p>Nothing is reworded; the words are the POC's own, joined in day order:
 * <ul>
 *   <li>Summary, Scope, Dev summary, QA summary: one bullet per day, {@code "• dd-mm-yyyy: text"}. A day with nothing typed adds no bullet.</li>
 *   <li>Defects: Raised and Closed are TOTALLED over the week. Open now and Critical / High open are a snapshot of how things stand, so
 *       adding them up would count the same defect on several days: they are taken from the LAST day. Comments are dated bullets.</li>
 *   <li>Test rows: every row of every day is kept, in day order, with the day in front of the module ("dd-mm-yyyy · Module"); the numbers are not changed.</li>
 *   <li>Blockers: one row per distinct blocker (same blocker text and owner); a blocker seen on several days keeps its LATEST row, so its
 *       latest status wins. Order: first time seen.</li>
 *   <li>Plan: the LAST day's plan (a weekly plan is next week's plan). Status, sprint and sprint dates also come from the last day.</li>
 * </ul>
 * The result is a starting point: the POC edits it, and the normal Weekly validator still judges it (for example a merged summary that is
 * over the length limit is shown as an error to fix; nothing is cut silently).
 */
public final class WeeklyReportGenerator {

    private WeeklyReportGenerator() {}

    /** One approved Daily report and the day it is for. */
    public record Day(LocalDate date, DailyReportBody body) {}

    /** @param days the approved reports of the week; any order, at least one */
    public static DailyReportBody generate(long projectId, LocalDate monday, List<Day> days) {
        if (days.isEmpty()) throw new IllegalArgumentException("days is empty");
        TreeMap<LocalDate, DailyReportBody> byDay = new TreeMap<>();
        for (Day d : days) byDay.put(d.date(), d.body());
        DailyReportBody last = byDay.lastEntry().getValue();

        return new DailyReportBody(projectId, last.sprint(), last.sprintStart(), last.sprintEnd(), monday.toString(),
                null, null, last.status(),
                bullets(byDay, DailyReportBody::summary), bullets(byDay, DailyReportBody::scope),
                bullets(byDay, DailyReportBody::devSummary), bullets(byDay, DailyReportBody::qaSummary),
                tests(byDay), defects(byDay, last), blockers(byDay), last.planOrEmpty(), null);
    }

    /** "• 07-12-2026: text" per day that has text, in day order, joined by new lines; empty when no day has any. */
    static String bullets(Map<LocalDate, DailyReportBody> byDay, java.util.function.Function<DailyReportBody, String> field) {
        List<String> lines = new ArrayList<>();
        for (var e : byDay.entrySet()) {
            String t = field.apply(e.getValue());
            if (t != null && !t.isBlank()) lines.add("• " + DailyReportRules.dmy(e.getKey()) + ": " + t.trim());
        }
        return String.join("\n", lines);
    }

    private static List<TestRow> tests(Map<LocalDate, DailyReportBody> byDay) {
        List<TestRow> out = new ArrayList<>();
        for (var e : byDay.entrySet()) {
            for (TestRow r : e.getValue().testsOrEmpty()) {
                if (r == null) continue;
                String module = r.module() == null || r.module().isBlank() ? "" : r.module().trim();
                out.add(new TestRow(DailyReportRules.dmy(e.getKey()) + " · " + module, r.planned(), r.executed(), r.passed(), r.failed(), r.blocked(), r.remarks()));
            }
        }
        return out;
    }

    private static Defects defects(Map<LocalDate, DailyReportBody> byDay, DailyReportBody last) {
        long raised = 0, closed = 0;
        for (DailyReportBody b : byDay.values()) {
            raised += whole(b.defectsOrEmpty().raised());
            closed += whole(b.defectsOrEmpty().closed());
        }
        Defects l = last.defectsOrEmpty();
        return new Defects(String.valueOf(raised), String.valueOf(closed), l.open(), l.critHigh(), bullets(byDay, b -> b.defectsOrEmpty().comments()));
    }

    /** The number in a cell; a blank or unreadable cell counts as 0 (the day's own validator has already vetted an approved report). */
    private static long whole(String s) {
        if (s == null || s.isBlank()) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<BlockerRow> blockers(Map<LocalDate, DailyReportBody> byDay) {
        Map<String, BlockerRow> seen = new LinkedHashMap<>();   // first-seen order; a later day replaces the row, not its place
        for (DailyReportBody b : byDay.values()) {
            for (BlockerRow r : b.blockersOrEmpty()) {
                if (r == null) continue;
                seen.put(key(r), r);
            }
        }
        return new ArrayList<>(seen.values());
    }

    private static String key(BlockerRow r) {
        return norm(r.blocker()) + "\u0001" + norm(r.owner());
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }
}
