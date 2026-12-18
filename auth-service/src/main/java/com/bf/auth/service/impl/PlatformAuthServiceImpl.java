package com.bf.auth.service.impl;

import com.bf.auth.service.AuthSqlScope;

import com.bf.auth.dto.request.Enable2FaRequest;
import com.bf.auth.dto.request.PlatformLoginRequest;
import com.bf.auth.dto.request.Setup2FaRequest;
import com.bf.auth.dto.request.Verify2FaRequest;
import com.bf.auth.dto.response.AdminProfileResponse;
import com.bf.auth.dto.response.PlatformAuthTokenResponse;
import com.bf.auth.dto.response.PlatformLoginResponse;
import com.bf.auth.dto.response.Setup2FaResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.AuthIdentityTransactions;
import com.bf.auth.service.IdentityChallengeStore;
import com.bf.auth.service.IdentityProofs;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.MfaSecretProtection;
import com.bf.auth.service.PlatformAuthService;
import com.bf.auth.service.TotpService;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.util.Map;
import java.util.Locale;
import java.time.Duration;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class PlatformAuthServiceImpl implements PlatformAuthService {
    private static final String VERIFY = "MFA_VERIFY";
    private static final String INITIAL = "MFA_INITIAL_ENROLL";
    private final AuthSqlScope sqlScope;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final JwtTokenService jwtTokenService;
    private final PlatformAuditLogRepository platformAuditLogRepository;
    private final AuthIdentityTransactions transactions;
    private final IdentityChallengeStore challenges;
    private final IdentityProofs proofs;
    private final MfaSecretProtection protection;

    private record Checked(User admin, IdentityChallengeStore.MfaChallenge challenge,
                           IdentityChallengeStore.Episode episode) {

        @Override
        public String toString() {
            return "CheckedMfa[REDACTED]";
        }
    }

    private record Completion(PlatformAuthTokenResponse token, int errorStatus, String reason, long retryAfter) {
        private Completion(PlatformAuthTokenResponse token, int errorStatus, String reason) {
            this(token, errorStatus, reason, 0);
        }

        @Override
        public String toString() {
            return "MfaCompletion[REDACTED]";
        }
    }

    @Override
    public PlatformLoginResponse login(PlatformLoginRequest request, String ipAddress, String userAgent) {
        return transactions.required(() -> TenantContextHolder.executeAsSystem(() -> {
            String identifier = request.usernameOrEmail().trim().toLowerCase(Locale.ROOT);
            sqlScope.adminLogin(identifier);
            var emailAccount = userRepository.lockPlatformAccountByEmail(identifier);
            User admin = emailAccount.or(() -> userRepository.lockPlatformAccountByUsername(identifier))
                    .orElseThrow(() -> rejected(401, "INVALID_PLATFORM_CREDENTIALS"));
            String selectedIdentifier = emailAccount.isPresent() ? admin.getEmail() : admin.getUsername();
            if (!identifier.equals(selectedIdentifier)) {
                throw rejected(401, "INVALID_PLATFORM_CREDENTIALS");
            }
            if (admin.getPasswordHash() == null || !passwordEncoder.matches(request.password(), admin.getPasswordHash())) {
                throw rejected(401, "INVALID_PLATFORM_CREDENTIALS");
            }
            requireActiveAdmin(admin);
            long revision = challenges.lockState(admin.getId());
            boolean existing = enrolled(admin);
            var bootstrap = existing ? null : challenges.bootstrap(admin.getId(), revision);
            if (!existing && bootstrap == null) {
                throw rejected(403, "MFA_BOOTSTRAP_AUTHORIZATION_REQUIRED");
            }
            var episode = challenges.episode(admin.getId(), true);
            if (episode.failures() >= 5) {
                throw exhausted(episode);
            }
            String proof = proofs.issue();
            challenges.issueMfa(proofs.hash(proof), admin.getId(), existing ? VERIFY : INITIAL,
                    revision, episode, bootstrap);
            requireDeadlines(bootstrap == null ? episode.deadline() : bootstrap.deadline(), episode.deadline());
            return new PlatformLoginResponse(true, !existing, proof, existing
                    ? "Verify your existing factor." : "Initial enrollment is authorized.");
        }));
    }

    @Override
    public Setup2FaResponse setup2Fa(Setup2FaRequest request) {
        String hash = proofs.hash(request.tempToken());
        return transactions.required(() -> TenantContextHolder.executeAsSystem(() -> {
            var checked = checked(hash, INITIAL);
            if (enrolled(checked.admin())) {
                throw rejected(403, "MFA_REPLACEMENT_NOT_AUTHORIZED");
            }
            String pending = checked.challenge().pendingFactor();
            String secret;
            if (pending == null) {
                secret = totpService.generateSecret();
                challenges.pending(hash, protection.encrypt(checked.admin().getId(), "PENDING:" + hash, secret));
            } else {
                secret = protection.decrypt(checked.admin().getId(), "PENDING:" + hash, pending);
            }
            String qr = totpService.generateQrCodeUri(secret, checked.admin().getUsername(), "BusinessPlatform");
            requireDeadlines(checked.challenge().deadline(), checked.episode().deadline());
            return new Setup2FaResponse(secret, qr);
        }));
    }

    @Override
    public PlatformAuthTokenResponse enable2Fa(Enable2FaRequest request, String ipAddress, String userAgent) {
        String hash = proofs.hash(request.tempToken());
        Completion result = transactions.required(() -> TenantContextHolder.executeAsSystem(() -> {
            var checked = checked(hash, INITIAL);
            User admin = checked.admin();
            if (enrolled(admin)) {
                throw rejected(403, "MFA_REPLACEMENT_NOT_AUTHORIZED");
            }
            if (checked.challenge().pendingFactor() == null) {
                throw rejected(400, "MFA_SETUP_REQUIRED");
            }
            String secret = protection.decrypt(admin.getId(), "PENDING:" + hash, checked.challenge().pendingFactor());
            if (!totpService.verifyCode(secret, request.code())) {
                return failed(checked.challenge());
            }
            challenges.installFactor(admin.getId(), protection.encrypt(admin.getId(), "ACTIVE", secret));
            admin.setTwoFactorEnabled(true);
            // This operation only enrolls a factorless explicitly authorized account.
            admin.setTwoFactorSecret(null);
            userRepository.saveAndFlush(admin);
            challenges.consumeBootstrap(checked.challenge());
            challenges.consumeMfa(checked.challenge());
            var token = issueAuthToken(admin);
            audit(admin, AuditAction.SUPER_ADMIN_2FA_VERIFY, "Initial MFA enrollment completed", ipAddress, userAgent);
            requireDeadlines(checked.challenge().deadline(), checked.episode().deadline());
            return new Completion(token, 0, null);
        }));
        return completed(result);
    }

    @Override
    public PlatformAuthTokenResponse verify2Fa(Verify2FaRequest request, String ipAddress, String userAgent) {
        String hash = proofs.hash(request.tempToken());
        Completion result = transactions.required(() -> TenantContextHolder.executeAsSystem(() -> {
            var checked = checked(hash, VERIFY);
            User admin = checked.admin();
            if (!enrolled(admin)) {
                throw rejected(403, "MFA_EXISTING_FACTOR_REQUIRED");
            }
            String ciphertext = challenges.factor(admin.getId());
            String secret = ciphertext == null ? admin.getTwoFactorSecret()
                    : protection.decrypt(admin.getId(), "ACTIVE", ciphertext);
            if (!totpService.verifyCode(secret, request.code())) {
                return failed(checked.challenge());
            }
            challenges.consumeMfa(checked.challenge());
            var token = issueAuthToken(admin);
            audit(admin, AuditAction.SUPER_ADMIN_LOGIN, "Existing MFA factor verified", ipAddress, userAgent);
            requireDeadlines(checked.challenge().deadline(), checked.episode().deadline());
            return new Completion(token, 0, null);
        }));
        return completed(result);
    }

    private Checked checked(String hash, String purpose) {
        var candidate = challenges.mfa(hash, false);
        sqlScope.subject(candidate.userId());
        User admin = userRepository.lockById(candidate.userId())
                .orElseThrow(() -> rejected(401, "INVALID_MFA_CHALLENGE"));
        requireActiveAdmin(admin);
        long revision = challenges.lockState(admin.getId());
        var challenge = challenges.mfa(hash, true);
        if (!purpose.equals(challenge.purpose())) {
            throw rejected(403, "IDENTITY_PURPOSE_MISMATCH");
        }
        if (challenge.consumedAt() != null || !challenge.deadline().isAfter(challenges.now())) {
            throw rejected(401, "INVALID_MFA_CHALLENGE");
        }
        if (revision != challenge.revision()) {
            throw rejected(409, "IDENTITY_STATE_CHANGED");
        }
        var episode = challenges.episode(admin.getId(), false);
        if (!episode.id().equals(challenge.episodeId()) || !episode.deadline().isAfter(challenges.now())) {
            throw rejected(401, "INVALID_MFA_CHALLENGE");
        }
        if (episode.failures() >= 5 || challenge.failures() >= 5) {
            throw exhausted(episode);
        }
        if (INITIAL.equals(purpose) && !challenges.bootstrapValid(challenge.bootstrapId(), admin.getId(), revision)) {
            throw rejected(403, "MFA_BOOTSTRAP_AUTHORIZATION_REQUIRED");
        }
        // Bootstrap acquisition can wait after the earlier checks. Use a fresh DB clock
        // only after all account, revision, challenge, episode and grant locks are held.
        requireDeadlines(challenge.deadline(), episode.deadline());
        return new Checked(admin, challenge, episode);
    }

    private void requireDeadlines(Instant challengeDeadline, Instant episodeDeadline) {
        Instant current = challenges.now();
        if (!challengeDeadline.isAfter(current) || !episodeDeadline.isAfter(current)) {
            throw rejected(401, "INVALID_MFA_CHALLENGE");
        }
    }

    private boolean enrolled(User admin) {
        boolean legacy = admin.getTwoFactorSecret() != null && !admin.getTwoFactorSecret().isBlank();
        boolean encrypted = challenges.factor(admin.getId()) != null;
        if (admin.isTwoFactorEnabled()) {
            if (legacy == encrypted) {
                throw rejected(409, "MFA_STATE_INCONSISTENT");
            }
            return true;
        }
        if (legacy || encrypted) {
            throw rejected(409, "MFA_STATE_INCONSISTENT");
        }
        return false;
    }

    private void requireActiveAdmin(User admin) {
        if (admin.getStatus() != UserStatus.ACTIVE || !"SUPER_ADMIN".equals(admin.getRoleCode())) {
            throw rejected(401, "INVALID_PLATFORM_CREDENTIALS");
        }
    }

    private Completion failed(IdentityChallengeStore.MfaChallenge challenge) {
        int attempts = challenges.failed(challenge);
        // The transaction commits this result before an HTTP failure is raised.
        return new Completion(null, attempts >= 5 ? 429 : 401,
                attempts >= 5 ? "MFA_ATTEMPTS_EXHAUSTED" : "INVALID_MFA_CODE",
                retryAfter(challenges.episode(challenge.userId(), false)));
    }

    private PlatformAuthTokenResponse completed(Completion result) {
        if (result.errorStatus() != 0) {
            throw new IdentityOperationException(result.errorStatus(), result.reason(), result.retryAfter());
        }
        return result.token();
    }

    private PlatformAuthTokenResponse issueAuthToken(User admin) {
        try {
            String token = jwtTokenService.generatePlatformAdminToken(admin);
            return new PlatformAuthTokenResponse(token, "Bearer", jwtTokenService.getExpirationSeconds(),
                    new AdminProfileResponse(admin.getId(), admin.getUsername(), admin.getEmail(), admin.getFullName(),
                            admin.getRoleCode()));
        } catch (RuntimeException signingFailure) {
            throw rejected(503, "IDENTITY_SIGNING_UNAVAILABLE");
        }
    }

    private void audit(User admin, AuditAction action, String reason, String ipAddress, String userAgent) {
        platformAuditLogRepository.saveAndFlush(PlatformAuditLog.builder().adminId(admin.getId())
                .adminUsername(admin.getUsername()).action(action).reason(reason)
                .details(Map.of("role", admin.getRoleCode())).ipAddress(ipAddress).userAgent(userAgent).build());
    }

    private IdentityOperationException rejected(int status, String reason) {
        return new IdentityOperationException(status, reason);
    }

    private long retryAfter(IdentityChallengeStore.Episode episode) {
        return Math.max(1, Duration.between(challenges.now(), episode.deadline()).getSeconds() + 1);
    }

    private IdentityOperationException exhausted(IdentityChallengeStore.Episode episode) {
        return new IdentityOperationException(429, "MFA_ATTEMPTS_EXHAUSTED", retryAfter(episode));
    }
}
