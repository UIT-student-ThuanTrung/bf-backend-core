package com.bf.order.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.internal.dto.DraftOrdersCheckResponse;
import com.bf.order.security.TenantBranchScope;
import com.bf.order.service.OrderDraftService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/internal/v1/orders")
@RequiredArgsConstructor
@Tag(name = "Internal Order Draft Check", description = "Internal API for kitchen-service to check draft items of unavailable dish (US-12)")
public class InternalOrderDraftCheckController {

    private final OrderDraftService orderDraftService;

    @Operation(summary = "Check draft orders containing product/variant (Internal)")
    @GetMapping("/draft-items-check")
    public ResponseEntity<ApiResponse<DraftOrdersCheckResponse>> checkDraftItems(
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) UUID variantId) {

        TenantBranchScope scope = OrderScopeContext.requireTenantBranch();
        DraftOrdersCheckResponse response = orderDraftService.checkDraftItems(
                scope.tenantId(), scope.branchId(), productId, variantId);
        return ResponseEntity.ok(ApiResponse.success(response, "Tra cứu đơn hàng nháp thành công"));
    }
}
