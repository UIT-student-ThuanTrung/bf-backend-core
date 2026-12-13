package com.bf.auth.device;

import com.bf.auth.service.ShiftApprovalPinService;

import java.util.UUID;

public final class ShiftPinApi {
    private ShiftPinApi() {}

    public record Verification(UUID shiftId, UUID closer, String pin, String reason) {
        @Override
        public String toString() {
            return "Shift verification";
        }
    }

    public record Result(
            UUID tenantId,
            UUID branchId,
            UUID actorId,
            UUID shiftId,
            ShiftApprovalPinService.Decision decision) {}
}
