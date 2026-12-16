package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Record consumption of an Auth-verified discount grant in the same transaction as the discount. */
public final class DiscountApprovals {
    private DiscountApprovals() {}

    public record Grant(
            UUID id, UUID orderId, int version, UUID deviceId, UUID approverId,
            String fingerprint, Instant issuedAt) {}

    public static void consume(JdbcOperations sql, Grant grant) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Order transaction required");
        }
        var actor = OrderScopeContext.require();
        int consumed = sql.update(
                """
                INSERT INTO order_discount_approval_uses
                (tenant_id,branch_id,approval_id,order_id,version,device_id,requester_id,approver_id,fingerprint,approved_at)
                SELECT ?,?,?,?,?,?,?,?,?,decision.approved_at
                FROM (SELECT CAST(? AS timestamptz) approved_at) decision
                WHERE decision.approved_at > clock_timestamp() - interval '5 minutes'
                  AND decision.approved_at <= clock_timestamp() + interval '5 seconds'
                ON CONFLICT DO NOTHING
                """,
                actor.tenantId(), actor.branchId(), grant.id(), grant.orderId(), grant.version(),
                grant.deviceId(), actor.userId(), grant.approverId(), grant.fingerprint(), Timestamp.from(grant.issuedAt()));
        if (consumed != 1) {
            throw new OrderFailure(403, "DISCOUNT_APPROVAL_INVALID");
        }
    }
}
