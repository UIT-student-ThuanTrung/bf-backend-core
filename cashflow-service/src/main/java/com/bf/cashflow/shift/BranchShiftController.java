package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

import jakarta.validation.Valid;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/cashbook/branch-shifts")
@SecurityRequirement(name = "cashbookBearer")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Committed result in the verified branch"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid count or confirmation",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Invalid or revoked session",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "Manager authority and verified PIN required for confirmations",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Shift is unavailable or has pending operations",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "503",
            description = "Counter provider unavailable",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
})
public class BranchShiftController {
    private final Settlement settlement;

    public BranchShiftController(Settlement settlement) {
        this.settlement = settlement;
    }

    @GetMapping
    @Operation(
            operationId = "branchShifts",
            summary = "Pending variance reviews first, branch shifts and locked reports")
    public ApiResponse<List<Settlement.BranchShift>> list(Authentication actor) {
        return ApiResponse.success(settlement.list(scope(actor)));
    }

    @PostMapping("/force-close")
    @Operation(
            operationId = "forceCloseShift",
            summary = "Confirm another cashier's count with own PIN and reason")
    public ApiResponse<Settlement.Report> forceClose(
            Authentication actor,
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody Settlement.Intervention input) {
        return ApiResponse.success(settlement.intervene(scope(actor), authorization, input, false));
    }

    @PostMapping("/approve")
    @Operation(
            operationId = "approveShiftVariance",
            summary = "Independent PIN approval without changing the sealed count")
    public ApiResponse<Settlement.Report> approve(
            Authentication actor,
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody Settlement.Intervention input) {
        return ApiResponse.success(settlement.intervene(scope(actor), authorization, input, true));
    }

    private static Scope scope(Authentication actor) {
        return new Scope(
                TenantContextHolder.getTenantId(),
                TenantContextHolder.getBranchId(),
                UUID.fromString(actor.getName()));
    }
}
