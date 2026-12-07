package com.nforceone.sync.statusreport.dto;

import com.nforceone.sync.statusreport.daily.DailyReportDtos;

import java.time.LocalDate;
import java.util.List;

/**
 * A project's sprint plan, as the Project Manager's settings page reads it. {@code projectStartDate} is the earliest a sprint may start
 * (the page uses it as the date inputs' minimum); {@code closed} (project COMPLETED / INACTIVE) tells the page to show the plan read-only.
 * The sprints are in sprint-number order.
 */
public record SprintPlanDto(Long projectId, String projectCode, String projectName, String projectStatus, boolean closed,
                            LocalDate projectStartDate, List<DailyReportDtos.Sprint> sprints) {}
