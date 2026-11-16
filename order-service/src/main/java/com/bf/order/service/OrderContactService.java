package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.*;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.*;
import com.bf.order.security.OrderScope.Role;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;

/** Contact is purpose-limited data: never serialized into the Order aggregate or idempotency store. */
@Service
public class OrderContactService {
    private final OrderRepository orders;
    private final OrderTransactionExecutor transactions;
    private final OrderDependencies dependencies;
    private final OrderContactAuthorities authorities;
    public OrderContactService(OrderRepository orders, OrderTransactionExecutor transactions, OrderDependencies dependencies,
                               OrderContactAuthorities authorities) {
        this.orders=orders; this.transactions=transactions; this.dependencies=dependencies;this.authorities=authorities;
    }
    public record Input(@Size(max=120) @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"}) String name,
                        @Size(max=15) @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"}) String phone) {
        @Override public String toString() { return "OrderContactInput[redacted]"; }
    }
    public record Contact(@io.swagger.v3.oas.annotations.media.Schema(types={"string","null"}) String name,
                          @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"}) String phone,
                          int contactRetentionDays,
                          @io.swagger.v3.oas.annotations.media.Schema(types={"string","null"},format="date-time") Instant contactExpiresAt) {
        @Override public String toString() { return "OrderContact[redacted]"; }
    }
    public record Read(Contact contact, int version) {
        @Override public String toString() { return "OrderContactRead[redacted]"; }
    }
    public Read get(UUID id) {
        requireRole(false);
        return transactions.read(sql -> {
            var order=orders.load(sql,id,false); requireTakeaway(order.order());
            var scope=OrderScopeContext.require();
            var rows=sql.query("""
                SELECT name,phone,contact_retention_days,contact_expires_at FROM order_contacts
                WHERE tenant_id=? AND branch_id=? AND order_id=?
                  AND (contact_expires_at IS NULL OR contact_expires_at>clock_timestamp())
                """, (rs,n)->new Contact(rs.getString(1),rs.getString(2),rs.getInt(3),
                    rs.getTimestamp(4)==null?null:rs.getTimestamp(4).toInstant()), scope.tenantId(),scope.branchId(),id);
            if(rows.isEmpty()) throw new OrderFailure(404,"RESOURCE_NOT_FOUND");
            return new Read(rows.getFirst(),order.version());
        });
    }
    public int put(UUID id,int version,Input input) {
        requireRole(true);
        String name=clean(input.name(),120),phone=clean(input.phone(),15);
        var prepared=orders.get(id); requireEditable(prepared,version);
        if(name==null&&phone==null) return remove(id,version);
        authorities.requireBranch();
        var policy=dependencies.takeawayPolicy();var scope=OrderScopeContext.require();
        int days=policy.requireContactRetention(scope.tenantId(),scope.branchId(),Instant.now());
        return transactions.write(sql->{
            var current=orders.load(sql,id,true);requireEditable(current,version);
            policy.requireContactRetention(scope.tenantId(),scope.branchId(),Instant.now());
            sql.update("""
                INSERT INTO order_contacts(tenant_id,branch_id,order_id,name,phone,contact_retention_days,
                    policy_revision,updated_at) VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
                ON CONFLICT(tenant_id,branch_id,order_id) DO UPDATE SET name=excluded.name,phone=excluded.phone,
                    contact_retention_days=excluded.contact_retention_days,policy_revision=excluded.policy_revision,
                    updated_at=excluded.updated_at
                """,scope.tenantId(),scope.branchId(),id,name,phone,days,policy.revision());
            audit(sql,id,"UPDATE");return incrementVersion(sql,id);
        });
    }
    public int remove(UUID id,int version) {
        requireRole(true);
        return transactions.write(sql->{
            var current=orders.load(sql,id,true);requireTakeaway(current.order());
            if(current.version()!=version)throw new OrderFailure(412,"STALE_ORDER_VERSION");
            var scope=OrderScopeContext.require();
            int changed=sql.update("DELETE FROM order_contacts WHERE tenant_id=? AND branch_id=? AND order_id=?",scope.tenantId(),scope.branchId(),id);
            if(changed==0)return current.version();
            audit(sql,id,"DELETE");return incrementVersion(sql,id);
        });
    }
    /** Caller is a provisioned tenant/branch job, never a cross-tenant discovery query. */
    public int purgeExpired() {
        return transactions.write(sql->{
            var scope=OrderScopeContext.require();
            var ids=sql.queryForList("""
                SELECT o.order_id FROM orders o JOIN order_contacts c
                  ON c.tenant_id=o.tenant_id AND c.branch_id=o.branch_id AND c.order_id=o.order_id
                WHERE o.tenant_id=? AND o.branch_id=? AND c.contact_expires_at<=clock_timestamp()
                ORDER BY c.contact_expires_at,o.order_id LIMIT 100 FOR UPDATE OF o SKIP LOCKED
                """,UUID.class,scope.tenantId(),scope.branchId());
            int count=0;
            for(UUID id:ids){
                int changed=sql.update("DELETE FROM order_contacts WHERE tenant_id=? AND branch_id=? AND order_id=? AND contact_expires_at<=clock_timestamp()",
                        scope.tenantId(),scope.branchId(),id);
                if(changed==1){audit(sql,id,"EXPIRE");count++;}
            }
            return count;
        });
    }
    private int incrementVersion(JdbcOperations sql,UUID id) {
        var scope=OrderScopeContext.require();
        return sql.queryForObject("UPDATE orders SET version=version+1 WHERE tenant_id=? AND branch_id=? AND order_id=? RETURNING version",
                Integer.class,scope.tenantId(),scope.branchId(),id);
    }
    private void audit(JdbcOperations sql,UUID id,String action) {
        var scope=OrderScopeContext.require();
        sql.update("INSERT INTO order_contact_audit VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",UUID.randomUUID(),scope.tenantId(),scope.branchId(),id,
                action,scope.userId(),scope.role().name());
    }
    private void requireEditable(OrderRepository.Stored stored,int version) {
        requireTakeaway(stored.order());
        if(stored.version()!=version)throw new OrderFailure(412,"STALE_ORDER_VERSION");
        if(stored.order().completed())throw OrderFailure.conflict("ORDER_ALREADY_COMPLETED");
    }
    private void requireTakeaway(Order order) {
        if(order.orderType()!=Order.Type.TAKEAWAY)throw OrderFailure.conflict("CONTACT_NOT_SUPPORTED");
    }
    private void requireRole(boolean edit) {
        var role=OrderScopeContext.require().role();
        if(!(role==Role.CASHIER||role==Role.MANAGER||!edit&&role==Role.OWNER))throw new OrderFailure(403,"FORBIDDEN");
    }
    private String clean(String value,int max) {
        if(value==null||value.isBlank())return null;
        String normalized=value.strip();
        if(normalized.length()>max||normalized.codePoints().anyMatch(Character::isISOControl))throw new OrderFailure(400,"INVALID_CONTACT");
        return normalized;
    }
}
