package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class OwnerMfaResponses {
    private OwnerMfaResponses() {}

    @Schema(oneOf = {OwnerMfaSession.class, LoginChallenge.class})
    public interface LoginResult {}

    public record OwnerMfaSession(
            String accessToken,
            String tokenType,
            long expiresIn,
            UserSummaryResponse user,
            TenantSummaryResponse currentTenant,
            List<TenantSummaryResponse> availableTenants) implements LoginResult {
        public static OwnerMfaSession from(OwnerLoginResponse response) {
            return new OwnerMfaSession(response.accessToken(), response.tokenType(), response.expiresIn(),
                    response.user(), response.currentTenant(), response.availableTenants());
        }

        @Override
        public String toString() {
            return "OwnerMfaSession[REDACTED]";
        }
    }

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
