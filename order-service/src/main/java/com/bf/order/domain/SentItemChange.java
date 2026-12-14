package com.bf.order.domain;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Assess only authenticated Kitchen/Inventory facts, never a POS assertion of progress. */
public final class SentItemChange {
    private SentItemChange() {}

    public enum Reason {
        CUSTOMER_CHANGED_MIND,
        INPUT_ERROR,
        OUT_OF_STOCK,
        PREPARATION_ERROR,
        OTHER
    }

    public enum Operation {
        CANCEL,
        NOTE,
        REPLACE
    }

    public enum State {
        QUEUED,
        IN_PROGRESS,
        DONE,
        SENT_WITHOUT_KDS,
        SERVED,
        CANCELLED
    }

    public record Fact(UUID partId, State state) {}

    /** Quantity in the inventory base unit. An explicit empty list means nothing was used. */
    public record Usage(UUID ingredientId, BigDecimal quantity) {}

    public record Actual(UUID partId, List<Usage> used) {
        public Actual {
            if (partId == null || used == null) {
                throw new OrderFailure(400, "ACTUAL_USAGE_REQUIRED");
            }
            var seen = new HashSet<UUID>();
            for (var row : used) {
                if (row == null
                        || row.ingredientId() == null
                        || !seen.add(row.ingredientId())
                        || row.quantity() == null
                        || row.quantity().signum() <= 0
                        || row.quantity().stripTrailingZeros().scale() > 3
                        || row.quantity().compareTo(new BigDecimal("1000000000")) >= 0) {
                    throw new OrderFailure(400, "INVALID_ACTUAL_USAGE");
                }
            }
            used = List.copyOf(used);
        }
    }

    public record Decision(
            boolean independentPin,
            Operation operation,
            Set<UUID> referenceOnly,
            List<Actual> actuals) {}

    public static Decision assess(
            Set<UUID> committedParts,
            List<Fact> verified,
            Operation requested,
            Reason reason,
            List<Actual> actual) {
        if (requested == null || reason == null || actual == null) {
            throw new OrderFailure(400, "ITEM_CHANGE_INPUT_REQUIRED");
        }
        if (committedParts == null || committedParts.isEmpty() || verified == null) {
            throw OrderFailure.conflict("PREPARATION_UNVERIFIED");
        }
        var missing = new HashSet<>(committedParts);
        var started = new HashSet<UUID>();
        var references = new HashSet<UUID>();
        for (var part : verified) {
            if (part == null || part.state() == null || part.partId() == null
                    || !missing.remove(part.partId())) {
                throw OrderFailure.conflict("PREPARATION_UNVERIFIED");
            }
            switch (part.state()) {
                case QUEUED -> {
                    // No ingredients consumed.
                }
                case IN_PROGRESS -> started.add(part.partId());
                case DONE, SENT_WITHOUT_KDS -> references.add(part.partId());
                case SERVED, CANCELLED -> throw OrderFailure.conflict("ITEM_NOT_EDITABLE");
            }
        }
        if (!missing.isEmpty()) {
            throw OrderFailure.conflict("PREPARATION_UNVERIFIED");
        }
        boolean approval = !started.isEmpty() || !references.isEmpty();
        for (var amount : actual) {
            if (amount == null || !started.remove(amount.partId())) {
                throw new OrderFailure(400, "UNEXPECTED_ACTUAL_USAGE");
            }
        }
        if (!started.isEmpty()) {
            throw new OrderFailure(400, "ACTUAL_USAGE_REQUIRED");
        }
        var effective = approval && requested == Operation.NOTE ? Operation.REPLACE : requested;
        return new Decision(approval, effective, Set.copyOf(references), List.copyOf(actual));
    }
}
