package com.bf.order.domain;

/** Detached calculation error; this is not an HTTP or authorization decision. */
public final class PricingCalculationFailure extends IllegalArgumentException {
    public enum Code { INVALID_INPUT, INVALID_PRECISION, MONEY_OVERFLOW, DUPLICATE_ID,
        UNKNOWN_ADJUSTMENT_TARGET, INVALID_ELIGIBLE_BASIS }

    private final Code code;

    public PricingCalculationFailure(Code code) {
        super(code.name()); // Never echo reasons or caller-supplied values.
        this.code = code;
    }

    public Code code() { return code; }
}
