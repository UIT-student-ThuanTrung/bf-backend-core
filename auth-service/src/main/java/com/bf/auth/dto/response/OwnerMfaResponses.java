package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class OwnerMfaResponses {
    private OwnerMfaResponses() {}

    @Schema(oneOf = {OwnerLoginResponse.class, LoginChallenge.class})
    public interface LoginResult {}

    public record LoginChallenge(String status, String challengeToken, Instant expiresAt) implements LoginResult {
        @Override
        public String toString() {
            return status;
        }
    }

    public record Enrollment(String enrollmentToken, String secret, String otpAuthUri, Instant expiresAt) {
        @Override
        public String toString() {
            return "OwnerMfaEnrollment[REDACTED]";
        }
    }

    public record BackupCodes(List<String> backupCodes) {
        @Override
        public String toString() {
            return "OwnerMfaBackupCodes[REDACTED]";
        }
    }

}
