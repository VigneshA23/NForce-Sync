package com.nforceone.sync.admin.dto;

import com.nforceone.sync.auth.AppUser;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record CreateUserRequest(

        @NotBlank(message = "Full name is required")
        // Letters and spaces only. \p{L} keeps accented and non-Latin names valid — it is digits
        // and symbols being excluded, not non-English alphabets. Enforced here as well as in the
        // Add/Edit User forms, which filter the input as it is typed: the form cannot be the only
        // guard, since any other caller reaches this endpoint directly.
        @Pattern(regexp = "^[\\p{L} ]+$",
                 message = "Full name may contain only letters and spaces")
        String fullName,

        @NotBlank(message = "Email is required")
        @Email(message = "Must be a valid email address")
        @Pattern(regexp = "^[^@]+@nforceone\\.com$", message = "Email must end with @nforceone.com")
        String email,

        @NotNull(message = "Role is required")
        AppUser.Role role,

        // Optional for now: blank/null means the DB trigger (V22) assigns the next NF-##### code.
        @Pattern(regexp = "^(NF-\\d{8})?$", message = "Employee ID must match format NF-######## (e.g. NF-20240040)")
        String employeeCode,

        // Org assignments
        Long departmentId,
        Long designationId,
        Long locationId,
        Long shiftId,             // references shift_definition — managed centrally in Business Rules

        // Employee profile
        String employmentType,   // FULL_TIME | CONTRACT | INTERN | CONSULTANT (defaults to FULL_TIME)
        String workMode,         // ONSITE | OFFICE | HYBRID | REMOTE (defaults to ONSITE)
        LocalDate joiningDate,
        // Free-text, same field/values as Profile's own "Select Gender" (see
        // frontend lib/illustration.ts's GENDER_OPTIONS) — feeds that same illustration
        // resolution once this user logs in. Required when creating a user.
        @NotBlank(message = "Gender is required")
        @Size(max = 50)
        String gender,

        // Reporting line
        Long managerId           // null = no manager assigned
) {}
