package com.bf.catalog.evidence;

import com.bf.catalog.evidence.EvidenceRepository.AuditActor;
import com.bf.catalog.evidence.EvidenceRepository.Ledger;
import com.bf.catalog.evidence.EvidenceRepository.NewClaim;
import com.bf.catalog.evidence.EvidenceRepository.NewEvidence;
import com.bf.catalog.evidence.EvidenceRepository.StoredReceipt;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import static com.bf.catalog.evidence.EvidenceJson.canonical;
import static com.bf.catalog.evidence.EvidenceJson.digest;
import static com.bf.catalog.evidence.EvidenceJson.fields;
import static com.bf.catalog.evidence.EvidenceJson.hash;
import static com.bf.catalog.evidence.EvidenceJson.id;
import static com.bf.catalog.evidence.EvidenceJson.object;
import static com.bf.catalog.evidence.EvidenceJson.stored;
import static com.bf.catalog.evidence.EvidenceJson.time;
import static com.bf.catalog.evidence.EvidenceJson.uuid;
import static com.bf.catalog.evidence.EvidenceJson.version;
import static com.bf.catalog.evidence.EvidenceJson.wire;

@Service
public class EvidenceService {
    public record Receipt(Map<String, Object> data, String etag, boolean created) {}

    private final EvidenceRepository repository;
    private final EvidenceTransactions transactions;
    private final EvidenceSettings settings;

    public EvidenceService(EvidenceRepository repository, EvidenceTransactions transactions,
                           EvidenceSettings settings) {
        this.repository = repository;
        this.transactions = transactions;
        this.settings = settings;
    }

    private ObjectNode scope(EvidenceSettings.Scope scope) {
        return object().put("tenantId", scope.tenantId().toString()).put("branchId", scope.branchId().toString());
    }

    private String request(EvidenceSettings.Scope scope, String path, ObjectNode body, String etag) {
        var normalized = object();
        normalized.put("method", "POST");
        normalized.put("path", path);
        normalized.set("scope", scope(scope));
        normalized.set("body", body);
        if (etag != null) normalized.put("ifMatch", etag);
        return canonical(normalized);
    }

    private Receipt receipt(StoredReceipt row, String prefix, boolean created) {
        String bytes = row.canonicalJson();
        String digest = row.digest();
        var payload = stored(bytes);
        if (!hash(prefix.equals("ce1") ? "CATALOG_EVIDENCE" : "CATALOG_CLAIM", bytes).equals(digest)) {
            throw new IllegalStateException("Stored evidence digest mismatch");
        }
        payload.put("canonicalJson", bytes);
        payload.put("digest", digest);
        return new Receipt(wire(payload), '"' + prefix + ":" + digest + '"', created);
    }

    private Receipt evidence(EvidenceSettings.Scope scope, UUID id, boolean created) {
        var row = repository.findEvidenceReceipt(scope, id)
                .orElseThrow(() -> new EvidenceFailure(404, "EVIDENCE_NOT_FOUND"));
        return receipt(row, "ce1", created);
    }

    public Receipt get(EvidenceSettings.Scope scope, UUID id) {
        return transactions.readCommitted(scope, () -> evidence(scope, id, false));
    }

    public Receipt getClaim(EvidenceSettings.Scope scope, UUID evidence, UUID request) {
        return transactions.readCommitted(scope, () -> {
            var row = repository.findClaimReceipt(scope, evidence, request)
                    .orElseThrow(() -> new EvidenceFailure(404, "EVIDENCE_NOT_FOUND"));
            return receipt(row, "cc1", false);
        });
    }

