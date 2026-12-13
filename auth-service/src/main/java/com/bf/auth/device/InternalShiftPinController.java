package com.bf.auth.device;

import com.bf.auth.device.ShiftPinApi.Result;
import com.bf.auth.device.ShiftPinApi.Verification;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.Hidden;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Hidden
@RestController
public class InternalShiftPinController {
    private final ShiftApprovalPinService pins;
    private final PosDeviceService devices;
    private final String internal;

    public InternalShiftPinController(
            ShiftApprovalPinService pins,
            PosDeviceService devices,
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:}}") String internal) {
        this.pins = pins;
        this.devices = devices;
        this.internal = internal;
    }

    @GetMapping("/internal/cashflow/branch-devices")
    @PreAuthorize("hasRole('INTERNAL')")
    public ApiResponse<List<PosDeviceApi.Device>> branchDevices() {
        return ApiResponse.success(
                devices.branchDevices(
                        TenantContextHolder.requireTenantId(),
                        TenantContextHolder.requireBranchId()));
    }

    @PostMapping("/internal/cashflow/shift-pin")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    public ApiResponse<Result> verify(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader(value = "X-Internal-Secret", required = false) String supplied,
            @RequestBody Verification request) {
        if (internal.isBlank()
                || supplied == null
                || !MessageDigest.isEqual(
                        internal.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new IdentityOperationException(403, "SHIFT_CALLER_DENIED");
        }
        var user = devices.current(authorization);
        if (!user.tenantId().equals(TenantContextHolder.getTenantId())
                || !user.branchId().equals(TenantContextHolder.getBranchId())
                || request.shiftId() == null) {
            throw new IdentityOperationException(403, "SHIFT_SCOPE_DENIED");
        }
        var decision =
                request.closer() == null
                        ? pins.verifyForceClose(user.actorId(), request.pin(), request.reason())
                        : pins.verifyVariance(user.actorId(), request.closer(), request.pin());
        return ApiResponse.success(
                new Result(
                        user.tenantId(),
                        user.branchId(),
                        user.actorId(),
                        request.shiftId(),
                        decision));
    }
}
