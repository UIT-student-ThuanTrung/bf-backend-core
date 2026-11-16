package com.bf.inventory.consumption;

import java.util.*;
import org.junit.jupiter.api.Test;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;
import static org.assertj.core.api.Assertions.*;

/** Registered/receipt rows here are fixtures, not evidence of a provisioned live source. */
class ConsumptionReceiveGuardTest {
    static UUID id(long value) { return new UUID(0, value); }
    final Scope scope = new Scope(id(1), id(2));
    final Stream stream = new Stream(scope, "order-source", id(3));
    final Call call = new Call(scope, "order-principal");
    final Registration active = new Registration(stream, "order-principal", SourceState.ACTIVE, "fixture-certification");
    Event event(long seq) { return new Event(stream, seq, id(10), id(11), "a".repeat(64), Mode.KDS, Trigger.DONE, 1, 1); }
    static void failure(ConsumptionFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(ConsumptionFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
    @Test void nextSlotGapAndFenceAreDistinctAndDoNotApplyAnything() {
        assertThat(assess(call, active, event(1), 0, List.of(), false, false)).isEqualTo(Action.ACCEPT_NEXT_SLOT);
        assertThat(assess(call, active, event(3), 0, List.of(), false, false)).isEqualTo(Action.ACCEPT_WAITING_GAP);
        assertThat(assess(call, active, event(1), 0, List.of(), true, false)).isEqualTo(Action.RECEIVE_FENCED);
        assertThat(assess(call, active, event(1), 0, List.of(), true, true)).isEqualTo(Action.QUARANTINE_LATE);
    }
    @Test void scopedDuplicateReturnsOriginalReceiptBeforeMutableActivationOrFenceChecks() {
        var receipt = new Receipt(event(1), RecordedOutcome.APPLIED);
        var retired = new Registration(stream, "order-principal", SourceState.RETIRED, null);
        assertThat(assess(call, retired, event(1), 1, List.of(receipt), true, true)).isEqualTo(Action.RETURN_STORED_RECEIPT);
        failure(SOURCE_SCOPE_FORBIDDEN, () -> assess(new Call(new Scope(id(9), id(2)), "order-principal"), retired,
                event(1), 1, List.of(receipt), false, false));
    }
    @Test void unknownSourcePreparedOrMissingCertificationCannotAcceptNewEffects() {
        failure(SOURCE_UNCERTIFIED, () -> assess(call, new Registration(stream, "order-principal", SourceState.PREPARED, "fixture"), event(1), 0, List.of(), false, false));
        failure(SOURCE_UNCERTIFIED, () -> assess(call, new Registration(stream, "order-principal", SourceState.ACTIVE, null), event(1), 0, List.of(), false, false));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> assess(new Call(scope, "kitchen-principal"), active, event(1), 0, List.of(), false, false));
    }
    @Test void epochAndBranchMustMatchVerifiedRegistration() {
        var stale = new Event(new Stream(scope, "order-source", id(4)), 1, id(10), id(11), "a".repeat(64), Mode.KDS, Trigger.DONE, 1, 1);
        failure(STALE_SOURCE_EPOCH, () -> assess(call, active, stale, 0, List.of(), false, false));
        failure(SOURCE_SCOPE_FORBIDDEN, () -> assess(new Call(new Scope(id(1), id(9)), "order-principal"), active, event(1), 0, List.of(), false, false));
    }
    @Test void eventPartAndSlotConflictsNeverOverwriteOriginalIdentity() {
        var a = event(1);
        var differentHash = new Event(stream, 1, id(10), id(11), "b".repeat(64), Mode.KDS, Trigger.DONE, 1, 1);
        failure(EVENT_PAYLOAD_CONFLICT, () -> assess(call, active, differentHash, 0, List.of(new Receipt(a, RecordedOutcome.RECEIVED)), false, false));
        var differentEvent = new Event(stream, 2, id(12), id(11), "a".repeat(64), Mode.KDS, Trigger.DONE, 1, 1);
        failure(EFFECT_SLOT_CONFLICT, () -> assess(call, active, differentEvent, 0, List.of(new Receipt(a, RecordedOutcome.RECEIVED)), false, false));
        var sameSlot = new Event(stream, 1, id(12), id(13), "a".repeat(64), Mode.KDS, Trigger.DONE, 1, 1);
        failure(STREAM_SLOT_CONFLICT, () -> assess(call, active, sameSlot, 0, List.of(new Receipt(a, RecordedOutcome.RECEIVED)), false, false));
    }
    @Test void noKdsNeverFakesDoneAndKdsShapeIsValidated() {
        var noKds = new Event(stream, 1, id(10), id(11), "a".repeat(64), Mode.NO_KDS, Trigger.SENT_WITHOUT_KDS, 2, null);
        assertThat(assess(call, active, noKds, 0, List.of(), false, false)).isEqualTo(Action.ACCEPT_NEXT_SLOT);
        failure(INVALID_EVENT, () -> new Event(stream, 1, id(10), id(11), "a".repeat(64), Mode.NO_KDS, Trigger.DONE, 2, 2));
        failure(INVALID_EVENT, () -> new Event(stream, 1, id(10), id(11), "a".repeat(64), Mode.KDS, Trigger.DONE, 2, 1));
    }
    @Test void committedPrefixWithoutStoredReceiptAndOverflowFailClosed() {
        failure(STREAM_SLOT_CONFLICT, () -> assess(call, active, event(1), 1, List.of(), false, false));
        failure(REVISION_EXHAUSTED, () -> assess(call, active, event(1), Long.MAX_VALUE, List.of(), false, false));
        failure(INVALID_EVENT, () -> new Event(stream, 0, id(10), id(11), "a".repeat(64), Mode.KDS, Trigger.DONE, 1, 1));
    }
    @Test void rejectsInconsistentLookupResultsRatherThanChoosingArbitraryOutcome() {
        failure(INVALID_EVENT, () -> assess(call, active, event(1), 0,
                List.of(new Receipt(event(1), RecordedOutcome.APPLIED), new Receipt(event(1), RecordedOutcome.RECEIVED)), false, false));
    }
}
