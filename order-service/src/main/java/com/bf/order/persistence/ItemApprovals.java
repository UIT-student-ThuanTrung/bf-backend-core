package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.SentItemChange.Reason;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.UUID;

/** Only store the binding and successful decision. No PIN or free-form reason. */
public final class ItemApprovals {
    private ItemApprovals() {}

    public record Binding(
            UUID orderId, int version, UUID itemId, UUID deviceId, Reason reason, String fingerprint) {}

    public record Permit(UUID approvalId, Instant expiresAt) {}

    public static Permit issue(JdbcOperations sql, UUID id, UUID reviewer, Binding change) {
        var actor = OrderScopeContext.require();
        if (reviewer == null || reviewer.equals(actor.userId())) {
            throw new OrderFailure(403, "INDEPENDENT_APPROVER_REQUIRED");
        }
        return sql.queryForObject(
                """
                INSERT INTO order_item_approvals
                (tenant_id,branch_id,approval_id,order_id,version,item_id,device_id,
                 requester_id,approver_id,reason_code,fingerprint)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                RETURNING approved_at + interval '5 minutes'
                """,
                (rs, n) -> new Permit(id, rs.getTimestamp(1).toInstant()),
                actor.tenantId(),
                actor.branchId(),
                id,
                change.orderId(),
                change.version(),
                change.itemId(),
                change.deviceId(),
                actor.userId(),
                reviewer,
                change.reason().name(),
                change.fingerprint());
    }

    // Called in the order write transaction only. Duplicate retries use the saved order result.
    public static UUID consume(JdbcOperations sql, UUID id, Binding change) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Order transaction required");
        }
        var actor = OrderScopeContext.require();
        var result =
                sql.query(
                        """
                        WITH approved AS (
                          SELECT * FROM order_item_approvals
                          WHERE tenant_id=? AND branch_id=? AND approval_id=? AND order_id=?
                            AND version=? AND item_id=? AND device_id=? AND requester_id=?
                            AND reason_code=? AND fingerprint=?
                            AND approved_at + interval '5 minutes' > clock_timestamp()
                        ), used AS (
                          INSERT INTO order_item_approval_uses (tenant_id,branch_id,approval_id)
                          SELECT tenant_id,branch_id,approval_id FROM approved
                          ON CONFLICT DO NOTHING RETURNING approval_id,consumed_at
                        )
                        SELECT approver_id FROM approved JOIN used USING (approval_id)
                        WHERE approved_at + interval '5 minutes' > clock_timestamp()
                        """,
                        (rs, n) -> rs.getObject(1, UUID.class),
                        actor.tenantId(),
                        actor.branchId(),
                        id,
                        change.orderId(),
                        change.version(),
                        change.itemId(),
                        change.deviceId(),
                        actor.userId(),
                        change.reason().name(),
                        change.fingerprint());
        if (result.size() != 1) {
            throw new OrderFailure(403, "ITEM_APPROVAL_INVALID");
        }
        return result.getFirst();
    }
}
