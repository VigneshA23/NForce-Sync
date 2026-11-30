package com.nforceone.sync.statusreport.daily;

/**
 * One thing wrong with a Daily Report body. {@code path} is what the form focuses ("details.date", "tests[0].planned",
 * "defects[0].raised", "plan"), {@code section} is the group the "N to fix before submitting" panel counts under.
 *
 * <p>{@code format} separates the two kinds: a FORMAT issue is a value that cannot be stored (malformed, too long, not an allowed
 * choice, a number rule the database also enforces) and refuses even a draft; every other issue is only "not finished yet" and
 * refuses the submit, not the draft.
 */
public record DailyReportIssue(String path, String section, String label, String message, boolean format) {}
