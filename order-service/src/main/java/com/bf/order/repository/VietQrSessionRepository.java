package com.bf.order.repository;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.dto.response.VietQrReceiptResponse;
import com.bf.order.security.OrderScope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;

@Repository
public class VietQrSessionRepository {
    public record Session(
            UUID orderId, int version, String reference, String requestKey, UUID actorId, OrderScope.Role actorRole,
            long amount, String bankAccount, String callbackAccount, String qrCode,
            Instant createdAt, Instant expiresAt, String status
    ) {}

    public record Transfer(String reference, String account, long amount, Instant occurredAt, String status) {}

    public Optional<Session> requested(JdbcOperations sql, UUID orderId, String key) {
        var scope = OrderScopeContext.requireTenantBranch();
        return sql.query("""
                SELECT s.* FROM order_vietqr_sessions s
                JOIN order_vietqr_requests r USING (tenant_id, branch_id, reference)
                WHERE s.tenant_id=? AND s.branch_id=? AND r.order_id=? AND r.request_key=?
                """, (rs, n) -> session(rs), scope.tenantId(), scope.branchId(), orderId, key).stream().findFirst();
    }

    public Optional<Session> active(JdbcOperations sql, UUID orderId) {
        var scope = OrderScopeContext.requireTenantBranch();
        return sql.query("""
                SELECT * FROM order_vietqr_sessions WHERE tenant_id=? AND branch_id=? AND order_id=? AND status='PENDING'
                """, (rs, n) -> session(rs), scope.tenantId(), scope.branchId(), orderId).stream().findFirst();
    }

    public Optional<Session> byReference(JdbcOperations sql, String reference, boolean lock) {
        var scope = OrderScopeContext.requireTenantBranch();
        String statement = "SELECT * FROM order_vietqr_sessions WHERE tenant_id=? AND branch_id=? AND reference=?";
        if (lock) {
            statement += " FOR UPDATE";
        }
        return sql.query(statement, (rs, n) -> session(rs), scope.tenantId(), scope.branchId(), reference)
                .stream().findFirst();
    }

    public void insert(JdbcOperations sql, Session session) {
        var scope = OrderScopeContext.requireTenantBranch();
        sql.update("""
                INSERT INTO order_vietqr_sessions (tenant_id, branch_id, reference, order_id, order_version, request_key,
                    actor_id, actor_role, amount, bank_account, callback_account, qr_code, created_at, expires_at, status)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, scope.tenantId(), scope.branchId(), session.reference(), session.orderId(), session.version(),
                session.requestKey(), session.actorId(), session.actorRole().name(), session.amount(), session.bankAccount(),
                session.callbackAccount(), session.qrCode(), Timestamp.from(session.createdAt()),
                Timestamp.from(session.expiresAt()), session.status());
    }

    public void remember(JdbcOperations sql, UUID orderId, String key, String reference) {
        var scope = OrderScopeContext.requireTenantBranch();
        sql.update("""
                INSERT INTO order_vietqr_requests (tenant_id, branch_id, order_id, request_key, reference)
                VALUES (?,?,?,?,?)
                """, scope.tenantId(), scope.branchId(), orderId, key, reference);
    }

    public void status(JdbcOperations sql, String reference, String status) {
        var scope = OrderScopeContext.requireTenantBranch();
        sql.update("""
                UPDATE order_vietqr_sessions SET status=? WHERE tenant_id=? AND branch_id=? AND reference=?
                """, status, scope.tenantId(), scope.branchId(), reference);
    }

    public boolean insertTransfer(JdbcOperations sql, String id, Transfer transfer) {
        var scope = OrderScopeContext.requireTenantBranch();
        return sql.update("""
                INSERT INTO order_vietqr_transfers (tenant_id, branch_id, transaction_id, reference,
                    bank_account, amount, occurred_at, status)
                VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (tenant_id, branch_id, transaction_id) DO NOTHING
                """, scope.tenantId(), scope.branchId(), id, transfer.reference(), transfer.account(),
                transfer.amount(), Timestamp.from(transfer.occurredAt()), transfer.status()) == 1;
    }

    public Transfer transfer(JdbcOperations sql, String id) {
        var scope = OrderScopeContext.requireTenantBranch();
        return sql.queryForObject("""
                SELECT reference, bank_account, amount, occurred_at, status FROM order_vietqr_transfers
                WHERE tenant_id=? AND branch_id=? AND transaction_id=?
                """, (rs, n) -> new Transfer(rs.getString(1), rs.getString(2), rs.getLong(3),
                rs.getTimestamp(4).toInstant(), rs.getString(5)), scope.tenantId(), scope.branchId(), id);
    }

    public void recordReview(JdbcOperations sql, String id, String status, String reason) {
        var scope = OrderScopeContext.require();
        sql.update("""
                UPDATE order_vietqr_transfers SET status=?, reviewed_by=?, review_reason=?, reviewed_at=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND branch_id=? AND transaction_id=?
                """, status, scope.userId(), reason, scope.tenantId(), scope.branchId(), id);
    }

    public List<VietQrReceiptResponse> receipts(JdbcOperations sql, String reference) {
        var scope = OrderScopeContext.requireTenantBranch();
        return sql.query("""
                SELECT transaction_id, amount, occurred_at, status FROM order_vietqr_transfers
                WHERE tenant_id=? AND branch_id=? AND reference=? ORDER BY occurred_at, transaction_id
                """, (rs, n) -> new VietQrReceiptResponse(rs.getString(1), rs.getLong(2),
                rs.getTimestamp(3).toInstant(), rs.getString(4)), scope.tenantId(), scope.branchId(), reference);
    }

    private static Session session(ResultSet rs) throws SQLException {
        return new Session(rs.getObject("order_id", UUID.class), rs.getInt("order_version"), rs.getString("reference"),
                rs.getString("request_key"), rs.getObject("actor_id", UUID.class),
                OrderScope.Role.valueOf(rs.getString("actor_role")), rs.getLong("amount"), rs.getString("bank_account"),
                rs.getString("callback_account"), rs.getString("qr_code"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(), rs.getString("status"));
    }
}
