package com.nforceone.sync.statusreport.dto;

/**
 * A project's current Status Report POC. {@code version} is what a caller sends back as {@code expectedVersion};
 * {@code projectStatus} lets the settings page show "reporting is paused" for ON_HOLD and refuse changes when closed.
 * {@code pocUserId}/{@code pocName} are null when the project has no POC. {@code projectCode}/{@code projectName} only
 * label the settings page; they belong to the Project Manager's own project, so nothing new is disclosed.
 */
public record StatusReportPocDto(Long pocUserId, String pocName, int version, String projectStatus,
                                 String projectCode, String projectName) {}
