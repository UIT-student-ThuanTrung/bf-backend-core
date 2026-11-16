package com.bf.inventory.consumption;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;

/** Pure decisions over caller-supplied trusted DB/auth snapshots; not an inbox, registry or credential verifier. */
public final class ConsumptionReceiveGuard {
    private ConsumptionReceiveGuard() {}
    public record Scope(UUID tenantId, UUID branchId) {
        public Scope { required(tenantId); required(branchId); }
    }
    public record Stream(Scope scope, String sourceId, UUID epoch) {
        public Stream { required(scope); text(sourceId); required(epoch); }
    }
    public enum Mode { KDS, NO_KDS }
    public enum Trigger { DONE, SENT_WITHOUT_KDS }
    public enum SourceState { PREPARED, ACTIVE, DRAINING, FENCED, RETIRED }
    public enum RecordedOutcome { RECEIVED, APPLIED, QUARANTINED }
    public enum Action { RETURN_STORED_RECEIPT, ACCEPT_NEXT_SLOT, ACCEPT_WAITING_GAP, RECEIVE_FENCED, QUARANTINE_LATE }
    public record Event(Stream stream, long sequence, UUID eventId, UUID consumptionPartId, String payloadHash,
                        Mode mode, Trigger trigger, int quantityDelta, Integer cumulativeDone) {
        public Event {
            required(stream); required(eventId); required(consumptionPartId); hash(payloadHash);
            required(mode); required(trigger);
            if (sequence < 1 || quantityDelta < 1) fail(INVALID_EVENT);
            if (mode == Mode.KDS && (trigger != Trigger.DONE || cumulativeDone == null || cumulativeDone < quantityDelta)
                    || mode == Mode.NO_KDS && (trigger != Trigger.SENT_WITHOUT_KDS || cumulativeDone != null)) fail(INVALID_EVENT);
        }
    }
    /** Immutable identity of an existing row found by event/part/slot. This class never creates APPLIED. */
    public record Receipt(Event original, RecordedOutcome outcome) {
        public Receipt { required(original); required(outcome); }
    }
    public record Registration(Stream stream, String principalId, SourceState state, String certificationRef) {
        public Registration { required(stream); text(principalId); required(state); }
    }
    public record Call(Scope scope, String principalId) {
        public Call { required(scope); text(principalId); }
    }

    /** Caller must read these snapshots under the eventual branch/stream transaction locks. */
    public static Action assess(Call call, Registration registry, Event event, long appliedThrough,
                                List<Receipt> identityMatches, boolean receiveFenced, boolean lateOrCorrection) {
        required(call); required(registry); required(event); required(identityMatches);
        if (identityMatches.size() > 3) fail(INVALID_EVENT);
        if (!call.scope().equals(event.stream().scope()) || !registry.stream().scope().equals(call.scope())
                || !registry.principalId().equals(call.principalId())
                || !registry.stream().sourceId().equals(event.stream().sourceId())) fail(SOURCE_SCOPE_FORBIDDEN);
        if (!registry.stream().equals(event.stream())) fail(STALE_SOURCE_EPOCH);
        for (var receipt : identityMatches) {
            required(receipt); Event old = receipt.original();
            if (!old.stream().scope().equals(call.scope())) fail(SOURCE_SCOPE_FORBIDDEN);
            if (old.eventId().equals(event.eventId()) && !old.equals(event)) fail(EVENT_PAYLOAD_CONFLICT);
            if (old.consumptionPartId().equals(event.consumptionPartId()) && !old.equals(event)) fail(EFFECT_SLOT_CONFLICT);
            if (old.stream().equals(event.stream()) && old.sequence() == event.sequence() && !old.equals(event)) fail(STREAM_SLOT_CONFLICT);
            if (!old.equals(event)) fail(INVALID_EVENT); // caller must not pass unrelated/mismatched lookup rows.
        }
        if (!identityMatches.isEmpty()) {
            if (identityMatches.stream().map(Receipt::outcome).distinct().count() != 1) fail(INVALID_EVENT);
            return Action.RETURN_STORED_RECEIPT; // after trusted scope/epoch checks, before mutable activation/fence checks.
        }
        if (registry.state() != SourceState.ACTIVE || registry.certificationRef() == null || registry.certificationRef().isBlank())
            fail(SOURCE_UNCERTIFIED);
        if (appliedThrough < 0) fail(INVALID_EVENT);
        if (appliedThrough == Long.MAX_VALUE) fail(REVISION_EXHAUSTED);
        if (event.sequence() <= appliedThrough) fail(STREAM_SLOT_CONFLICT); // missing receipt in an applied prefix is not a new effect.
        if (lateOrCorrection) return Action.QUARANTINE_LATE;
        if (receiveFenced) return Action.RECEIVE_FENCED;
        return event.sequence() == appliedThrough + 1 ? Action.ACCEPT_NEXT_SLOT : Action.ACCEPT_WAITING_GAP;
    }

    static void hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) fail(INVALID_EVENT);
    }
    static void text(String value) {
        if (value == null || value.isBlank()) fail(INVALID_EVENT);
        if (value.length() > 1024 || value.getBytes(StandardCharsets.UTF_8).length > 1024) fail(EXACT_RESOURCE_LIMIT);
    }
    static <T> T required(T value) { if (value == null) fail(INVALID_EVENT); return value; }
    static void fail(ConsumptionFailure.Code code) { throw new ConsumptionFailure(code); }
}
