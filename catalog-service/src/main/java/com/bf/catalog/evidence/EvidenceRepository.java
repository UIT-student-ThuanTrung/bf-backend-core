package com.bf.catalog.evidence;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Scoped persistence facts; callers own the capture/claim protocol and transaction. */
@Repository
public class EvidenceRepository {
    record StoredReceipt(String canonicalJson, String digest) {}
    record Ledger(String requestHash, String state, UUID evidenceId, Integer errorStatus, String errorCode) {}
    record EvidenceRow(UUID requestId, UUID bindingRequestId, UUID orderId, UUID sendPartId,
                       Instant expiresAt, StoredReceipt receipt) {}
    record ClaimRow(String requestHash, StoredReceipt receipt) {}
    record NewEvidence(UUID evidenceId, UUID requestId, UUID bindingRequestId, UUID orderId,
                       UUID sendPartId, StoredReceipt receipt, Instant capturedAt, Instant expiresAt) {}
    record NewClaim(UUID requestId, UUID claimId, UUID evidenceId, String requestHash,
                    String canonicalRequest, UUID bindingRequestId, UUID orderId, UUID sendPartId,
                    String bindingContentDigest, StoredReceipt receipt, Instant claimedAt) {}
    record AuditActor(UUID principalId, String credentialId, String grantRevision) {}

    private final JdbcTemplate jdbc;
    private final EvidenceGraphReader graph;

    @Autowired
    public EvidenceRepository(JdbcTemplate jdbc) {
        this(jdbc, new EvidenceGraphReader(jdbc));
    }

    EvidenceRepository(JdbcTemplate jdbc, EvidenceGraphReader graph) {
        this.jdbc = jdbc;
        this.graph = graph;
    }

    void insertReceived(EvidenceSettings.Scope scope, UUID request, String hash, String canonicalRequest) {
        jdbc.update("insert into catalog_evidence_requests(tenant_id,branch_id,request_id,request_hash,canonical_request) values(?,?,?,?,?) on conflict do nothing",
                scope.tenantId(), scope.branchId(), request, hash, canonicalRequest);
    }

    Ledger loadRequest(EvidenceSettings.Scope scope, UUID request, boolean lock) {
        return jdbc.queryForObject("select * from catalog_evidence_requests where tenant_id=? and branch_id=? and request_id=?"
                        + (lock ? " for update" : ""),
                (row, index) -> new Ledger(row.getString("request_hash"), row.getString("state"),
                        row.getObject("evidence_id", UUID.class), row.getObject("error_status", Integer.class),
                        row.getString("error_code")), scope.tenantId(), scope.branchId(), request);
    }

    Optional<StoredReceipt> findEvidenceReceipt(EvidenceSettings.Scope scope, UUID evidence) {
        return jdbc.query("select canonical_json,digest from catalog_owner_evidence where tenant_id=? and branch_id=? and evidence_id=?",
                (row, index) -> storedReceipt(row), scope.tenantId(), scope.branchId(), evidence).stream().findFirst();
    }

    Optional<StoredReceipt> findClaimReceipt(EvidenceSettings.Scope scope, UUID evidence, UUID request) {
        return jdbc.query("select canonical_json,digest from catalog_evidence_claims where tenant_id=? and branch_id=? and evidence_id=? and claim_request_id=?",
                (row, index) -> storedReceipt(row), scope.tenantId(), scope.branchId(), evidence, request).stream().findFirst();
    }

    Optional<ClaimRow> findClaim(EvidenceSettings.Scope scope, UUID request) {
        return jdbc.query("select * from catalog_evidence_claims where tenant_id=? and branch_id=? and claim_request_id=?",
                (row, index) -> new ClaimRow(row.getString("request_hash"), storedReceipt(row)),
                scope.tenantId(), scope.branchId(), request).stream().findFirst();
    }

