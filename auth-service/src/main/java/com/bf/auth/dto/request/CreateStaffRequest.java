package com.bf.auth.dto.request;

import com.bf.auth.entity.enums.StaffRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateStaffRequest(
    @NotBlank(message = "Username is required")
    @Pattern(regexp = "^[a-zA-Z0-9_]{3,30}$", message = "Username must be between 3 and 30 alphanumeric characters")
    String username,

    @NotBlank(message = "PIN is required")
    @Pattern(regexp = "^\\d{4}$", message = "PIN must be exactly 4 digits")
    String pin,

    @NotBlank(message = "Full name is required")
    @Size(max = 100, message = "Full name must not exceed 100 characters")
    String fullName,

    @NotNull(message = "Staff role is required")
    StaffRole role,

    UUID branchId
) {

    public CreateStaffRequest(String username, String pin, String fullName, StaffRole role) {
        this(username, pin, fullName, role, null);
    }
}
