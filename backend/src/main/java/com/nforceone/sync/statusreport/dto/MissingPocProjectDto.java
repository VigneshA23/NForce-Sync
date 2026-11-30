package com.nforceone.sync.statusreport.dto;

/**
 * One row of the Admin list "projects without a usable Status Report POC". {@code reason} is a code the page turns into text:
 * {@code NO_POC} ("No POC set") or {@code POC_NO_LONGER_VALID} ("POC no longer valid", when a POC is stored but fails the
 * retention rule today). Only what the list shows; nothing else about a person leaves here.
 */
public record MissingPocProjectDto(Long projectId, String code, String name, String status,
                                   Long pmId, String pmName, String reason, String pocName) {

    public static final String NO_POC = "NO_POC";
    public static final String POC_NO_LONGER_VALID = "POC_NO_LONGER_VALID";
}
