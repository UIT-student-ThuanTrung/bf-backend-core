package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.security.access.AccessDeniedException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/shifts")
public class CashShiftController {

    public record OpenShiftRequest(
            @DecimalMin(value = "0", inclusive = true) BigDecimal initialBalance
    ) {}

    public record CloseShiftRequest(
            @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal actualCashBalance
    ) {}

    private final CashShiftService shiftService;

    public CashShiftController(CashShiftService shiftService) {
        this.shiftService = shiftService;
    }

    @PostMapping("/open")
    public ApiResponse<CashShiftService.ShiftView> openShift(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @RequestHeader("X-Branch-Id") UUID branchId,
            @RequestHeader("X-User-Id") UUID userId,
            @Valid @RequestBody(required = false) OpenShiftRequest request
    ) {
        BigDecimal balance = (request != null && request.initialBalance() != null) ? request.initialBalance() : BigDecimal.ZERO;
        var shift = shiftService.openShift(tenantId, branchId, userId, balance);
        return ApiResponse.success(shift, "Shift opened successfully");
    }

    @PostMapping("/{shiftId}/close")
    public ApiResponse<CashShiftService.ShiftView> closeShift(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @RequestHeader("X-Branch-Id") UUID branchId,
            @RequestHeader("X-User-Id") UUID userId,
            @PathVariable UUID shiftId,
            @Valid @RequestBody CloseShiftRequest request
    ) {
        var shift = shiftService.closeShift(tenantId, branchId, shiftId, userId, request.actualCashBalance());
        return ApiResponse.success(shift, "Shift closed successfully");
    }

    @GetMapping("/current")
    public ApiResponse<CashShiftService.ShiftView> getCurrentShift(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @RequestHeader("X-Branch-Id") UUID branchId
    ) {
        UUID verifiedTenant = TenantContextHolder.getTenantId();
        UUID verifiedBranch = TenantContextHolder.getBranchId();
        if (verifiedTenant == null || verifiedBranch == null
                || !verifiedTenant.equals(tenantId) || !verifiedBranch.equals(branchId)) {
            throw new AccessDeniedException("Verified tenant and branch scope required");
        }
        var shift = shiftService.findCurrentOpenShift(verifiedTenant, verifiedBranch)
                .orElse(null);
        return ApiResponse.success(shift);
    }
}
