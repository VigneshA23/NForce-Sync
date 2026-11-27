package com.nforceone.sync.admin.dto;

import com.nforceone.sync.auth.AppUser;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.LocalDate;
import java.util.Optional;

public record UpdateUserRequest(

        @NotBlank(message = "Full name is required")
        // Same rule as CreateUserRequest — see the note there.
        @Pattern(regexp = "^[\\p{L} ]+$",
                 message = "Full name may contain only letters and spaces")
        String fullName,

        @NotNull(message = "Role is required")
        AppUser.Role role,

        // Org assignments (null = leave unchanged / unassign)
        Long departmentId,
        Long designationId,
        Long locationId,
        Long shiftId,

        // Employee profile
        String employmentType,
        String workMode,

        // Optional: blank/null = leave unchanged. Lets admins add the Employee ID / joining date
        // later for users created without them (the 5-digit form is the DB-assigned placeholder).
        @Pattern(regexp = "^(NF-(\\d{5}|\\d{8}))?$", message = "Employee ID must match format NF-######## (e.g. NF-20240040)")
        String employeeCode,
        LocalDate joiningDate,

        // Tri-state, so "clear the manager" is distinguishable from "not sent":
        //   null            (property absent) = leave the existing manager unchanged
        //   Optional.empty() (JSON null)      = clear the manager
        //   Optional.of(id)                   = set the manager
        @JsonDeserialize(using = TriStateLongDeserializer.class)
        Optional<Long> managerId
) {}
