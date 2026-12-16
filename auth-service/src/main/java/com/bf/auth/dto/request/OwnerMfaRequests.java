package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class OwnerMfaRequests {
    private OwnerMfaRequests() {}

    public record Verify(@NotBlank @Size(max = 128) String challengeToken,
                         @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {
        @Override
        public String toString() {
            return "OwnerMfaVerify[REDACTED]";
        }
    }

    public record Recovery(@NotBlank @Size(max = 128) String challengeToken,
                           @NotBlank @Size(max = 128) String backupCode) {
        @Override
        public String toString() {
            return "OwnerMfaRecovery[REDACTED]";
        }
    }

    public record Reauthenticate(@NotBlank @Size(max = 256) String password) {
        @Override
        public String toString() {
            return "OwnerMfaReauthenticate[REDACTED]";
        }
    }

    public record Reenrollment(@NotBlank @Size(max = 128) String challengeToken) {
        @Override
        public String toString() {
            return "OwnerMfaReenrollment[REDACTED]";
        }
    }

    public record Confirm(@NotBlank @Size(max = 128) String enrollmentToken,
                          @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {
        @Override
        public String toString() {
            return "OwnerMfaConfirm[REDACTED]";
        }
    }
}
