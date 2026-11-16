package com.bf.inventory.consumption;

import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;

/** Registry change intents only. No activation/provisioning method or mutable registry exists here. */
public final class ConsumptionSourceLifecycle {
    private ConsumptionSourceLifecycle() {}
    public record View(Registration registration, long registryRevision, long appliedThrough, long maxAppliedSlot,
                       Long sealedFinalSequence) {
        public View {
            required(registration);
            if (registryRevision < 0 || appliedThrough < 0 || maxAppliedSlot < appliedThrough
                    || sealedFinalSequence != null && sealedFinalSequence < 0) fail(SOURCE_PROTOCOL_VIOLATION);
        }
    }
    public record TransitionIntent(Stream stream, SourceState expectedState, SourceState nextState,
                                    long expectedRegistryRevision, long nextRegistryRevision,
                                    Long sealedFinalSequence, String auditEvidenceRef) {}

    public static TransitionIntent drain(View view, ConsumptionCheckpointPlanner.Barrier stopReceipt,
                                          String producerFenceEvidence) {
        required(view); required(stopReceipt); text(producerFenceEvidence);
        if (view.registration().state() != SourceState.ACTIVE) fail(INVALID_SOURCE_TRANSITION);
        if (view.sealedFinalSequence() != null) fail(SOURCE_PROTOCOL_VIOLATION);
        if (!view.registration().stream().equals(stopReceipt.stream())) fail(SOURCE_SCOPE_FORBIDDEN);
        if (view.registryRevision() != stopReceipt.registryRevision()) fail(CHECKPOINT_INVALIDATED);
        if (view.appliedThrough() != view.maxAppliedSlot() || stopReceipt.highSequence() < view.maxAppliedSlot()) fail(SOURCE_PROTOCOL_VIOLATION);
        return transition(view, SourceState.DRAINING, stopReceipt.highSequence(), producerFenceEvidence);
    }

    public static TransitionIntent fence(View view, String producerFenceEvidence) {
        required(view); text(producerFenceEvidence);
        if (view.registration().state() != SourceState.ACTIVE && view.registration().state() != SourceState.DRAINING)
            fail(INVALID_SOURCE_TRANSITION);
        return transition(view, SourceState.FENCED, view.sealedFinalSequence(), producerFenceEvidence);
    }

    public static TransitionIntent retire(View view, long unresolvedCases, String reconciliationEvidence) {
        required(view); text(reconciliationEvidence);
        if (view.registration().state() != SourceState.DRAINING && view.registration().state() != SourceState.FENCED)
            fail(INVALID_SOURCE_TRANSITION);
        if (unresolvedCases < 0) fail(INVALID_EVENT);
        if (view.sealedFinalSequence() == null || unresolvedCases != 0) fail(CHECKPOINT_PENDING);
        if (view.appliedThrough() != view.maxAppliedSlot() || view.maxAppliedSlot() > view.sealedFinalSequence()) fail(SOURCE_PROTOCOL_VIOLATION);
        if (view.appliedThrough() < view.sealedFinalSequence()) fail(CHECKPOINT_PENDING);
        return transition(view, SourceState.RETIRED, view.sealedFinalSequence(), reconciliationEvidence);
    }

    private static TransitionIntent transition(View view, SourceState next, Long finalSeq, String evidence) {
        if (view.registryRevision() == Long.MAX_VALUE) fail(REVISION_EXHAUSTED);
        return new TransitionIntent(view.registration().stream(), view.registration().state(), next,
                view.registryRevision(), view.registryRevision() + 1, finalSeq, evidence);
    }
}
