package com.bf.kitchen.print.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.print.dto.request.InternalCreateOrderPrintJobRequest;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.service.PrintJobService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/print")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Print Hub", description = "Internal API for order-service to enqueue PRE_BILL and RECEIPT print jobs (US-31)")
public class InternalPrintJobController {

    private final PrintJobService printJobService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Value("${kitchen.order-secret:kitchen-internal-secret}")
    private String orderSecret;

    @Operation(summary = "Enqueue order pre-bill or receipt print job (Internal)")
    @PostMapping(value = "/jobs", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PrintJobResponse>> createOrderPrintJob(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @Valid @RequestBody InternalCreateOrderPrintJobRequest request) {

        if (!isAuthorizedSecret(internalSecret)) {
            log.warn("[SECURITY ALERT] Rejecting unauthorized internal print job request");
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal secret");
        }
        if (tenantId != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantId);
        }
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        PrintJobResponse job = printJobService.createOrderDocumentPrintJob(effectiveBranchId, request);
        return ResponseEntity.ok(ApiResponse.success(job, "Đã xếp hàng đợi lệnh in hóa đơn/tạm tính"));
    }

    private boolean isAuthorizedSecret(String supplied) {
        if ((expectedInternalSecret == null || expectedInternalSecret.isBlank())
                && (orderSecret == null || orderSecret.isBlank())) {
            return true;
        }
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        byte[] suppliedBytes = supplied.getBytes(StandardCharsets.UTF_8);
        boolean matchesInternal = expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && MessageDigest.isEqual(expectedInternalSecret.getBytes(StandardCharsets.UTF_8), suppliedBytes);
        boolean matchesOrder = orderSecret != null && !orderSecret.isBlank()
                && MessageDigest.isEqual(orderSecret.getBytes(StandardCharsets.UTF_8), suppliedBytes);
        return matchesInternal || matchesOrder;
    }
}
