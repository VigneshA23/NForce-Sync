package com.nforceone.sync.statusreport.dto;

/**
 * One row of a Project Manager's "Status Report POC" list: the project and who currently files its status reports.
 * Exactly these six fields and nothing else — the list is for choosing which project to open, not for reading project data.
 * {@code pocUserId}/{@code pocName} are null when the project has no POC.
 */
public record MyPocProjectDto(Long projectId, String code, String name, String status, Long pocUserId, String pocName) {}
