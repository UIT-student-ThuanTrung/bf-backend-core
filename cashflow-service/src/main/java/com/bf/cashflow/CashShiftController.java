package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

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
        var shift = shiftService.findCurrentOpenShift(tenantId, branchId)
                .orElse(null);
        return ApiResponse.success(shift);
    }
}
