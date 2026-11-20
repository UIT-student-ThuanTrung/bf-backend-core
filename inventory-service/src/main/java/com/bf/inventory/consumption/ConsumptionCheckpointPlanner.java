package com.bf.inventory.consumption;

import java.time.Instant;
import java.util.*;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;

/** Detached A4 cut/fence decisions. Intents are not committed receipts, physical reconciliation or READY. */
public final class ConsumptionCheckpointPlanner {
    private ConsumptionCheckpointPlanner() {}

    public record Registry(Scope scope, long revision, Set<Stream> activeStreams) {
        public Registry {
            required(scope); required(activeStreams);
            if (revision < 0) fail(INVALID_EVENT);
            if (activeStreams.size() > 4096) fail(EXACT_RESOURCE_LIMIT);
            var sources = new HashSet<String>();
            for (var stream : activeStreams) {
                required(stream);
                if (!stream.scope().equals(scope)) fail(SOURCE_SCOPE_FORBIDDEN);
                if (!sources.add(stream.sourceId())) fail(STALE_SOURCE_EPOCH);
            }
            activeStreams = Set.copyOf(activeStreams);
        }
    }
    /** The future adapter must authenticate these immutable source receipts; a digest string alone is not proof. */
    public record Barrier(UUID requestId, UUID receiptId, Stream stream, long registryRevision,
                          long highSequence, String receiptDigest) {
        public Barrier {
            required(requestId); required(receiptId); required(stream); hash(receiptDigest);
            if (registryRevision < 0 || highSequence < 0) fail(SOURCE_PROTOCOL_VIOLATION);
        }
    }
    public record Fence(UUID requestId, Scope scope, UUID token, long generation, Instant leaseUntil) {
        public Fence {
            required(requestId); required(scope); required(token); required(leaseUntil);
            if (generation < 1) fail(INVALID_EVENT);
        }
    }
    public record Progress(long appliedThrough, long maxAppliedSlot) {
        public Progress {
            if (appliedThrough < 0 || maxAppliedSlot < appliedThrough) fail(SOURCE_PROTOCOL_VIOLATION);
        }
    }
    public record Cut(UUID requestId, Registry registry, Fence originalFence,
                      Map<Stream, Barrier> barriers, long invalidationRevision) {
        public Cut {
            required(requestId); required(registry); required(originalFence); required(barriers);
            if (invalidationRevision < 0) fail(INVALID_EVENT);
            if (registry.activeStreams().isEmpty()) fail(SOURCE_UNCERTIFIED);
            if (!originalFence.scope().equals(registry.scope())) fail(SOURCE_SCOPE_FORBIDDEN);
            if (!requestId.equals(originalFence.requestId())) fail(CHECKPOINT_REQUEST_CONFLICT);
            if (!barriers.keySet().equals(registry.activeStreams())) fail(CHECKPOINT_REQUEST_CONFLICT);
            var ids = new HashSet<UUID>();
            barriers.forEach((stream, barrier) -> {
                required(barrier);
                if (!stream.equals(barrier.stream()) || !requestId.equals(barrier.requestId())
                        || barrier.registryRevision() != registry.revision() || !ids.add(barrier.receiptId()))
                    fail(CHECKPOINT_REQUEST_CONFLICT);
            });
            barriers = Map.copyOf(barriers);
        }
    }
    /** Only a plan to capture quantity/residual/policy under the eventual SQL gate, not a stocktake receipt. */
    public record SnapshotIntent(UUID requestId, Scope scope, long registryRevision, Map<Stream, Long> cuts,
                                 Map<Stream, UUID> barrierReceiptIds, long localRevision, long effectRevision,
                                 long invalidationRevision, UUID fenceToken, long fenceGeneration) {
        public SnapshotIntent { cuts = Map.copyOf(cuts); barrierReceiptIds = Map.copyOf(barrierReceiptIds); }
    }
    public enum WatchdogAction { WAIT, IGNORE_STALE_OWNER, INVALIDATE_AND_RELEASE_OWN_FENCE }
    public enum LateAction { INVALIDATE_REVIEW, OPEN_CASE_AND_BLOCK_NEXT_STOCKTAKE }
    public record LateCaseIntent(Scope scope, UUID stocktakeId, UUID eventId, LateAction action) {}

