package com.nforceone.sync.statusreport.daily;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The sprints a Weekly report falls in, taken from the Project Manager's sprint plan (never typed). A week (Monday to Friday) can touch
 * two sprints: the one that is ending and the next one. {@code sprint} is their numbers in order ("8, 9"), {@code start} the first one's
 * start and {@code end} the last one's end. All three are empty when no planned sprint overlaps the week.
 */
public record WeeklySprints(String sprint, String start, String end) {

    public static WeeklySprints of(List<DailyReportDtos.Sprint> plan, LocalDate monday) {
        if (monday == null || plan == null) return new WeeklySprints(null, null, null);
        LocalDate friday = monday.plusDays(4);
        List<DailyReportDtos.Sprint> hit = plan.stream()
                .filter(s -> s.startDate() != null && s.endDate() != null && !s.endDate().isBefore(monday) && !s.startDate().isAfter(friday))
                .sorted(java.util.Comparator.comparing(DailyReportDtos.Sprint::startDate)).toList();
        if (hit.isEmpty()) return new WeeklySprints(null, null, null);
        return new WeeklySprints(hit.stream().map(s -> String.valueOf(s.number())).collect(Collectors.joining(", ")),
                hit.get(0).startDate().toString(), hit.stream().map(DailyReportDtos.Sprint::endDate).max(LocalDate::compareTo).orElseThrow().toString());
    }
}
