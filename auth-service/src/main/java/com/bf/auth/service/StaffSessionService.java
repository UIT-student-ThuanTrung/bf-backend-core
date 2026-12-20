package com.bf.auth.service;

import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.entity.User;
import com.bf.auth.mapper.StaffMapper;
import com.bf.auth.repository.UserRepository;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jwt.SignedJWT;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
public class StaffSessionService {
    public static final long ACCESS_SECONDS = 900;
    private final JdbcTemplate jdbc;
    private final IdentityProofs proofs;
    private final AccessRevocationStore accessStore;
    private final JwtTokenService tokens;
    private final UserRepository users;
    private final StaffMapper mapper;

    public StaffSessionService(
            JdbcTemplate jdbc,
            IdentityProofs proofs,
            AccessRevocationStore accessStore,
            JwtTokenService tokens,
            UserRepository users,
            StaffMapper mapper) {
        this.jdbc = jdbc;
        this.proofs = proofs;
        this.accessStore = accessStore;
        this.tokens = tokens;
        this.users = users;
        this.mapper = mapper;
    }

    public record RefreshGrant(String refreshToken, Instant refreshExpiresAt) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public RefreshGrant issueRefreshForAccess(User user, UUID tenantId, String access) {
        var authority = accessStore.issuance(user.getId(), tenantId);
        UUID sessionId = UUID.randomUUID();
        String refresh = proofs.issue();
        Instant expiry = authority.now().plusSeconds(28800);
        UUID effectiveBranch;
        try {
            String branch = SignedJWT.parse(access).getJWTClaimsSet().getStringClaim("branch_id");
            effectiveBranch = branch == null ? null : UUID.fromString(branch);
        } catch (ParseException malformed) {
            throw new IllegalStateException("Access issuer returned an invalid JWT", malformed);
        }
        if (effectiveBranch == null) {
            return new RefreshGrant(null, null);
        }
        bindSession(tenantId, effectiveBranch);
        jdbc.update(
                """
                INSERT INTO staff_refresh_sessions(id, token_hash, user_id, tenant_id, branch_id,
                    assigned_branch_id, role_code, user_revision, tenant_revision, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                sessionId,
                proofs.hash(refresh),
                user.getId(),
                tenantId,
                effectiveBranch,
                user.getBranchId(),
                user.getRoleCode(),
                authority.userRevision(),
                authority.tenantRevision(),
                Timestamp.from(authority.now()),
                Timestamp.from(expiry));
        rememberAccess(sessionId, access);
        return new RefreshGrant(refresh, expiry);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public StaffLoginResponse issue(User staff, UUID tenantId) {
        var authority = accessStore.issuance(staff.getId(), tenantId);
        UUID sessionId = UUID.randomUUID();
        String refresh = proofs.issue();
        Instant expiry = authority.now().plusSeconds(28800);
        String access = tokens.generateStaffToken(staff, tenantId, ACCESS_SECONDS);
        UUID effectiveBranch;
        try {
            String branch = SignedJWT.parse(access).getJWTClaimsSet().getStringClaim("branch_id");
            effectiveBranch = branch == null ? null : UUID.fromString(branch);
        } catch (ParseException malformed) {
            throw new IllegalStateException("Access issuer returned an invalid JWT", malformed);
        }
        if (effectiveBranch == null) {
            throw new BadRequestException("A working branch is required for staff login");
        }
        bindSession(tenantId, effectiveBranch);
        jdbc.update(
                """
                INSERT INTO staff_refresh_sessions(id, token_hash, user_id, tenant_id, branch_id,
                    assigned_branch_id, role_code, user_revision, tenant_revision, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                sessionId,
                proofs.hash(refresh),
                staff.getId(),
                tenantId,
                effectiveBranch,
                staff.getBranchId(),
                staff.getRoleCode(),
                authority.userRevision(),
                authority.tenantRevision(),
                Timestamp.from(authority.now()),
                Timestamp.from(expiry));
        rememberAccess(sessionId, access);
        return response(staff, access, refresh, expiry);
    }

