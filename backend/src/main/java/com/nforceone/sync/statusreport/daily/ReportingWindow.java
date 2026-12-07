package com.nforceone.sync.statusreport.daily;

import com.nforceone.sync.project.Project;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * The first day a project owes a Daily Report: the LATER of the project's start date and the cutover date
 * ({@code app.status-report.cutover-date}, ISO yyyy-MM-dd, unset by default). With only a project start date that is the start
 * date; with only a cutover it is the cutover; with neither it is today (nothing is owed retroactively). One definition, used by
 * filing, the calendar, the day rules and the Admin excuse window.
 *
 * <p>An invalid cutover value fails at startup (LocalDate.parse) rather than silently owing nothing.
 */
@Component
public class ReportingWindow {

    public static final String PROPERTY = "app.status-report.cutover-date";

    private final LocalDate cutover;

    public ReportingWindow(@Value("${" + PROPERTY + ":}") String cutover) {
        this.cutover = cutover == null || cutover.isBlank() ? null : LocalDate.parse(cutover.trim());
    }

    public LocalDate from(Project project, LocalDate today) {
        LocalDate from = project.getStartDate();
        if (cutover != null && (from == null || cutover.isAfter(from))) from = cutover;
        return from == null ? today : from;
    }
}
