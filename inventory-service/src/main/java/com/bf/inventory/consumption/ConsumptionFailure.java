package com.bf.inventory.consumption;

/** Safe detached-core failure. HTTP status and persisted case transitions belong to the future service. */
public final class ConsumptionFailure extends IllegalArgumentException {
    public enum Code { INVALID_EVENT, SOURCE_SCOPE_FORBIDDEN, SOURCE_UNCERTIFIED, STALE_SOURCE_EPOCH,
        EVENT_PAYLOAD_CONFLICT, EFFECT_SLOT_CONFLICT, STREAM_SLOT_CONFLICT,
        REFERENCE_DIGEST_MISMATCH, UNIT_POLICY_UNAPPROVED, UNIT_POLICY_MISMATCH,
        EXACT_RESOURCE_LIMIT, INVALID_RATIONAL, INVALID_RESIDUAL, UNSUPPORTED_INGREDIENT_KIND,
        POSTED_QUANTITY_OVERFLOW, BALANCE_OVERFLOW, REVISION_EXHAUSTED,
        CHECKPOINT_PENDING, CHECKPOINT_REQUEST_CONFLICT, CHECKPOINT_FENCE_MISMATCH,
        CHECKPOINT_FENCE_EXPIRED, CHECKPOINT_INVALIDATED, SOURCE_PROTOCOL_VIOLATION,
        INVALID_SOURCE_TRANSITION }
    private final Code code;
    public ConsumptionFailure(Code code) { super(code.name()); this.code = code; }
    public Code code() { return code; }
}
