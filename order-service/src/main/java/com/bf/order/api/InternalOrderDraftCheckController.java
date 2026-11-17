package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.UnauthorizedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.order.persistence.OrderTransactionExecutor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/orders")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Internal Order Draft Check", description = "Internal API for kitchen-service to check draft items of unavailable dish (US-12)")
public class InternalOrderDraftCheckController {

    private final OrderTransactionExecutor transactions;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String expectedInternalSecret;

    public record DraftOrderSummary(
            UUID orderId,
            UUID tableId,
            String tableLabel,
            UUID orderItemId,
            UUID variantId,
            int quantity,
            UUID createdBy
    ) {}

    public record DraftOrdersCheckResponse(
            UUID productId,
            UUID branchId,
            int totalDraftOrders,
            int totalDraftQuantity,
            List<DraftOrderSummary> draftOrders
    ) {}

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
        UUID branchId = BranchSecurityResolver.resolveBranchId(branchIdHeader);

        return transactions.read(sql -> {
            String query;
            List<Object> params;
            if (variantId != null) {
                query = "SELECT o.order_id, o.table_id, oi.order_item_id, oi.variant_id, oi.quantity, oi.created_by " +
                        "FROM order_items oi JOIN orders o ON o.tenant_id = oi.tenant_id AND o.branch_id = oi.branch_id AND o.order_id = oi.order_id " +
                        "WHERE oi.tenant_id = ? AND oi.branch_id = ? AND oi.status = 'DRAFT' AND oi.variant_id = ?";
                params = List.of(tenantId, branchId, variantId);
            } else if (productId != null) {
                query = "SELECT o.order_id, o.table_id, oi.order_item_id, oi.variant_id, oi.quantity, oi.created_by " +
                        "FROM order_items oi JOIN orders o ON o.tenant_id = oi.tenant_id AND o.branch_id = oi.branch_id AND o.order_id = oi.order_id " +
                        "WHERE oi.tenant_id = ? AND oi.branch_id = ? AND oi.status = 'DRAFT' " +
                        "AND (oi.quote->>'productId' = ? OR oi.variant_id = ?)";
                params = List.of(tenantId, branchId, productId.toString(), productId);
            } else {
                query = "SELECT o.order_id, o.table_id, oi.order_item_id, oi.variant_id, oi.quantity, oi.created_by " +
                        "FROM order_items oi JOIN orders o ON o.tenant_id = oi.tenant_id AND o.branch_id = oi.branch_id AND o.order_id = oi.order_id " +
                        "WHERE oi.tenant_id = ? AND oi.branch_id = ? AND oi.status = 'DRAFT'";
                params = List.of(tenantId, branchId);
            }

            List<DraftOrderSummary> draftOrders = sql.query(query, (rs, rowNum) -> new DraftOrderSummary(
                    rs.getObject("order_id", UUID.class),
                    rs.getObject("table_id", UUID.class),
                    rs.getObject("table_id") != null ? "Bàn " + rs.getObject("table_id").toString().substring(0, 4) : "Mang đi",
                    rs.getObject("order_item_id", UUID.class),
                    rs.getObject("variant_id", UUID.class),
                    rs.getInt("quantity"),
                    rs.getObject("created_by", UUID.class)
            ), params.toArray());

            int totalQuantity = draftOrders.stream().mapToInt(DraftOrderSummary::quantity).sum();
            long uniqueOrdersCount = draftOrders.stream().map(DraftOrderSummary::orderId).distinct().count();

            DraftOrdersCheckResponse response = new DraftOrdersCheckResponse(
                    productId,
                    branchId,
                    (int) uniqueOrdersCount,
                    totalQuantity,
                    draftOrders
            );

            return ResponseEntity.ok(ApiResponse.success(response, "Tra cứu đơn hàng nháp thành công"));
        });
    }
}
