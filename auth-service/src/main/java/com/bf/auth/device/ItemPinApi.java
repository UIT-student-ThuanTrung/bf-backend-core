package com.bf.auth.device;

import com.bf.auth.service.ShiftApprovalPinService;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ItemPinApi {
    private ItemPinApi() {}

    public record Check(UUID requestId, UUID deviceId, UUID approverId, String pin) {
        @Override
        public String toString() {
            return "Item PIN check";
        }
    }

    public record Result(
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            UUID deviceId,
            UUID requesterId,
            UUID approverId,
            ShiftApprovalPinService.Decision decision) {}

    public record RefundCheck(
            UUID requestId, UUID deviceId, UUID orderId, int version, String fingerprint, String pin) {
        @Override
        public String toString() {
            return "Refund PIN check";
        }
    }

    public record RefundResult(
            UUID requestId, UUID tenantId, UUID branchId, UUID deviceId, UUID requesterId,
            UUID approverId, UUID orderId, int version, String fingerprint, Instant issuedAt,
            ShiftApprovalPinService.Decision decision) {}

    public record DiscountCheck(
            UUID requestId, UUID deviceId, UUID approverId, UUID orderId,
            int version, String fingerprint, String pin) {
        @Override
        public String toString() {
            return "Discount PIN check";
        }
    }

    public record DiscountResult(
            UUID requestId, UUID tenantId, UUID branchId, UUID deviceId, UUID requesterId,
            UUID approverId, UUID orderId, int version, String fingerprint, Instant issuedAt,
            ShiftApprovalPinService.Decision decision) {}

    public record DiscountApproverQuery(UUID requestId, UUID deviceId) {}

    public record DiscountApproverResult(
            UUID requestId, UUID tenantId, UUID branchId, UUID requesterId, UUID deviceId,
            List<ShiftApprovalPinService.DiscountApprover> approvers) {}

}