    public Receipt capture(EvidenceSettings.Scope scope, ObjectNode input) {
        fields(input, "schemaVersion", "requestId", "bindingRequestId", "orderId", "sendPartId",
                "variantId", "quantity", "selectedOptionItemIds");
        version(input);
        UUID request = id(input, "requestId");
        UUID binding = id(input, "bindingRequestId");
        UUID order = id(input, "orderId");
        UUID part = id(input, "sendPartId");
        UUID variant = id(input, "variantId");
        if (!input.path("quantity").isIntegralNumber() || !input.path("quantity").canConvertToInt()
                || input.path("quantity").intValue() < 1 || !input.path("selectedOptionItemIds").isArray()) {
            throw new EvidenceFailure(400, "INVALID_SCHEMA");
        }
        var selected = new TreeSet<UUID>(Comparator.comparing(UUID::toString));
        for (var value : input.path("selectedOptionItemIds")) {
            if (!value.isTextual()) throw new EvidenceFailure(400, "INVALID_SCHEMA");
            if (!selected.add(uuid(value.textValue()))) throw new EvidenceFailure(400, "DUPLICATE_SELECTION");
        }
        var normalized = input.deepCopy();
        var array = normalized.putArray("selectedOptionItemIds");
        selected.forEach(item -> array.add(item.toString()));
        String canonicalRequest = request(scope, EvidenceSecurity.ROOT, normalized, null);
        String requestHash = hash("CATALOG_CAPTURE_REQUEST", canonicalRequest);

        // RECEIVED must commit independently, outside the business-rejection catch.
        transactions.readCommitted(scope, () -> {
            repository.insertReceived(scope, request, requestHash, canonicalRequest);
            matching(repository.loadRequest(scope, request, false).requestHash(), requestHash);
            return true;
        });
        try {
            return transactions.repeatableRead(scope, () -> {
                var ledger = repository.loadRequest(scope, request, true);
                matching(ledger.requestHash(), requestHash);
                var old = outcome(scope, ledger);
                if (old != null) return old;

                Instant at = repository.transactionTime();
                var admission = settings.admission(scope, at);
                Instant expires;
                try {
                    expires = at.plus(admission.admissionWindow());
                    if (expires.getEpochSecond() > 253402300799L) throw new ArithmeticException();
                } catch (Exception exception) {
                    throw new EvidenceFailure(503, "EVIDENCE_ADMISSION_UNCONFIGURED");
                }
                var owner = repository.readGraph(scope.tenantId(), variant, selected);
                UUID evidence = UUID.randomUUID();
                var payload = object();
                payload.put("schemaVersion", 1);
                payload.put("canonicalizationRevision", "BF_US18_CANON_V2");
                payload.put("evidenceId", evidence.toString());
                payload.put("revision", "1");
                payload.set("scope", scope(scope));
                payload.put("requestId", request.toString());
                payload.put("requestHash", requestHash);
                var purpose = normalized.deepCopy();
                purpose.remove(List.of("schemaVersion", "requestId"));
                payload.set("purpose", purpose);
                payload.put("capturedAt", time(at));
                payload.put("expiresAt", time(expires));
                payload.put("admissionPolicyRevision", admission.revision());
                payload.put("admissionApprovalReference", admission.approvalReference());
                payload.set("ownerGraph", owner);
                String bytes = canonical(payload);
                String digest = hash("CATALOG_EVIDENCE", bytes);
                repository.insertEvidence(scope, new NewEvidence(evidence, request, binding, order, part,
                        new StoredReceipt(bytes, digest), at, expires));
                repository.markCaptured(scope, request, evidence);
                audit(scope, request, "CAPTURED");
                return evidence(scope, evidence, true);
            });
        } catch (EvidenceFailure rejected) {
            if (rejected.status >= 500) throw rejected;
            transactions.readCommitted(scope, () -> {
                int changed = repository.rejectReceived(scope, request, rejected.code, rejected.status);
                if (changed == 1) audit(scope, request, "REJECTED");
                return true;
            });
            return transactions.readCommitted(scope, () -> {
                var result = outcome(scope, repository.loadRequest(scope, request, false));
                if (result != null) return result;
                throw rejected;
            });
        }
    }

    private void matching(String storedHash, String requestHash) {
        if (!requestHash.equals(storedHash)) throw new EvidenceFailure(409, "REQUEST_HASH_CONFLICT");
    }

