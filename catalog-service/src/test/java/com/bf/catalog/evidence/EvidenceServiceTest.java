package com.bf.catalog.evidence;

import com.bf.catalog.evidence.EvidenceRepository.Ledger;
import com.bf.catalog.evidence.EvidenceRepository.ClaimRow;
import com.bf.catalog.evidence.EvidenceRepository.StoredReceipt;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.bf.catalog.evidence.EvidenceJson.hash;
import static com.bf.catalog.evidence.EvidenceJson.canonical;
import static com.bf.catalog.evidence.EvidenceJson.object;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Application ordering only; scoped transactions and authorization have provider-backed tests. */
class EvidenceServiceTest {
    private final EvidenceRepository repository = mock(EvidenceRepository.class);
    private final EvidenceTransactions transactions = mock(EvidenceTransactions.class);
    private final EvidenceSettings.Scope scope = new EvidenceSettings.Scope(UUID.randomUUID(), UUID.randomUUID());
    private final EvidenceService service = new EvidenceService(repository, transactions, new EvidenceSettings(null, null, null));

    @BeforeEach void executeCallbacks() {
        when(transactions.readCommitted(eq(scope), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        when(transactions.repeatableRead(eq(scope), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
    }

    private ObjectNode capture() {
        var input = object().put("schemaVersion", 1).put("requestId", UUID.randomUUID().toString())
                .put("bindingRequestId", UUID.randomUUID().toString()).put("orderId", UUID.randomUUID().toString())
                .put("sendPartId", UUID.randomUUID().toString()).put("variantId", UUID.randomUUID().toString()).put("quantity", 1);
        input.putArray("selectedOptionItemIds");
        return input;
    }

    @Test void invalidCaptureNeverStartsStorage() {
        var input = capture().put("quantity", 0);
        assertThatThrownBy(() -> service.capture(scope, input)).isInstanceOfSatisfying(EvidenceFailure.class,
                failure -> assertThat(failure.code).isEqualTo("INVALID_SCHEMA"));
        verifyNoInteractions(transactions, repository);
    }

    @Test void duplicateSelectionNeverStartsStorage() {
        var input = capture();
        String option = UUID.randomUUID().toString();
        input.withArray("selectedOptionItemIds").add(option).add(option);
        assertThatThrownBy(() -> service.capture(scope, input)).isInstanceOfSatisfying(EvidenceFailure.class,
                failure -> assertThat(failure.code).isEqualTo("DUPLICATE_SELECTION"));
        verifyNoInteractions(transactions, repository);
    }

    @Test void capturedReplayPrecedesUnavailableAdmissionAndGraph() {
        var input = capture();
        UUID request = UUID.fromString(input.path("requestId").asText()), evidence = UUID.randomUUID();
        var requestHash = new AtomicReference<String>();
        doAnswer(call -> { requestHash.set(call.getArgument(2)); return null; })
                .when(repository).insertReceived(eq(scope), eq(request), anyString(), anyString());
        when(repository.loadRequest(eq(scope), eq(request), anyBoolean())).thenAnswer(call ->
                new Ledger(requestHash.get(), "CAPTURED", evidence, null, null));
        String bytes = "{\"evidenceId\":\"" + evidence + "\",\"schemaVersion\":1}";
        String digest = hash("CATALOG_EVIDENCE", bytes);
        when(repository.findEvidenceReceipt(scope, evidence)).thenReturn(Optional.of(new StoredReceipt(bytes, digest)));
        var receipt = service.capture(scope, input);
        assertThat(receipt.created()).isFalse();
        assertThat(receipt.data().get("canonicalJson")).isEqualTo(bytes);
        assertThat(receipt.etag()).isEqualTo("\"ce1:" + digest + "\"");
        verify(repository, never()).transactionTime();
        verify(repository, never()).readGraph(any(), any(), any());
        verify(repository, never()).appendAudit(any(), any(), anyString(), any());
    }

    @Test void initialHashConflictIsOutsideRejectionTransition() {
        var input = capture();
        when(repository.loadRequest(eq(scope), any(), eq(false)))
                .thenReturn(new Ledger("different", "RECEIVED", null, null, null));
        assertThatThrownBy(() -> service.capture(scope, input)).isInstanceOfSatisfying(EvidenceFailure.class,
                failure -> assertThat(failure.code).isEqualTo("REQUEST_HASH_CONFLICT"));
        verify(transactions, never()).repeatableRead(any(), any());
        verify(repository, never()).rejectReceived(any(), any(), anyString(), anyInt());
    }

    @Test void claimWithoutIfMatchNeverStartsStorage() {
        var command = object().put("schemaVersion", 1).put("claimRequestId", UUID.randomUUID().toString())
                .put("bindingRequestId", UUID.randomUUID().toString()).put("orderId", UUID.randomUUID().toString())
                .put("sendPartId", UUID.randomUUID().toString()).put("evidenceDigest", "a".repeat(64))
                .put("bindingContentDigest", "b".repeat(64));
        assertThatThrownBy(() -> service.claim(scope, UUID.randomUUID(), command, null))
                .isInstanceOfSatisfying(EvidenceFailure.class, failure -> assertThat(failure.status).isEqualTo(428));
        verifyNoInteractions(transactions, repository);
    }

    @Test void storedChecksumMismatchIsNotTranslatedIntoNotFoundOrStorageSuccess() {
        UUID evidence = UUID.randomUUID();
        when(repository.findEvidenceReceipt(scope, evidence)).thenReturn(Optional.of(new StoredReceipt("{}", "a".repeat(64))));
        assertThatThrownBy(() -> service.get(scope, evidence)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Stored evidence digest mismatch");
    }

    @Test void claimReplayPrecedesEvidenceLockClockAndCurrentEligibility() {
        UUID evidence = UUID.randomUUID(), request = UUID.randomUUID();
        String etag = "\"ce1:" + "a".repeat(64) + "\"";
        var command = object().put("schemaVersion", 1).put("claimRequestId", request.toString())
                .put("bindingRequestId", UUID.randomUUID().toString()).put("orderId", UUID.randomUUID().toString())
                .put("sendPartId", UUID.randomUUID().toString()).put("evidenceDigest", "a".repeat(64))
                .put("bindingContentDigest", "b".repeat(64));
        var envelope = object().put("method", "POST").put("path", EvidenceSecurity.ROOT + "/" + evidence + "/binding-claims")
                .put("ifMatch", etag);
        envelope.set("scope", object().put("tenantId", scope.tenantId().toString()).put("branchId", scope.branchId().toString()));
        envelope.set("body", command);
        String requestHash = hash("CATALOG_CLAIM_REQUEST", canonical(envelope));
        String bytes = "{\"schemaVersion\":1}", digest = hash("CATALOG_CLAIM", bytes);
        when(repository.findClaim(scope, request)).thenReturn(Optional.of(new ClaimRow(requestHash, new StoredReceipt(bytes, digest))));
        var receipt = service.claim(scope, evidence, command, etag);
        assertThat(receipt.created()).isFalse();
        assertThat(receipt.data().get("canonicalJson")).isEqualTo(bytes);
        assertThat(receipt.etag()).isEqualTo("\"cc1:" + digest + "\"");
        verify(repository, never()).findEvidence(any(), any());
        verify(repository, never()).loadRequest(any(), any(), anyBoolean());
        verify(repository, never()).clockTime();
        verify(repository, never()).insertClaim(any(), any());
        verify(repository, never()).appendAudit(any(), any(), anyString(), any());
        command.put("bindingContentDigest", "c".repeat(64));
        assertThatThrownBy(() -> service.claim(scope, evidence, command, etag))
                .isInstanceOfSatisfying(EvidenceFailure.class, failure -> assertThat(failure.code).isEqualTo("REQUEST_HASH_CONFLICT"));
    }

    @Test void missingEvidenceAndClaimKeepNotFoundClassification() {
        UUID evidence = UUID.randomUUID(), request = UUID.randomUUID();
        when(repository.findEvidenceReceipt(scope, evidence)).thenReturn(Optional.empty());
        when(repository.findClaimReceipt(scope, evidence, request)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(scope, evidence)).isInstanceOfSatisfying(EvidenceFailure.class,
                failure -> assertThat(failure.status).isEqualTo(404));
        assertThatThrownBy(() -> service.getClaim(scope, evidence, request)).isInstanceOfSatisfying(EvidenceFailure.class,
                failure -> assertThat(failure.status).isEqualTo(404));
    }
}
