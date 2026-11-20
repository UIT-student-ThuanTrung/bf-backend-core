package com.bf.recipe.consumption;

/** Structural reference failure. No caller-supplied evidence, note or secret is echoed. */
public final class ReferenceFailure extends IllegalArgumentException {
    public enum Code { INVALID_REFERENCE, INCOMPLETE_REFERENCE, INVALID_SELECTION,
        REFERENCE_SCOPE_MISMATCH, REFERENCE_RESOURCE_LIMIT, REFERENCE_QUANTITY_EXCEEDED }
    private final Code code;
    public ReferenceFailure(Code code) { super(code.name()); this.code = code; }
    public Code code() { return code; }
}
