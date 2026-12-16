package com.bf.auth.device;

import com.bf.auth.device.ItemPinApi.Check;
import com.bf.auth.device.ItemPinApi.DiscountApproverQuery;
import com.bf.auth.device.ItemPinApi.DiscountApproverResult;
import com.bf.auth.device.ItemPinApi.DiscountCheck;
import com.bf.auth.device.ItemPinApi.DiscountResult;
import com.bf.auth.device.ItemPinApi.Result;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.Hidden;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

@Hidden
@RestController
public class InternalItemPinController {
    private final ShiftApprovalPinService pins;
    private final PosDeviceService devices;
    private final String internal;
    private final String gateway;

    public InternalItemPinController(
            ShiftApprovalPinService pins,
            PosDeviceService devices,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}") String gateway,
            @Value("${ORDER_DEP_BRANCH_SECRET:}") String internal) {
        this.pins = pins;
        this.devices = devices;
        this.internal = internal;
        this.gateway = gateway;
    }

    @PostMapping("/internal/order/item-change-pin")
    @PreAuthorize("hasAnyRole('CASHIER','MANAGER')")
    public ApiResponse<Result> verify(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "X-Order-Secret", required = false) String supplied,
            @RequestBody Check check) {
        if (check.approverId() == null) {
            throw new IdentityOperationException(403, "ITEM_SCOPE_DENIED");
        }
        var user = requireScope(authorization, supplied, check.requestId(), check.deviceId());
        var device = user.device();
        var decision = pins.verifyItemChange(check.approverId(), user.actorId(), check.pin());
        return ApiResponse.success(
                new Result(
                        check.requestId(),
                        user.tenantId(),
                        user.branchId(),
                        device.deviceId(),
                        user.actorId(),
                        check.approverId(),
                        decision));
    }

    @PostMapping("/internal/order/refund-pin")
    @PreAuthorize("hasRole('MANAGER')")
    public ApiResponse<ItemPinApi.RefundResult> verifyRefund(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "X-Order-Secret", required = false) String supplied,
            @RequestBody ItemPinApi.RefundCheck check) {
        if (check.orderId() == null || check.version() < 1 || check.fingerprint() == null
                || !check.fingerprint().matches("[0-9a-f]{64}")) {
            throw new IdentityOperationException(403, "REFUND_BINDING_DENIED");
        }
        var user = requireScope(authorization, supplied, check.requestId(), check.deviceId());
        var scope = devices.scope(authorization, "POST", "/internal/order/refund-pin");
        var owners = pins.discountApprovers(user.actorId(), scope.role());
        if (!"MANAGER".equals(scope.role()) || owners.size() != 1) {
            throw new IdentityOperationException(403, "REFUND_OWNER_UNAVAILABLE");
        }
        UUID owner = owners.getFirst().approverId();
        var decision = pins.verifyRefund(owner, user.actorId(), scope.role(), check.pin());
        return ApiResponse.success(new ItemPinApi.RefundResult(
                check.requestId(), user.tenantId(), user.branchId(), user.device().deviceId(),
                user.actorId(), owner, check.orderId(), check.version(), check.fingerprint(),
                Instant.now(), decision));
    }

    @PostMapping("/internal/order/discount-pin")
    @PreAuthorize("hasAnyRole('CASHIER','MANAGER')")
    public ApiResponse<DiscountResult> verifyDiscount(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "X-Order-Secret", required = false) String supplied,
            @RequestBody DiscountCheck check) {
        if (check.orderId() == null || check.version() < 1 || check.fingerprint() == null
                || !check.fingerprint().matches("[0-9a-f]{64}")) {
            throw new IdentityOperationException(403, "DISCOUNT_BINDING_DENIED");
        }
        if (check.approverId() == null) {
            throw new IdentityOperationException(403, "ITEM_SCOPE_DENIED");
        }
        var user = requireScope(authorization, supplied, check.requestId(), check.deviceId());
        var scope = devices.scope(authorization, "POST", "/internal/order/discount-pin");
        var decision = pins.verifyDiscount(check.approverId(), user.actorId(), scope.role(), check.pin());
        return ApiResponse.success(new DiscountResult(
                check.requestId(), user.tenantId(), user.branchId(), user.device().deviceId(),
                user.actorId(), check.approverId(), check.orderId(), check.version(), check.fingerprint(),
                Instant.now(), decision));
    }

    @PostMapping("/internal/order/discount-approvers")
    @PreAuthorize("hasAnyRole('CASHIER','MANAGER')")
    public ApiResponse<DiscountApproverResult> discountApprovers(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "X-Order-Secret", required = false) String supplied,
            @RequestBody DiscountApproverQuery query) {
        var user = requireScope(authorization, supplied, query.requestId(), query.deviceId());
        var scope = devices.scope(authorization, "POST", "/internal/order/discount-approvers");
        return ApiResponse.success(new DiscountApproverResult(
                query.requestId(), user.tenantId(), user.branchId(), user.actorId(), user.device().deviceId(),
                pins.discountApprovers(user.actorId(), scope.role())));
    }

    private PosDeviceApi.Context requireScope(
            String authorization, String supplied, UUID requestId, UUID deviceId) {
        if (internal.isBlank() || internal.equals(gateway)
                || supplied == null
                || !MessageDigest.isEqual(
                        internal.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new IdentityOperationException(403, "ITEM_CALLER_DENIED");
        }
        var user = devices.current(authorization);
        var device = user.device();
        if (device == null
                || !"ACTIVE".equals(device.status())
                || !"POS".equals(device.deviceType())
                || !device.deviceId().equals(deviceId)
                || !device.tenantId().equals(user.tenantId())
                || !device.branchId().equals(user.branchId())
                || !user.tenantId().equals(TenantContextHolder.getTenantId())
                || !user.branchId().equals(TenantContextHolder.getBranchId())
                || requestId == null) {
            throw new IdentityOperationException(403, "ITEM_SCOPE_DENIED");
        }
        return user;
    }
}
