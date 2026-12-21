package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record StaffLoginRequest(
        @NotBlank(message = "Username is required")
                @Pattern(
                        regexp = "^[a-zA-Z0-9_]{3,30}$",
                        message = "Username must be between 3 and 30 alphanumeric characters")
                String username,
        @NotBlank(message = "PIN is required")
                @Pattern(regexp = "^\\d{4,6}$", message = "PIN must contain 4 to 6 digits")
                String pin,
        @Pattern(regexp = "[0-9]{4}|[0-9]{6}") String newPin) {
    public StaffLoginRequest(String username, String pin) {
        this(username, pin, null);
    }

    @Override
    public String toString() {
        return "StaffLoginRequest[redacted]";
    }
}
