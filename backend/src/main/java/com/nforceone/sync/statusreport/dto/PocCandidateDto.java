package com.nforceone.sync.statusreport.dto;

/**
 * One selectable Status Report POC: id and display name, nothing else. Deliberately minimal — the candidate search is
 * typed into by a Project Manager and must never become a way to read other user data.
 */
public record PocCandidateDto(Long id, String fullName) {}