    private Receipt outcome(EvidenceSettings.Scope scope, Ledger row) {
        if ("CAPTURED".equals(row.state())) return evidence(scope, row.evidenceId(), false);
        if ("REJECTED".equals(row.state())) throw new EvidenceFailure(row.errorStatus(), row.errorCode());
        return null;
    }

    private void audit(EvidenceSettings.Scope scope, UUID request, String action) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var principal = authentication != null && authentication.getPrincipal() instanceof EvidenceSecurity.Principal who
                ? who : null;
        var actor = principal == null ? null
                : new AuditActor(principal.principalId(), principal.credentialId(), principal.grantRevision());
        repository.appendAudit(scope, request, action, actor);
    }

    public Receipt claim(EvidenceSettings.Scope scope, UUID evidence, ObjectNode input, String etag) {
        fields(input, "schemaVersion", "claimRequestId", "bindingRequestId", "orderId", "sendPartId",
                "evidenceDigest", "bindingContentDigest");
        version(input);
        UUID request = id(input, "claimRequestId");
        UUID binding = id(input, "bindingRequestId");
        UUID order = id(input, "orderId");
        UUID part = id(input, "sendPartId");
        String expected = digest(input, "evidenceDigest");
        String bindingDigest = digest(input, "bindingContentDigest");
        if (etag == null) throw new EvidenceFailure(428, "IF_MATCH_REQUIRED");
        if (!etag.matches("\"ce1:[0-9a-f]{64}\"")) throw new EvidenceFailure(400, "INVALID_SCHEMA");
        String canonicalRequest = request(scope, EvidenceSecurity.ROOT + "/" + evidence + "/binding-claims", input, etag);
        String requestHash = hash("CATALOG_CLAIM_REQUEST", canonicalRequest);
        return transactions.readCommitted(scope, () -> {
            var prior = repository.findClaim(scope, request);
            if (prior.isPresent()) {
                matching(prior.get().requestHash(), requestHash);
                return receipt(prior.get().receipt(), "cc1", false);
            }
            var row = repository.findEvidence(scope, evidence)
                    .orElseThrow(() -> new EvidenceFailure(404, "EVIDENCE_NOT_FOUND"));
            // Lock the mutable parent; immutable evidence does not require an UPDATE grant.
            repository.loadRequest(scope, row.requestId(), true);
            prior = repository.findClaim(scope, request);
            if (prior.isPresent()) {
                matching(prior.get().requestHash(), requestHash);
                return receipt(prior.get().receipt(), "cc1", false);
            }
            if (!etag.equals("\"ce1:" + row.receipt().digest() + "\"") || !expected.equals(row.receipt().digest())) {
                throw new EvidenceFailure(412, "EVIDENCE_ETAG_MISMATCH");
            }
            if (!binding.equals(row.bindingRequestId()) || !order.equals(row.orderId()) || !part.equals(row.sendPartId())) {
                throw new EvidenceFailure(409, "BINDING_CONTENT_CONFLICT");
            }
            if (repository.hasPurposeClaim(scope, order, part)) throw new EvidenceFailure(409, "PURPOSE_ALREADY_CLAIMED");
            Instant at = repository.clockTime();
            if (!at.isBefore(row.expiresAt())) throw new EvidenceFailure(409, "EVIDENCE_ADMISSION_EXPIRED");

            UUID claim = UUID.randomUUID();
            var payload = input.deepCopy();
            payload.put("claimId", claim.toString());
            payload.put("evidenceId", evidence.toString());
            payload.put("requestHash", requestHash);
            payload.set("scope", scope(scope));
            payload.put("claimedAt", time(at));
            payload.put("canonicalizationRevision", "BF_US18_CANON_V2");
            String bytes = canonical(payload);
            String digest = hash("CATALOG_CLAIM", bytes);
            var storedReceipt = new StoredReceipt(bytes, digest);
            repository.insertClaim(scope, new NewClaim(request, claim, evidence, requestHash, canonicalRequest,
                    binding, order, part, bindingDigest, storedReceipt, at));
            audit(scope, row.requestId(), "CLAIMED");
            return receipt(storedReceipt, "cc1", true);
        });
    }
}
