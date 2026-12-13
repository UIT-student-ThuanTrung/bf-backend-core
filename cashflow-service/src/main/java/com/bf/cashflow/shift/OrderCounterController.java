package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/cashbook/order-counters")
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
            description = "Branch role required",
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
public class OrderCounterController {
    private final CounterService service;

    public OrderCounterController(CounterService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(
            operationId = "orderCounters",
            summary = "Open active counters for explicit order selection")
    public ApiResponse<List<CounterService.Choice>> choices(Authentication actor) {
        return ApiResponse.success(
                service.choices(
                        new Scope(
                                TenantContextHolder.requireTenantId(),
                                TenantContextHolder.requireBranchId(),
                                UUID.fromString(actor.getName()))));
    }
}
