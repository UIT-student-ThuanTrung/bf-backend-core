package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record StaffControl(
        @NotNull Action action, @Pattern(regexp = "[0-9]{4}|[0-9]{6}") String temporaryPin) {
    public enum Action {
        LOCK,
        RESTORE,
        RESET_PIN
    }

    @Override
    public String toString() {
        return "StaffControl[" + action + "]";
    }
}
