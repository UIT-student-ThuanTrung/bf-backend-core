package com.bf.inventory.consumption;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static com.bf.inventory.consumption.ConsumptionSourceLifecycle.*;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;
import static org.assertj.core.api.Assertions.*;

/** Planning fixtures only. No registry/provisioning operation is performed. */
class ConsumptionSourceLifecycleTest {
    static UUID id(long n) { return new UUID(0, n); }
    final Stream stream = new Stream(new Scope(id(1), id(2)), "order-source", id(3));
    View view(SourceState state, long prefix, Long finalSeq) {
        return new View(new Registration(stream, "order-principal", state, "fixture-cert"), 7, prefix, prefix, finalSeq);
    }
    ConsumptionCheckpointPlanner.Barrier receipt(long high) {
        return new ConsumptionCheckpointPlanner.Barrier(id(4), id(5), stream, 7, high, "a".repeat(64));
    }
    static void failure(ConsumptionFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(ConsumptionFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
    @Test void drainSealsOriginalEpochAtCommittedBarrierWithoutChangingPrefix() {
        var before = view(SourceState.ACTIVE, 2, null);
        var intent = drain(before, receipt(5), "fixture-producer-fence");
        assertThat(intent.stream()).isEqualTo(stream);
        assertThat(intent.sealedFinalSequence()).isEqualTo(5);
        assertThat(intent.expectedRegistryRevision()).isEqualTo(7);
        assertThat(intent.nextRegistryRevision()).isEqualTo(8);
        assertThat(intent.nextState()).isEqualTo(SourceState.DRAINING);
        assertThat(before.appliedThrough()).isEqualTo(2); // no mutation or fake drain.
    }
    @Test void retireRequiresFullPrefixTerminalSealAndResolvedCases() {
        failure(CHECKPOINT_PENDING, () -> retire(view(SourceState.DRAINING, 2, 5L), 0, "fixture-reconciled"));
        failure(CHECKPOINT_PENDING, () -> retire(view(SourceState.FENCED, 5, null), 0, "fixture-reconciled"));
        failure(CHECKPOINT_PENDING, () -> retire(view(SourceState.FENCED, 5, 5L), 1, "fixture-reconciled"));
        assertThat(retire(view(SourceState.FENCED, 5, 5L), 0, "fixture-reconciled").nextState()).isEqualTo(SourceState.RETIRED);
    }
    @Test void rollbackFencePreservesEpochAndKnownTerminalSequence() {
        var intent = fence(view(SourceState.DRAINING, 2, 5L), "fixture-rollback-fence");
        assertThat(intent.stream()).isEqualTo(stream);
        assertThat(intent.sealedFinalSequence()).isEqualTo(5);
        assertThat(intent.nextState()).isEqualTo(SourceState.FENCED);
    }
    @Test void invalidTransitionsCannotActivateOrReviveRetiredSource() {
        failure(INVALID_SOURCE_TRANSITION, () -> drain(view(SourceState.PREPARED, 0, null), receipt(0), "fixture"));
        failure(INVALID_SOURCE_TRANSITION, () -> fence(view(SourceState.RETIRED, 5, 5L), "fixture"));
        failure(INVALID_SOURCE_TRANSITION, () -> retire(view(SourceState.ACTIVE, 5, 5L), 0, "fixture"));
    }
    @Test void badSourceOrLowBarrierCannotSealOrRetire() {
        failure(SOURCE_PROTOCOL_VIOLATION, () -> drain(view(SourceState.ACTIVE, 2, 4L), receipt(5), "fixture"));
        failure(SOURCE_PROTOCOL_VIOLATION, () -> drain(view(SourceState.ACTIVE, 6, null), receipt(5), "fixture"));
        failure(SOURCE_PROTOCOL_VIOLATION, () -> retire(view(SourceState.DRAINING, 6, 5L), 0, "fixture"));
        var stale = new ConsumptionCheckpointPlanner.Barrier(id(4), id(5), new Stream(stream.scope(), "order-source", id(99)), 7, 5, "a".repeat(64));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> drain(view(SourceState.ACTIVE, 2, null), stale, "fixture"));
    }
    @Test void registryRevisionCannotWrapDuringTransition() {
        var exhausted = new View(new Registration(stream, "order-principal", SourceState.ACTIVE, "fixture"), Long.MAX_VALUE, 0, 0, null);
        failure(REVISION_EXHAUSTED, () -> fence(exhausted, "fixture"));
    }
}
