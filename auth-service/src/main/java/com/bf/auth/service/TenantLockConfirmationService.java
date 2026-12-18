package com.bf.auth.service;

import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.exception.IdentityOperationException;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class TenantLockConfirmationService {
    private final JdbcTemplate jdbc;
    private final IdentityProofs proofs;
    private final AccessRevocationStore access;

    public TenantLockConfirmationService(
            JdbcTemplate jdbc, IdentityProofs proofs, AccessRevocationStore access) {
        this.jdbc = jdbc;
        this.proofs = proofs;
        this.access = access;
    }

    public record Prepared(String proof, Instant expiresAt) {}

    private void bindConfirmation(UUID tenantId, UUID adminId) {
        jdbc.queryForObject("SELECT set_config('bf.lock_target',?,true)", String.class, tenantId.toString());
        jdbc.queryForObject("SELECT set_config('bf.lock_actor',?,true)", String.class, adminId.toString());
    }

    public Prepared prepare(UUID tenantId, UUID adminId, UpdateTenantStatusRequest request) {
        requireLockTarget(request.status());
        lockAdmin(adminId);
        bindConfirmation(tenantId, adminId);
        var snapshot = access.issuance(adminId, tenantId);
        String rawProof = proofs.issue();
        Instant expiresAt = snapshot.now().plusSeconds(300);
        jdbc.update(
                """
                INSERT INTO auth_tenant_lock_confirmations(proof_hash, admin_id, tenant_id, target_status,
                    reason_hash, admin_revision, tenant_revision, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                proofs.hash(rawProof),
                adminId,
                tenantId,
                request.status().name(),
                fingerprint(request),
                snapshot.userRevision(),
                snapshot.tenantRevision(),
                Timestamp.from(snapshot.now()),
                Timestamp.from(expiresAt));
        return new Prepared(rawProof, expiresAt);
    }

    public void consume(UUID tenantId, UUID adminId, UpdateTenantStatusRequest request) {
        if (request.lockProof() == null || request.lockProof().isBlank()) {
            throw rejected("TENANT_LOCK_CONFIRMATION_REQUIRED");
        }
        String hash;
        try {
            hash = proofs.hash(request.lockProof());
        } catch (IdentityOperationException invalid) {
            throw rejected("INVALID_TENANT_LOCK_PROOF");
        }
        lockAdmin(adminId);
        bindConfirmation(tenantId, adminId);
        var rows =
                jdbc.query(
                        """
                        SELECT admin_revision, tenant_revision FROM auth_tenant_lock_confirmations
                        WHERE proof_hash = ? AND admin_id = ? AND tenant_id = ? AND target_status = ?
                            AND reason_hash = ? FOR UPDATE
                        """,
                        (row, index) -> new Revisions(row.getLong(1), row.getLong(2)),
                        hash,
                        adminId,
                        tenantId,
                        request.status().name(),
                        fingerprint(request));
        if (rows.isEmpty()) {
            throw rejected("INVALID_TENANT_LOCK_PROOF");
        }
        var snapshot = access.issuance(adminId, tenantId);
        Revisions expected = rows.getFirst();
        if (expected.admin() != snapshot.userRevision()
                || expected.tenant() != snapshot.tenantRevision()) {
            throw rejected("INVALID_TENANT_LOCK_PROOF");
        }
        int consumed =
                jdbc.update(
                        """
                        UPDATE auth_tenant_lock_confirmations SET used_at = clock_timestamp()
                        WHERE proof_hash = ? AND used_at IS NULL AND expires_at > clock_timestamp()
                        """,
                        hash);
        if (consumed != 1) {
            throw rejected("INVALID_TENANT_LOCK_PROOF");
        }
    }

    private void lockAdmin(UUID adminId) {
        AuthSqlScope.bind(jdbc, "bf.auth_subject", adminId);
        var eligible =
                jdbc.queryForList(
                        """
                        SELECT id FROM users WHERE id = ? AND role_code = 'SUPER_ADMIN'
                            AND status = 'ACTIVE' AND tenant_id IS NULL FOR UPDATE
                        """,
                        UUID.class,
                        adminId);
        if (eligible.isEmpty()) {
            throw new IdentityOperationException(403, "PLATFORM_ADMIN_REQUIRED");
        }
    }

    private void requireLockTarget(TenantStatus status) {
        if (status != TenantStatus.SUSPENDED && status != TenantStatus.INACTIVE) {
            throw new IdentityOperationException(400, "INVALID_TENANT_LOCK_TARGET");
        }
    }

    private String fingerprint(UpdateTenantStatusRequest request) {
        String reason = request.reason() == null ? "NULL" : "VALUE:" + request.reason();
        return AccessVerificationService.digest(
                "TENANT_LOCK:v1\n" + request.status().name() + "\n" + reason);
    }

    private IdentityOperationException rejected(String reason) {
        return new IdentityOperationException(409, reason);
    }

    private record Revisions(long admin, long tenant) {}
}
