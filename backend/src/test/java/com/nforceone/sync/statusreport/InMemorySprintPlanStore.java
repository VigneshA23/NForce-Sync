package com.nforceone.sync.statusreport;

import com.nforceone.sync.statusreport.daily.DailyReportDtos;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A faithful in-memory stand-in for project_sprint: unique per (project, number), listed in sprint-number order. */
final class InMemorySprintPlanStore implements SprintPlanStore {

    final Map<Long, TreeMap<Integer, DailyReportDtos.Sprint>> plans = new HashMap<>();
    final Map<String, Long> createdBy = new HashMap<>();

    @Override public void requireSchema() {}

    @Override
    public List<DailyReportDtos.Sprint> list(long projectId) {
        return List.copyOf(plans.getOrDefault(projectId, new TreeMap<>()).values());
    }

    @Override
    public void upsert(long projectId, int number, LocalDate start, LocalDate end, long by) {
        plans.computeIfAbsent(projectId, k -> new TreeMap<>()).put(number, new DailyReportDtos.Sprint(number, start, end));
        createdBy.put(projectId + ":" + number, by);
    }

    @Override
    public boolean remove(long projectId, int number) {
        TreeMap<Integer, DailyReportDtos.Sprint> m = plans.get(projectId);
        return m != null && m.remove(number) != null;
    }
}
