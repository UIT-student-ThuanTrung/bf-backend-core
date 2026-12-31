package com.bf.cashflow.shift;

import java.util.Map;
import java.time.Instant;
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
@RequestMapping("/api/v1/cashbook/counter")
@SecurityRequirement(name = "cashbookBearer")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Committed result in the verified branch"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid opening amount or note",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Invalid or revoked session",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "A verified CASHIER session and active POS are required",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Counter occupied, configuration missing or drawer pending",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "503",
            description = "Counter provider unavailable",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
})
public class CounterController {
    private final CounterService service;

    public CounterController(CounterService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(
            operationId = "counterState",
            summary = "Cashier's server-bound POS and opening suggestion")
    public ApiResponse<CounterService.View> current(
            Authentication actor, @RequestHeader("Authorization") String authorization) {
        return ApiResponse.success(service.state(scope(actor), authorization));
    }

    @PostMapping
    @Operation(
            operationId = "openCounter",
            summary = "Open one shift per bound POS. Retry identical content and operationId.")
    public ApiResponse<CounterService.View> open(
            Authentication actor,
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody CounterService.Open request) {
        return ApiResponse.success(service.open(scope(actor), authorization, request));
    }

    record ClosingConflict(boolean success, int code, String message, CounterClient.Blockers data,
            Map<String, String> errors, Instant timestamp) {}

    @GetMapping("/closing")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Counter conflict. For errors.code SHIFT_ORDERS_PENDING, data lists up to 50"
                    + " orders in the active shift. DRAFT and PENDING require review. POSTING must not be collected again.",
            content = @Content(schema = @Schema(implementation = ClosingConflict.class)))
    @Operation(
            operationId = "previewCounterClosing",
            summary = "Check unpaid orders and apply the opening blind policy before count")
    public ApiResponse<Settlement.Preview> preview(
            Authentication actor, @RequestHeader("Authorization") String authorization) {
        return ApiResponse.success(service.preview(scope(actor), authorization));
    }

    @PostMapping("/close")
    @Operation(
            operationId = "closeCounter",
            summary = "Count the bound drawer and submit the shift report")
    public ApiResponse<Settlement.Report> close(
            Authentication actor,
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody Settlement.Count request) {
        return ApiResponse.success(service.close(scope(actor), authorization, request));
    }

    @GetMapping("/reports")
    @Operation(
            operationId = "counterReports",
            summary = "Review own submitted counts on this register")
    public ApiResponse<List<Settlement.Report>> reports(
            Authentication actor, @RequestHeader("Authorization") String authorization) {
        return ApiResponse.success(service.reports(scope(actor), authorization));
    }

    private static Scope scope(Authentication actor) {
        return new Scope(
                TenantContextHolder.getTenantId(),
                TenantContextHolder.getBranchId(),
                UUID.fromString(actor.getName()));
    }
}
