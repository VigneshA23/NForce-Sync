package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.project.Project;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * The first day a project owes a Daily Report: the project's start date, or today when it has none (nothing is owed
 * retroactively). One definition, used by filing, the calendar, the day rules and the Admin excuse window.
 *
 * <p>There is deliberately no global cutover date: the only lower bound is the project's own start date.
 */
@Component
public class ReportingWindow {

    public LocalDate from(Project project, LocalDate today) {
        LocalDate from = project.getStartDate();
        return from == null ? today : from;
    }
}
