package com.nforceone.sync.statusreport.dto;

/**
 * The body of a sprint save: the planned start and end as {@code yyyy-MM-dd} text. They are kept as text on purpose, so that a
 * badly formed date is answered with the plan's own message ("Sprint start and end must be valid dates"), not a generic parse error.
 */
public record SprintRequest(String startDate, String endDate) {}
