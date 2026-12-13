package com.bf.cashflow.shift;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** UC-35/36. One immutable revision per shift, selected by the verified branch at opening. */
record ShiftPolicy(UUID revision, boolean blind, BigDecimal threshold) {
    ShiftPolicy {
        Objects.requireNonNull(revision);
        threshold = wholeAmount(threshold);
    }

    static boolean canConfigure(String role) {
        return "OWNER".equals(role) || "MANAGER".equals(role);
    }

    /** Additional separation of duties after scoped PIN verification, never a substitute for it. */
    static boolean independentApprover(UUID closedBy, UUID verifiedApprover, String verifiedRole) {
        return closedBy != null
                && verifiedApprover != null
                && !closedBy.equals(verifiedApprover)
                && canConfigure(verifiedRole);
    }

    record Reconciliation(
            BigDecimal expected, BigDecimal counted, BigDecimal variance, boolean reviewRequired) {}

    /**
     * Inputs are committed CASH totals only. BANK and subsequent adjustment postings are excluded.
     */
    Reconciliation reconcile(
            BigDecimal opening, BigDecimal income, BigDecimal expense, BigDecimal counted) {
        var expected = wholeAmount(opening).add(wholeAmount(income)).subtract(wholeAmount(expense));
        var actual = wholeAmount(counted);
        var variance = actual.subtract(expected);
        return new Reconciliation(
                expected, actual, variance, variance.abs().compareTo(threshold) > 0);
    }

    private static BigDecimal wholeAmount(BigDecimal amount) {
        if (amount == null || amount.signum() < 0 || amount.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("A non-negative whole amount is required");
        }
        return amount.setScale(0);
    }
}