    @Transactional
    public StaffLoginResponse refresh(String rawToken) {
        String hash = proofs.hash(rawToken);
        jdbc.queryForObject("SELECT set_config('bf.refresh_hash',?,true)", String.class, hash);
        var sessions =
                jdbc.query(
                        """
                        SELECT id, user_id, tenant_id, branch_id, assigned_branch_id, role_code, user_revision, tenant_revision,
                            expires_at, revoked_at FROM staff_refresh_sessions WHERE token_hash = ? FOR UPDATE
                        """,
                        (row, index) ->
                                new Session(
                                        row.getObject("id", UUID.class),
                                        row.getObject("user_id", UUID.class),
                                        row.getObject("tenant_id", UUID.class),
                                        row.getObject("branch_id", UUID.class),
                                        row.getObject("assigned_branch_id", UUID.class),
                                        row.getString("role_code"),
                                        row.getLong("user_revision"),
                                        row.getLong("tenant_revision"),
                                        row.getTimestamp("expires_at").toInstant(),
                                        row.getTimestamp("revoked_at") != null),
                        hash);
        if (sessions.isEmpty()) {
            throw invalidRefresh();
        }
        Session session = sessions.getFirst();
        UUID previousTenant = TenantContextHolder.getTenantId();
        UUID previousBranch = TenantContextHolder.getBranchId();
        try {
            TenantContextHolder.setTenantId(session.tenantId());
            TenantContextHolder.setBranchId(session.branchId());
            bindSession(session.tenantId(), session.branchId());
            accessStore.tenantScope(session.tenantId());
            accessStore.subject(session.userId());
            User staff = users.lockById(session.userId()).orElseThrow(this::invalidRefresh);
            var authority = accessStore.issuance(session.userId(), session.tenantId());
            if (session.revoked()
                    || !session.expiry().isAfter(authority.now())
                    || session.userRevision() != authority.userRevision()
                    || session.tenantRevision() != authority.tenantRevision()) {
                throw invalidRefresh();
            }
            boolean owner = "OWNER".equalsIgnoreCase(staff.getRoleCode());
            if ((!owner && !session.tenantId().equals(staff.getTenantId()))
                    || !Objects.equals(session.assignedBranchId(), staff.getBranchId())
                    || !session.role().equals(staff.getRoleCode())) {
                throw invalidRefresh();
            }
            String refresh = proofs.issue();
            long remaining = Duration.between(authority.now(), session.expiry()).getSeconds();
            if (remaining <= 0) {
                throw invalidRefresh();
            }
            long accessSeconds = Math.min(ACCESS_SECONDS, remaining);
            String access = tokens.generateStaffToken(staff, session.tenantId(), accessSeconds);
            try {
                if (SignedJWT.parse(access)
                        .getJWTClaimsSet()
                        .getExpirationTime()
                        .toInstant()
                        .isAfter(session.expiry())) {
                    throw invalidRefresh();
                }
            } catch (ParseException malformed) {
                throw new IllegalStateException("Access issuer returned an invalid JWT", malformed);
            }
            jdbc.update(
                    "UPDATE staff_refresh_sessions SET token_hash = ? WHERE id = ?",
                    proofs.hash(refresh),
                    session.id());
            rememberAccess(session.id(), access);
            StaffLoginResponse mapped =
                    mapper.toStaffLoginResponse(staff, access, "Bearer", accessSeconds);
            return mapped.withRefresh(refresh, session.expiry());
        } finally {
            TenantContextHolder.clear();
            if (previousTenant != null) {
                TenantContextHolder.setTenantId(previousTenant);
            }
            if (previousBranch != null) {
                TenantContextHolder.setBranchId(previousBranch);
            }
        }
    }

    private void rememberAccess(UUID sessionId, String access) {
        String tokenKey;
        try {
            var claims = SignedJWT.parse(access).getJWTClaimsSet();
            tokenKey =
                    AccessVerificationService.digest(claims.getIssuer() + "\n" + claims.getJWTID());
        } catch (ParseException malformed) {
            throw new IllegalStateException("Access issuer returned an invalid JWT", malformed);
        }
        jdbc.update(
                "INSERT INTO staff_refresh_access_tokens(token_key, session_id) VALUES (?, ?)",
                tokenKey,
                sessionId);
    }

    private StaffLoginResponse response(User staff, String access, String refresh, Instant expiry) {
        return mapper.toStaffLoginResponse(staff, access, "Bearer", ACCESS_SECONDS)
                .withRefresh(refresh, expiry);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPinChange(UUID tenant, UUID actor) {
        jdbc.update("""
                INSERT INTO staff_activity(event_id, tenant_id, branch_id, actor_id, staff_id, action)
                VALUES (?, ?, current_setting('app.branch_id')::uuid, ?, ?, 'STAFF_PIN')
                """, UUID.randomUUID(), tenant, actor, actor);
    }

    private void bindSession(UUID tenant, UUID branch) {
        jdbc.queryForObject("SELECT set_config('app.tenant_id',?,true)", String.class, tenant.toString());
        jdbc.queryForObject("SELECT set_config('app.branch_id',?,true)", String.class, branch.toString());
    }

    private UnauthorizedException invalidRefresh() {
        return new UnauthorizedException("Invalid or expired refresh token");
    }

    private record Session(
            UUID id,
            UUID userId,
            UUID tenantId,
            UUID branchId,
            UUID assignedBranchId,
            String role,
            long userRevision,
            long tenantRevision,
            Instant expiry,
            boolean revoked) {}
}
