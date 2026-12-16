package com.bf.auth.service;

import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.UserRepository;
import com.bf.common.multitenancy.TenantContextHolder;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OwnerMfaService {
    private static final String VERIFY = "VERIFY";
    private static final String REENROLL = "REENROLL";
    private static final String FIRST_CONFIRM = "FIRST_CONFIRM";
    private static final String RECOVERY_CONFIRM = "RECOVERY_CONFIRM";

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final IdentityProofs proofs;
    private final IdentityChallengeStore identities;
    private final MfaSecretProtection secrets;
    private final TotpService totp;
    private final PasswordEncoder passwords;
    private final TokenRevocationService revocations;
    private final TransactionTemplate writes;
    private final boolean enrollmentEnabled;

    public OwnerMfaService(
            JdbcTemplate jdbc, UserRepository users, IdentityProofs proofs,
            IdentityChallengeStore identities, MfaSecretProtection secrets, TotpService totp,
            PasswordEncoder passwords, TokenRevocationService revocations,
            PlatformTransactionManager transactionManager,
            @Value("${auth.owner-mfa.enrollment-enabled:false}") boolean enrollmentEnabled) {
        this.jdbc = jdbc;
        this.users = users;
        this.proofs = proofs;
        this.identities = identities;
        this.secrets = secrets;
        this.totp = totp;
        this.passwords = passwords;
        this.revocations = revocations;
        this.writes = new TransactionTemplate(transactionManager);
        this.enrollmentEnabled = enrollmentEnabled;
    }

    public record LoginChallenge(String status, String challengeToken, Instant expiresAt) {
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

    public record VerifiedOwner(User user, UUID tenantId) {}

    private record Pending(String hash, UUID actor, String purpose, long revision, Instant expiry,
                           UUID tenantId, String pendingFactor) {}

    /**
     * The caller holds the users row lock from password authentication through token issuance.
     */
    public LoginChallenge challengeFor(User owner, UUID tenantId, boolean challengeSupported) {
        UUID actor = owner.getId();
        boolean active = identities.factor(actor) != null;
        boolean reenrollment = needsReenrollment(actor);
        if (active && reenrollment || owner.isTwoFactorEnabled() || owner.getTwoFactorSecret() != null) {
            throw rejected("OWNER_MFA_STATE_INCONSISTENT", 409);
        }
        if (!active && !reenrollment) {
            return null;
        }
        if (!challengeSupported) {
            throw rejected("OWNER_MFA_CLIENT_REQUIRED", 409);
        }
        return issueChallenge(actor, tenantId, VERIFY);
    }

    public Enrollment enroll(UUID actor, String password) {
        requireEnrollmentEnabled();
        Enrollment result = writes.execute(status -> {
            User owner = lockOwner(actor);
            requireAvailableEpisode(actor);
            if (identities.factor(actor) != null || needsReenrollment(actor)
                    || owner.isTwoFactorEnabled() || owner.getTwoFactorSecret() != null) {
                throw rejected("OWNER_MFA_ENROLLMENT_DENIED", 403);
            }
            if (!passwords.matches(password, owner.getPasswordHash())) {
                fail(actor);
                return null;
            }
            return issueEnrollment(owner, null, FIRST_CONFIRM);
        });
        return completed(result);
    }

    @Transactional
    public Enrollment reenroll(String proof) {
        Pending pending = load(proof);
        User owner = lockOwner(pending.actor());
        check(pending, REENROLL);
        if (!needsReenrollment(pending.actor()) || identities.factor(pending.actor()) != null) {
            throw rejected("OWNER_MFA_ENROLLMENT_DENIED", 403);
        }
        return issueEnrollment(owner, pending.tenantId(), RECOVERY_CONFIRM);
    }

    public BackupCodes confirm(UUID sessionActor, String proof, String code, boolean recovery) {
        if (!recovery) {
            requireEnrollmentEnabled();
        }
        BackupCodes result = writes.execute(status -> {
            Pending pending = load(proof);
            User owner = lockOwner(pending.actor());
            check(pending, recovery ? RECOVERY_CONFIRM : FIRST_CONFIRM);
            UUID actor = owner.getId();
            if ((!recovery && !actor.equals(sessionActor)) || needsReenrollment(actor) != recovery
                    || identities.factor(actor) != null) {
                throw rejected("OWNER_MFA_ENROLLMENT_DENIED", 403);
            }
            String secret = secrets.decrypt(actor, "OWNER_PENDING", pending.pendingFactor());
            if (!totp.verifyCode(secret, code)) {
                fail(actor);
                return null;
            }
            consume(pending);
            identities.installFactor(actor, secrets.encrypt(actor, "OWNER_ACTIVE", secret));
            jdbc.update("delete from auth_owner_mfa_reenrollment where user_id=?", actor);
            revokeSessions(actor);
            audit(actor, recovery ? "REENROLLED" : "ENROLLED");
            var backupCodes = IntStream.range(0, 8).mapToObj(i -> proofs.issue()).toList();
            jdbc.update("delete from auth_owner_mfa_backup_codes where user_id=?", actor);
            for (String backupCode : backupCodes) {
                jdbc.update("insert into auth_owner_mfa_backup_codes(user_id,proof_hash) values (?,?)",
                        actor, proofs.hash(backupCode));
            }
            return new BackupCodes(backupCodes);
        });
        return completed(result);
    }

    public <T> T verify(String proof, String code, Function<VerifiedOwner, T> issueSession) {
        T result = writes.execute(status -> {
            Pending pending = load(proof);
            User owner = lockOwner(pending.actor());
            check(pending, VERIFY);
            String active = activeFactor(pending.actor());
            if (!totp.verifyCode(secrets.decrypt(pending.actor(), "OWNER_ACTIVE", active), code)) {
                fail(pending.actor());
                return null;
            }
            consume(pending);
            return issueSession.apply(new VerifiedOwner(owner, pending.tenantId()));
        });
        return completed(result);
    }

    public LoginChallenge recover(String proof, String backupCode) {
        LoginChallenge result = writes.execute(status -> {
            Pending pending = load(proof);
            lockOwner(pending.actor());
            check(pending, VERIFY);
            UUID actor = pending.actor();
            if (identities.factor(actor) == null && !needsReenrollment(actor)) {
                throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
            }
            String hash;
            try {
                hash = proofs.hash(backupCode);
            } catch (IdentityOperationException malformed) {
                fail(actor);
                return null;
            }
            if (jdbc.update("delete from auth_owner_mfa_backup_codes where user_id=? and proof_hash=?",
                    actor, hash) != 1) {
                fail(actor);
                return null;
            }
            consume(pending);
            jdbc.update("delete from auth_mfa_factors where user_id=?", actor);
            jdbc.update("insert into auth_owner_mfa_reenrollment(user_id) values (?) on conflict do nothing", actor);
            revokeSessions(actor);
            audit(actor, "RECOVERED");
            return issueChallenge(actor, pending.tenantId(), REENROLL);
        });
        return completed(result);
    }

    private LoginChallenge issueChallenge(UUID actor, UUID tenantId, String purpose) {
        String proof = proofs.issue();
        Instant expiry = issue(actor, tenantId, purpose, proof, null);
        String status = VERIFY.equals(purpose) ? "MFA_REQUIRED" : "MFA_REENROLL_REQUIRED";
        return new LoginChallenge(status, proof, expiry);
    }

    private Enrollment issueEnrollment(User owner, UUID tenantId, String purpose) {
        String secret = totp.generateSecret();
        String proof = proofs.issue();
        String protectedFactor = secrets.encrypt(owner.getId(), "OWNER_PENDING", secret);
        Instant expiry = issue(owner.getId(), tenantId, purpose, proof, protectedFactor);
        return new Enrollment(proof, secret, totp.generateQrCodeUri(secret, owner.getEmail(), "BF Platform"), expiry);
    }

    private Instant issue(UUID actor, UUID tenantId, String purpose, String proof, String factor) {
        long revision = identities.lockState(actor);
        Instant expiry = requireAvailableEpisode(actor).deadline();
        jdbc.update("""
                insert into auth_owner_mfa_pending(user_id,proof_hash,purpose,revision,expires_at,tenant_id,pending_factor)
                values (?,?,?,?,?,?,?)
                on conflict(user_id) do update set proof_hash=excluded.proof_hash,purpose=excluded.purpose,
                    revision=excluded.revision,expires_at=excluded.expires_at,tenant_id=excluded.tenant_id,
                    pending_factor=excluded.pending_factor
                """, actor, proofs.hash(proof), purpose, revision, Timestamp.from(expiry), tenantId, factor);
        return expiry;
    }

    private Pending load(String proof) {
        return loadHash(proofs.hash(proof));
    }

    private Pending loadHash(String hash) {
        var rows = jdbc.query("""
                select user_id,purpose,revision,expires_at,tenant_id,pending_factor
                from auth_owner_mfa_pending where proof_hash=?
                """, (rs, row) -> new Pending(hash, rs.getObject(1, UUID.class), rs.getString(2),
                rs.getLong(3), rs.getTimestamp(4).toInstant(), rs.getObject(5, UUID.class), rs.getString(6)), hash);
        if (rows.isEmpty()) {
            throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
        }
        return rows.getFirst();
    }

    private User lockOwner(UUID actor) {
        User user = TenantContextHolder.executeAsSystem(() -> users.lockById(actor))
                .orElseThrow(() -> rejected("INVALID_OWNER_MFA_CHALLENGE", 401));
        if (!"OWNER".equals(user.getRoleCode()) || user.getStatus() != UserStatus.ACTIVE) {
            throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
        }
        return user;
    }

    private void check(Pending pending, String purpose) {
        long revision = identities.lockState(pending.actor());
        Pending current = loadHash(pending.hash());
        var episode = identities.episode(pending.actor(), false);
        if (!purpose.equals(current.purpose()) || revision != current.revision()
                || !current.expiry().isAfter(identities.now())) {
            throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
        }
        if (episode.failures() >= 5) {
            throw rejected("MFA_ATTEMPTS_EXHAUSTED", 429);
        }
    }

    private IdentityChallengeStore.Episode requireAvailableEpisode(UUID actor) {
        var episode = identities.episode(actor, true);
        if (episode.failures() >= 5) {
            throw rejected("MFA_ATTEMPTS_EXHAUSTED", 429);
        }
        return episode;
    }

    private void fail(UUID actor) {
        jdbc.update("""
                update auth_mfa_episodes set failures=failures+1
                where user_id=? and failures<5 and expires_at>clock_timestamp()
                """, actor);
    }

    private void consume(Pending pending) {
        if (jdbc.update("""
                delete from auth_owner_mfa_pending
                where user_id=? and proof_hash=? and expires_at>clock_timestamp()
                """, pending.actor(), pending.hash()) != 1) {
            throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
        }
    }

    private boolean needsReenrollment(UUID actor) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from auth_owner_mfa_reenrollment where user_id=?)", Boolean.class, actor));
    }

    private String activeFactor(UUID actor) {
        String factor = identities.factor(actor);
        if (factor == null || needsReenrollment(actor)) {
            throw rejected("INVALID_OWNER_MFA_CHALLENGE", 401);
        }
        return factor;
    }

    private void revokeSessions(UUID actor) {
        revocations.revokeAllUserTokens(actor);
        // Access admission and refresh compare the same durable user revision.
    }

    private void audit(UUID actor, String action) {
        jdbc.update("insert into auth_owner_mfa_audit(user_id,action) values (?,?)", actor, action);
    }

    private <T> T completed(T result) {
        if (result == null) {
            throw rejected("INVALID_OWNER_MFA_CODE", 401);
        }
        return result;
    }

    private void requireEnrollmentEnabled() {
        if (!enrollmentEnabled) {
            throw rejected("OWNER_MFA_ENROLLMENT_UNAVAILABLE", 409);
        }
    }

    private IdentityOperationException rejected(String reason, int status) {
        return new IdentityOperationException(status, reason);
    }
}
