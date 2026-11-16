package com.bf.recipe.consumption;

/** Numeric failures do not echo caller data and are not HTTP/authorization decisions. */
public final class QuantityFailure extends IllegalArgumentException {
    public enum Code { INVALID_RATIONAL, INVALID_QUANTITY, EXACT_RESOURCE_LIMIT,
        UNIT_POLICY_UNAPPROVED, UNIT_POLICY_MISMATCH, DUPLICATE_TERM,
        UNSUPPORTED_INGREDIENT_KIND, INVALID_RESIDUAL,
        POSTED_QUANTITY_OVERFLOW, BALANCE_OVERFLOW }
    private final Code code;
    public QuantityFailure(Code code) { super(code.name()); this.code = code; }
    public Code code() { return code; }
}
