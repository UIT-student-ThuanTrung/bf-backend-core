package com.bf.order.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.order.internal.dto.DraftOrdersCheckResponse;
import com.bf.order.service.OrderDraftService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/orders")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Order Draft Check", description = "Internal API for kitchen-service to check draft items of unavailable dish (US-12)")
public class InternalOrderDraftCheckController {

    private final OrderDraftService orderDraftService;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    @Operation(summary = "Check draft orders containing product/variant (Internal)")
    @GetMapping("/draft-items-check")
    public ResponseEntity<ApiResponse<DraftOrdersCheckResponse>> checkDraftItems(
            @RequestHeader(value = "X-Internal-Secret", required = false) String internalSecret,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantIdHeader,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchIdHeader,
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) UUID variantId) {

        if (expectedInternalSecret != null && !expectedInternalSecret.isBlank()
                && !expectedInternalSecret.equals(internalSecret)) {
            throw new UnauthorizedException("Unauthorized: Missing or invalid internal secret");
        }

        UUID tenantId = tenantIdHeader != null ? tenantIdHeader : TenantContextHolder.requireTenantId();
        if (tenantId != null && !TenantContextHolder.hasTenantId()) {
            TenantContextHolder.setTenantId(tenantId);
        }
        UUID branchId = BranchSecurityResolver.resolveBranchId(branchIdHeader);

        DraftOrdersCheckResponse response = orderDraftService.checkDraftItems(tenantId, branchId, productId, variantId);
        return ResponseEntity.ok(ApiResponse.success(response, "Tra cứu đơn hàng nháp thành công"));
    }
}
