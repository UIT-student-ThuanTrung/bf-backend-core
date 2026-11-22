package com.bf.order.persistence;

import com.bf.order.internal.dto.DraftOrderSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class OrderDraftRepository {

    private final OrderTransactionExecutor transactions;

    public List<DraftOrderSummary> findDraftOrdersByProductOrVariant(
            UUID tenantId, UUID branchId, UUID productId, UUID variantId) {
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

            return sql.query(query, (rs, rowNum) -> new DraftOrderSummary(
                    rs.getObject("order_id", UUID.class),
                    rs.getObject("table_id", UUID.class),
                    rs.getObject("table_id") != null ? "Bàn " + rs.getObject("table_id").toString().substring(0, 4) : "Mang đi",
                    rs.getObject("order_item_id", UUID.class),
                    rs.getObject("variant_id", UUID.class),
                    rs.getInt("quantity"),
                    rs.getObject("created_by", UUID.class)
            ), params.toArray());
        });
    }
}
