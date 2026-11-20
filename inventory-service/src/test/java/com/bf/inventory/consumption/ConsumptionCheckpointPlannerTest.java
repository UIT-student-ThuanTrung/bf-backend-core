package com.bf.inventory.consumption;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionCheckpointPlanner.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;
import static org.assertj.core.api.Assertions.*;

/** Component fixtures, not live registry, source barriers, DB lease CAS or stocktake READY evidence. */
class ConsumptionCheckpointPlannerTest {
    static UUID id(long value) { return new UUID(0, value); }
    final Scope scope = new Scope(id(1), id(2));
    final Stream stream = new Stream(scope, "order-source", id(3));
    final UUID request = id(4);
    final Instant now = Instant.parse("2026-11-16T00:00:00Z");
    final Fence fence = new Fence(request, scope, id(5), 1, now.plusSeconds(30));
    Registry registry() { return new Registry(scope, 7, Set.of(stream)); }
    Barrier receipt(long high) { return new Barrier(request, id(6), stream, 7, high, "a".repeat(64)); }
    Cut cut(long high) { return freeze(request, registry(), fence, List.of(receipt(high)), Map.of(stream, new Progress(0, 0)), 11, now); }
    static void failure(ConsumptionFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(ConsumptionFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test void frozenCutProducesOnlySnapshotIntentAtCompletePrefix() {
        var cut = cut(3);
        var intent = planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(3, 3)), 20, 25, 11, now);
        assertThat(intent.cuts()).containsEntry(stream, 3L);
        assertThat(intent.barrierReceiptIds()).containsEntry(stream, id(6));
        assertThat(intent.localRevision()).isEqualTo(20);
        assertThat(intent.effectRevision()).isEqualTo(25); // not forced equal to movement revision.
        assertThat(intent.fenceToken()).isEqualTo(fence.token());
        assertThatThrownBy(() -> intent.cuts().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void gapAndApplyBeyondFenceNeverProduceSnapshotIntent() {
        var cut = cut(3);
        failure(CHECKPOINT_PENDING, () -> planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(1, 1)), 0, 0, 11, now));
        failure(SOURCE_PROTOCOL_VIOLATION, () -> planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(1, 3)), 0, 0, 11, now));
        failure(SOURCE_PROTOCOL_VIOLATION, () -> planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(4, 4)), 0, 0, 11, now));
    }
    @Test void lowBarrierIsProtocolViolationRatherThanRebarrierLoop() {
        failure(SOURCE_PROTOCOL_VIOLATION, () -> freeze(request, registry(), fence, List.of(receipt(2)), Map.of(stream, new Progress(3, 3)), 11, now));
    }
    @Test void sourceRosterChangeOrLateInvalidationRequiresNewPrepare() {
        var cut = cut(1);
        failure(CHECKPOINT_INVALIDATED, () -> planSnapshot(cut, new Registry(scope, 8, Set.of(stream)), fence,
                Map.of(stream, new Progress(1, 1)), 0, 0, 11, now));
        failure(CHECKPOINT_INVALIDATED, () -> planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(1, 1)), 0, 0, 12, now));
    }
    @Test void receiptScopeEpochRequestAndUniquenessAreChecked() {
        var stale = new Stream(scope, "order-source", id(99));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> freeze(request, registry(), fence,
                List.of(new Barrier(request, id(6), stale, 7, 1, "a".repeat(64))), Map.of(stream, new Progress(0, 0)), 11, now));
        failure(CHECKPOINT_REQUEST_CONFLICT, () -> freeze(request, registry(), fence,
                List.of(new Barrier(id(77), id(6), stream, 7, 1, "a".repeat(64))), Map.of(stream, new Progress(0, 0)), 11, now));
        failure(CHECKPOINT_REQUEST_CONFLICT, () -> freeze(request, registry(), fence, List.of(receipt(1), receipt(1)), Map.of(stream, new Progress(0, 0)), 11, now));
        failure(CHECKPOINT_PENDING, () -> freeze(request, registry(), fence, List.of(), Map.of(stream, new Progress(0, 0)), 11, now));
    }
    @Test void emptyRegistryIsNotImplicitInventoryOnlyCertification() {
        failure(SOURCE_UNCERTIFIED, () -> freeze(request, new Registry(scope, 7, Set.of()), fence, List.of(), Map.of(), 11, now));
        failure(STALE_SOURCE_EPOCH, () -> new Registry(scope, 7, Set.of(stream, new Stream(scope, "order-source", id(99)))));
    }
    @Test void sourceReceiptsAndMapsAreDefensivelyCopied() {
        var receipts = new ArrayList<>(List.of(receipt(3))); var progress = new HashMap<>(Map.of(stream, new Progress(0, 0)));
        var frozen = freeze(request, registry(), fence, receipts, progress, 11, now);
        receipts.clear(); progress.clear();
        var later = receipt(999);
        assertThat(later.highSequence()).isEqualTo(999);
        assertThat(frozen.barriers().get(stream).highSequence()).isEqualTo(3);
        assertThatThrownBy(() -> frozen.barriers().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void watchdogNeverReleasesAnotherGenerationOrAnExtendedLease() {
        var cut = cut(1); var expired = now.plusSeconds(30);
        assertThat(watchdog(cut, fence, expired)).isEqualTo(WatchdogAction.INVALIDATE_AND_RELEASE_OWN_FENCE);
        var renewed = new Fence(request, scope, fence.token(), 1, now.plusSeconds(60));
        assertThat(watchdog(cut, renewed, expired)).isEqualTo(WatchdogAction.WAIT);
        var otherOwner = new Fence(id(99), scope, id(98), 2, now.plusSeconds(5));
        assertThat(watchdog(cut, otherOwner, expired)).isEqualTo(WatchdogAction.IGNORE_STALE_OWNER);
        for (var changed : List.of(new Fence(request, scope, fence.token(), 2, now),
                new Fence(request, scope, id(99), 1, now), new Fence(id(99), scope, fence.token(), 1, now))) {
            assertThat(watchdog(cut, changed, expired)).isEqualTo(WatchdogAction.IGNORE_STALE_OWNER);
        }
        failure(CHECKPOINT_FENCE_MISMATCH, () -> planSnapshot(cut, registry(), otherOwner, Map.of(stream, new Progress(1, 1)), 0, 0, 11, now));
    }
    @Test void snapshotAtLeaseBoundaryFailsButCurrentRenewalCanProceed() {
        var cut = cut(1);
        failure(CHECKPOINT_FENCE_EXPIRED, () -> planSnapshot(cut, registry(), fence, Map.of(stream, new Progress(1, 1)), 0, 0, 11, now.plusSeconds(30)));
        var renewed = new Fence(request, scope, fence.token(), 1, now.plusSeconds(60));
        assertThat(planSnapshot(cut, registry(), renewed, Map.of(stream, new Progress(1, 1)), 0, 1, 11, now.plusSeconds(31)).effectRevision()).isEqualTo(1);
    }
    @Test void missingUnknownAndCrossBranchSourcesAreNotSilentlySkipped() {
        failure(CHECKPOINT_PENDING, () -> freeze(request, registry(), fence, List.of(receipt(1)), Map.of(), 11, now));
        var unknown = new Stream(scope, "unknown-source", id(66));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> freeze(request, registry(), fence, List.of(receipt(1)), Map.of(unknown, new Progress(0, 0)), 11, now));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> new Registry(scope, 7, Set.of(new Stream(new Scope(id(1), id(9)), "order-source", id(3)))));
    }
    @Test void multiSourceCutRequiresEveryRegisteredPrefixAndReceipt() {
        var second = new Stream(scope, "fixture-second-source", id(8));
        var registry = new Registry(scope, 7, Set.of(stream, second));
        var cut = freeze(request, registry, fence, List.of(receipt(3), new Barrier(request, id(9), second, 7, 2, "b".repeat(64))),
                Map.of(stream, new Progress(0, 0), second, new Progress(0, 0)), 11, now);
        failure(CHECKPOINT_PENDING, () -> planSnapshot(cut, registry, fence,
                Map.of(stream, new Progress(3, 3), second, new Progress(1, 1)), 4, 5, 11, now));
        assertThat(planSnapshot(cut, registry, fence, Map.of(stream, new Progress(3, 3), second, new Progress(2, 2)), 4, 5, 11, now).cuts()).hasSize(2);
    }
    @Test void lateDispositionsDoNotCreateQuantityCompensationOrChangeEventIdentity() {
        var before = lateCase(scope, id(71), id(72), false); var after = lateCase(scope, id(71), id(72), true);
        assertThat(before.action()).isEqualTo(LateAction.INVALIDATE_REVIEW);
        assertThat(after.action()).isEqualTo(LateAction.OPEN_CASE_AND_BLOCK_NEXT_STOCKTAKE);
        assertThat(after.eventId()).isEqualTo(before.eventId());
    }
    @Test void directCutConstructionCannotBypassReceiptIdentityAndScopeChecks() {
        failure(CHECKPOINT_REQUEST_CONFLICT, () -> new Cut(request, registry(), fence,
                Map.of(stream, new Barrier(id(77), id(6), stream, 7, 1, "a".repeat(64))), 11));
        var foreignFence = new Fence(request, new Scope(id(1), id(99)), id(5), 1, now.plusSeconds(30));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> new Cut(request, registry(), foreignFence, Map.of(stream, receipt(1)), 11));
    }
}