    public static Cut freeze(UUID requestId, Registry registry, Fence fence, List<Barrier> receipts,
                             Map<Stream, Progress> atFence, long invalidationRevision, Instant now) {
        required(requestId); required(registry); required(fence); required(receipts); required(atFence); required(now);
        if (registry.activeStreams().isEmpty()) fail(SOURCE_UNCERTIFIED); // Inventory-only certification is a different workflow.
        if (!fence.scope().equals(registry.scope())) fail(SOURCE_SCOPE_FORBIDDEN);
        if (!fence.requestId().equals(requestId)) fail(CHECKPOINT_REQUEST_CONFLICT);
        alive(fence, now);
        if (invalidationRevision < 0) fail(INVALID_EVENT);
        if (receipts.size() > 4096 || atFence.size() > 4096) fail(EXACT_RESOURCE_LIMIT);
        checkStreams(registry, atFence.keySet());
        var byStream = new HashMap<Stream, Barrier>(); var receiptIds = new HashSet<UUID>();
        for (var receipt : receipts) {
            required(receipt);
            if (!receipt.requestId().equals(requestId)) fail(CHECKPOINT_REQUEST_CONFLICT);
            if (!registry.activeStreams().contains(receipt.stream())) fail(SOURCE_SCOPE_FORBIDDEN);
            if (receipt.registryRevision() != registry.revision()) fail(CHECKPOINT_INVALIDATED);
            if (byStream.putIfAbsent(receipt.stream(), receipt) != null || !receiptIds.add(receipt.receiptId()))
                fail(CHECKPOINT_REQUEST_CONFLICT);
        }
        if (!byStream.keySet().equals(registry.activeStreams())) fail(CHECKPOINT_PENDING);
        for (var stream : registry.activeStreams()) {
            var progress = required(atFence.get(stream));
            if (progress.appliedThrough() != progress.maxAppliedSlot()) fail(SOURCE_PROTOCOL_VIOLATION);
            if (byStream.get(stream).highSequence() < progress.maxAppliedSlot()) fail(SOURCE_PROTOCOL_VIOLATION);
        }
        return new Cut(requestId, registry, fence, byStream, invalidationRevision);
    }

    public static SnapshotIntent planSnapshot(Cut cut, Registry currentRegistry, Fence currentFence,
                                              Map<Stream, Progress> progress, long localRevision,
                                              long effectRevision, long invalidationRevision, Instant now) {
        required(cut); required(currentRegistry); required(currentFence); required(progress); required(now);
        if (!cut.registry().scope().equals(currentRegistry.scope()) || !currentFence.scope().equals(currentRegistry.scope()))
            fail(SOURCE_SCOPE_FORBIDDEN);
        if (!sameOwner(cut.originalFence(), currentFence)) fail(CHECKPOINT_FENCE_MISMATCH);
        alive(currentFence, now); // trust only the current generation's lease; a renewal may extend its expiry.
        if (!cut.registry().equals(currentRegistry) || cut.invalidationRevision() != invalidationRevision) fail(CHECKPOINT_INVALIDATED);
        if (localRevision < 0 || effectRevision < 0 || invalidationRevision < 0) fail(INVALID_EVENT);
        if (progress.size() > 4096) fail(EXACT_RESOURCE_LIMIT);
        checkStreams(currentRegistry, progress.keySet());
        var cuts = new HashMap<Stream, Long>(); var ids = new HashMap<Stream, UUID>();
        for (var stream : currentRegistry.activeStreams()) {
            var state = required(progress.get(stream)); var barrier = cut.barriers().get(stream);
            if (barrier == null) fail(CHECKPOINT_REQUEST_CONFLICT);
            long high = barrier.highSequence();
            if (state.maxAppliedSlot() != state.appliedThrough() || state.maxAppliedSlot() > high) fail(SOURCE_PROTOCOL_VIOLATION);
            if (state.appliedThrough() < high) fail(CHECKPOINT_PENDING);
            cuts.put(stream, high); ids.put(stream, barrier.receiptId());
        }
        return new SnapshotIntent(cut.requestId(), currentRegistry.scope(), currentRegistry.revision(), cuts, ids,
                localRevision, effectRevision, invalidationRevision, currentFence.token(), currentFence.generation());
    }

    /** The eventual DB action still needs CAS on owner/token/generation/expiry at mutation time. */
    public static WatchdogAction watchdog(Cut cut, Fence currentFence, Instant now) {
        required(cut); required(currentFence); required(now);
        if (!cut.registry().scope().equals(currentFence.scope())) fail(SOURCE_SCOPE_FORBIDDEN);
        if (!sameOwner(cut.originalFence(), currentFence)) return WatchdogAction.IGNORE_STALE_OWNER;
        return currentFence.leaseUntil().isAfter(now) ? WatchdogAction.WAIT : WatchdogAction.INVALIDATE_AND_RELEASE_OWN_FENCE;
    }

    /** Caller detects late causality from trusted source/cut evidence; this method never changes quantities or timestamps. */
    public static LateCaseIntent lateCase(Scope scope, UUID stocktakeId, UUID eventId, boolean alreadyApproved) {
        required(scope); required(stocktakeId); required(eventId);
        return new LateCaseIntent(scope, stocktakeId, eventId,
                alreadyApproved ? LateAction.OPEN_CASE_AND_BLOCK_NEXT_STOCKTAKE : LateAction.INVALIDATE_REVIEW);
    }

    private static void checkStreams(Registry registry, Set<Stream> streams) {
        streams.forEach(ConsumptionReceiveGuard::required);
        if (!registry.activeStreams().containsAll(streams)) fail(SOURCE_SCOPE_FORBIDDEN);
        if (!streams.equals(registry.activeStreams())) fail(CHECKPOINT_PENDING);
    }
    private static boolean sameOwner(Fence expected, Fence actual) {
        return expected.scope().equals(actual.scope()) && expected.requestId().equals(actual.requestId())
                && expected.token().equals(actual.token()) && expected.generation() == actual.generation();
    }
    private static void alive(Fence fence, Instant now) { if (!fence.leaseUntil().isAfter(now)) fail(CHECKPOINT_FENCE_EXPIRED); }
}
