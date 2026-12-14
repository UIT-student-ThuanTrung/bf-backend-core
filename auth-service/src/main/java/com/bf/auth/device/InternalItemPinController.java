package com.bf.auth.device;

import com.bf.auth.device.ItemPinApi.Check;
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
                || !device.deviceId().equals(check.deviceId())
                || !device.tenantId().equals(user.tenantId())
                || !device.branchId().equals(user.branchId())
                || !user.tenantId().equals(TenantContextHolder.getTenantId())
                || !user.branchId().equals(TenantContextHolder.getBranchId())
                || check.requestId() == null
                || check.approverId() == null) {
            throw new IdentityOperationException(403, "ITEM_SCOPE_DENIED");
        }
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
}