    Optional<EvidenceRow> findEvidence(EvidenceSettings.Scope scope, UUID evidence) {
        return jdbc.query("select * from catalog_owner_evidence where tenant_id=? and branch_id=? and evidence_id=?",
                (row, index) -> new EvidenceRow(row.getObject("request_id", UUID.class),
                        row.getObject("binding_request_id", UUID.class), row.getObject("order_id", UUID.class),
                        row.getObject("send_part_id", UUID.class), row.getTimestamp("expires_at").toInstant(),
                        storedReceipt(row)), scope.tenantId(), scope.branchId(), evidence).stream().findFirst();
    }

    boolean hasPurposeClaim(EvidenceSettings.Scope scope, UUID order, UUID part) {
        return !jdbc.queryForList("select claim_request_id from catalog_evidence_claims where tenant_id=? and branch_id=? and order_id=? and send_part_id=?",
                scope.tenantId(), scope.branchId(), order, part).isEmpty();
    }

    Instant transactionTime() {
        return Objects.requireNonNull(jdbc.queryForObject("select transaction_timestamp()", Timestamp.class)).toInstant();
    }

    Instant clockTime() {
        return Objects.requireNonNull(jdbc.queryForObject("select clock_timestamp()", Timestamp.class)).toInstant();
    }

    ObjectNode readGraph(UUID tenant, UUID variant, Set<UUID> selected) {
        return graph.read(tenant, variant, selected);
    }

    void insertEvidence(EvidenceSettings.Scope scope, NewEvidence evidence) {
        jdbc.update("insert into catalog_owner_evidence(tenant_id,branch_id,evidence_id,request_id,binding_request_id,order_id,send_part_id,digest,canonical_json,captured_at,expires_at) values(?,?,?,?,?,?,?,?,?,?,?)",
                scope.tenantId(), scope.branchId(), evidence.evidenceId(), evidence.requestId(),
                evidence.bindingRequestId(), evidence.orderId(), evidence.sendPartId(),
                evidence.receipt().digest(), evidence.receipt().canonicalJson(),
                Timestamp.from(evidence.capturedAt()), Timestamp.from(evidence.expiresAt()));
    }

    void markCaptured(EvidenceSettings.Scope scope, UUID request, UUID evidence) {
        jdbc.update("update catalog_evidence_requests set state='CAPTURED',evidence_id=? where tenant_id=? and branch_id=? and request_id=?",
                evidence, scope.tenantId(), scope.branchId(), request);
    }

    int rejectReceived(EvidenceSettings.Scope scope, UUID request, String code, int status) {
        return jdbc.update("update catalog_evidence_requests set state='REJECTED',error_code=?,error_status=? where tenant_id=? and branch_id=? and request_id=? and state='RECEIVED'",
                code, status, scope.tenantId(), scope.branchId(), request);
    }

    void insertClaim(EvidenceSettings.Scope scope, NewClaim claim) {
        jdbc.update("insert into catalog_evidence_claims(tenant_id,branch_id,claim_request_id,claim_id,evidence_id,request_hash,canonical_request,binding_request_id,order_id,send_part_id,binding_content_digest,digest,canonical_json,claimed_at) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                scope.tenantId(), scope.branchId(), claim.requestId(), claim.claimId(), claim.evidenceId(),
                claim.requestHash(), claim.canonicalRequest(), claim.bindingRequestId(), claim.orderId(),
                claim.sendPartId(), claim.bindingContentDigest(), claim.receipt().digest(),
                claim.receipt().canonicalJson(), Timestamp.from(claim.claimedAt()));
    }

    void appendAudit(EvidenceSettings.Scope scope, UUID request, String action, AuditActor actor) {
        jdbc.update("insert into catalog_evidence_audit(tenant_id,branch_id,audit_id,request_id,action,principal_id,credential_id,grant_revision) values(?,?,?,?,?,?,?,?)",
                scope.tenantId(), scope.branchId(), UUID.randomUUID(), request, action,
                actor == null ? null : actor.principalId(), actor == null ? null : actor.credentialId(),
                actor == null ? null : actor.grantRevision());
    }

    private static StoredReceipt storedReceipt(ResultSet row) throws SQLException {
        return new StoredReceipt(row.getString("canonical_json"), row.getString("digest"));
    }
}
