package com.nforceone.sync.auth.dto;

import com.nforceone.sync.auth.AppUser;
import com.nforceone.sync.project.Project;

import java.time.LocalDate;
import java.util.List;

public record UserDto(
        Long   id,
        String fullName,
        String email,
        String role,
        String   employeeCode,
        String status,
        Long   managerId,
        // Org fields
        Long   departmentId,
        Long   designationId,
        Long   locationId,
        Long   shiftId,
        // Employee profile fields
        String employmentType,
        String workMode,
        LocalDate joiningDate,
        // Carried on the DTO so GET /api/auth/me stays authoritative: without it the
        // client rebuilds its session on refresh with the flag lost, skips the
        // force-change-password redirect, and then gets 403'd by JwtFilter on every call.
        boolean mustChangePassword,
        Capabilities capabilities
) {
    public record Capabilities(
            List<Long>   leadsProjectIds,
            List<String> leadsProjectNames,
            List<Long>   managesProjectIds,
            List<String> managesProjectNames,
            boolean      hasDirectReports,
            // null  = user has no reporting manager (top-level SuperAdmin) — does not submit EODs.
            // "PROJECT_GROUPED" = standard employee task form.
            // "PLAIN_LOG"       = daily summary form (PM/Admin with no active project allocation).
            String       eodForm,
            boolean      submitsEod,
            // True only for an EMPLOYEE on the bench today (BenchModePolicy) — the Daily Log form's bench rules
            // (8.0 hrs, no time adjustment). A PM/Admin on the Daily Log is false.
            boolean      benchMode,
            // The bench Working-day total before any time adjustment (BenchModePolicy.BENCH_WORKING_DAY_HOURS) —
            // sent so the form never keeps its own copy of the number.
            java.math.BigDecimal benchDailyHours,
            // Status Report POC (Story 4), computed on every read with the FILING rule (PocCapabilityService): the projects this
            // user is POC of AND may file for today (project ACTIVE; an ON_HOLD POC is kept but not listed), ascending.
            List<Long>   pocProjectIds,
            // Whether the Status Report menu is shown: today's per-role rule while STATUS_REPORT_POC_ENFORCED is off, else
            // "pocProjectIds is not empty". Nothing consumes it until the bring-over.
            boolean      statusReportMenuVisible,
            // Whether the Project Status connection is switched on in this process (an address and a secret are configured:
            // StatusAppSettings). Deliberately separate from statusReportMenuVisible, which stays a pure POC rule: the
            // left menu shows its Project Status section only when this is true AND the item's own rule holds.
            boolean      statusAppConfigured,
            // Whether the native Report Review is shown: an active Admin / Super Admin, the PM role with at least one project of ANY status
            // (not just the active ones listed above: the queue covers them all), or anyone who leads a project of any status (read-only).
            // Computed with the same scope as the review queue (StatusReportReviewService), so the menu and the server agree.
            boolean      statusReviewVisible,
            // SYNC-773: a daily status report is still waiting on this user as the approver fixed at submit time, whether or not they
            // lead the project any more (a replaced Team Lead). Shows them Status Report Approvals / Report Review; the server scopes
            // what they see to exactly those reports.
            boolean      statusApprovalsPending,
            // SYNC-773 (EOD): this user was the approver of at least one EOD piece, in any status, and may no longer lead the project
            // (a replaced Team Lead). Keeps their Approvals page in the menu so they still reach what was routed to them.
            boolean      eodApprovalsHeld,
            // SYNC-922: the projects this user is the POC of in ANY status (a superset of pocProjectIds, which is filing only). An On Hold, Inactive
            // or Completed project is here, so its POC keeps the Status Reports page to read the reports; the filing controls stay with pocProjectIds.
            List<Long>   pocViewProjectIds
    ) {
        static Capabilities empty() {
            return new Capabilities(List.of(), List.of(), List.of(), List.of(), false, null, false, false,
                    com.nforceone.sync.eod.BenchModePolicy.BENCH_WORKING_DAY_HOURS, List.of(), false, false, false, false, false, List.of());
        }

        static Capabilities from(List<Project> led, List<Project> managed,
                                  boolean hasDirectReports, String eodForm, boolean benchMode,
                                  List<Long> pocProjectIds, boolean statusReportMenuVisible, boolean statusAppConfigured,
                                  boolean statusReviewVisible, boolean statusApprovalsPending, boolean eodApprovalsHeld) {
            return new Capabilities(
                    led.stream().map(Project::getId).toList(),
                    led.stream().map(Project::getName).toList(),
                    managed.stream().map(Project::getId).toList(),
                    managed.stream().map(Project::getName).toList(),
                    hasDirectReports,
                    eodForm,
                    eodForm != null,
                    benchMode,
                    com.nforceone.sync.eod.BenchModePolicy.BENCH_WORKING_DAY_HOURS,
                    pocProjectIds,
                    statusReportMenuVisible,
                    statusAppConfigured,
                    statusReviewVisible,
                    statusApprovalsPending,
                    eodApprovalsHeld,
                    pocProjectIds
            );
        }
    }

    /** The same user with the projects they are POC of in any status (SYNC-922). */
    public UserDto withPocViewProjectIds(List<Long> viewIds) {
        Capabilities c = capabilities;
        return new UserDto(id, fullName, email, role, employeeCode, status, managerId, departmentId, designationId, locationId, shiftId, employmentType,
                workMode, joiningDate, mustChangePassword,
                new Capabilities(c.leadsProjectIds(), c.leadsProjectNames(), c.managesProjectIds(), c.managesProjectNames(), c.hasDirectReports(), c.eodForm(),
                        c.submitsEod(), c.benchMode(), c.benchDailyHours(), c.pocProjectIds(), c.statusReportMenuVisible(), c.statusAppConfigured(),
                        c.statusReviewVisible(), c.statusApprovalsPending(), c.eodApprovalsHeld(), viewIds));
    }

    public static UserDto from(AppUser user) {
        return from(user, List.of(), List.of(), false, null, false);
    }

    /** For lists and audit snapshots, where the Status Report fields are not meant: no POC projects, menu false. */
    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode) {
        return from(user, led, managed, hasDirectReports, eodForm, benchMode, List.of(), false);
    }

    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode,
                                List<Long> pocProjectIds, boolean statusReportMenuVisible) {
        return from(user, led, managed, hasDirectReports, eodForm, benchMode, pocProjectIds, statusReportMenuVisible, false);
    }

    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode,
                                List<Long> pocProjectIds, boolean statusReportMenuVisible, boolean statusAppConfigured) {
        return from(user, led, managed, hasDirectReports, eodForm, benchMode, pocProjectIds, statusReportMenuVisible, statusAppConfigured, false);
    }

    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode,
                                List<Long> pocProjectIds, boolean statusReportMenuVisible, boolean statusAppConfigured,
                                  boolean statusReviewVisible) {
        return from(user, led, managed, hasDirectReports, eodForm, benchMode, pocProjectIds, statusReportMenuVisible, statusAppConfigured,
                statusReviewVisible, false);
    }

    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode,
                                List<Long> pocProjectIds, boolean statusReportMenuVisible, boolean statusAppConfigured,
                                boolean statusReviewVisible, boolean statusApprovalsPending) {
        return from(user, led, managed, hasDirectReports, eodForm, benchMode, pocProjectIds, statusReportMenuVisible, statusAppConfigured,
                statusReviewVisible, statusApprovalsPending, false);
    }

    public static UserDto from(AppUser user, List<Project> led, List<Project> managed,
                                boolean hasDirectReports, String eodForm, boolean benchMode,
                                List<Long> pocProjectIds, boolean statusReportMenuVisible, boolean statusAppConfigured,
                                boolean statusReviewVisible, boolean statusApprovalsPending, boolean eodApprovalsHeld) {
        return new UserDto(
                user.getId(),
                user.getFullName(),
                user.getEmail(),
                user.getRole().name(),
                user.getEmployeeCode(),
                user.getStatus().name(),
                user.getManager() != null ? user.getManager().getId() : null,
                user.getDepartmentId(),
                user.getDesignationId(),
                user.getLocationId(),
                user.getShiftId(),
                user.getEmploymentType(),
                user.getWorkMode(),
                user.getJoiningDate(),
                user.isMustChangePassword(),
                Capabilities.from(led, managed, hasDirectReports, eodForm, benchMode, pocProjectIds, statusReportMenuVisible, statusAppConfigured,
                        statusReviewVisible, statusApprovalsPending, eodApprovalsHeld)
        );
    }
}
