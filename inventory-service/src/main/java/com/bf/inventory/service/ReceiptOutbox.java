package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.fasterxml.jackson.annotation.JsonInclude;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional
public class ReceiptOutbox {
    public record Expense(
            int schemaVersion,
            UUID eventId,
            UUID tenantId,
            UUID branchId,
            UUID receiptId,
            String fund,
            BigDecimal amount,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID shiftId) {
        public Expense(
                int schemaVersion,
                UUID eventId,
                UUID tenantId,
                UUID branchId,
                UUID receiptId,
                String fund,
                BigDecimal amount) {
            this(schemaVersion, eventId, tenantId, branchId, receiptId, fund, amount, null);
        }
    }

    public record EventStatus(
            UUID eventId, UUID receiptId, String status, int attempts, Instant nextAttemptAt) {}

    private final InventoryRepository repository;

    public ReceiptOutbox(InventoryRepository repository) {
        this.repository = repository;
    }

    private void scope(InventoryIdentity who) {
        if (who == null
                || who.branchId() == null
                || !Set.of("OWNER", "MANAGER", "INVENTORY_RELAY").contains(who.role())) {
            throw new InventoryException(403, "Manager and branch required for outbox operations");
        }
        repository.scope(who);
    }

    public List<Expense> pending(InventoryIdentity who) {
        return pending(who, null);
    }

    public List<Expense> pending(InventoryIdentity who, UUID payment) {
        scope(who);
        return repository
                .jdbc()
                .query(
                        "select *,coalesce(receipt_id,payment_id) document_id from inventory_receipt_outbox"
                            + " where tenant_id=? and branch_id=?"
                            + " and (cast(? as uuid) is null or payment_id=?)"
                            + " and status='PENDING' and next_attempt_at<=CURRENT_TIMESTAMP order"
                            + " by created_at,event_id limit 100",
                        (r, n) ->
                                new Expense(
                                        r.getObject("shift_id") == null ? 1 : 2,
                                        r.getObject("event_id", UUID.class),
                                        who.tenantId(),
                                        who.branchId(),
                                        r.getObject("document_id", UUID.class),
                                        r.getString("fund"),
                                        r.getBigDecimal("amount"),
                                        r.getObject("shift_id", UUID.class)),
                        who.tenantId(),
                        who.branchId(), payment, payment);
    }

    public List<EventStatus> events(InventoryIdentity who, String status) {
        scope(who);
        if (!Set.of("PENDING", "DELIVERED", "DEAD").contains(status)) {
            throw new InventoryException(400, "Unknown outbox status");
        }
        return repository
                .jdbc()
                .query(
                        "select *,coalesce(receipt_id,payment_id) document_id from inventory_receipt_outbox"
                            + " where tenant_id=? and branch_id=?"
                            + " and status=? order by created_at,event_id limit 100",
                        (r, n) ->
                                new EventStatus(
                                        r.getObject("event_id", UUID.class),
                                        r.getObject("document_id", UUID.class),
                                        r.getString("status"),
                                        r.getInt("attempts"),
                                        r.getTimestamp("next_attempt_at").toInstant()),
                        who.tenantId(),
                        who.branchId(),
                        status);
    }

    public void result(InventoryIdentity who, UUID event, boolean success) {
        scope(who);
        int count =
                repository
                        .jdbc()
                        .update(
                                "update inventory_receipt_outbox set"
                                    + " attempts=attempts+1,status=case when ? then 'DELIVERED'"
                                    + " when attempts+1>=8 then 'DEAD' else 'PENDING'"
                                    + " end,next_attempt_at=CURRENT_TIMESTAMP+least(300,power(2,least(attempts+1,8)))"
                                    + " * interval '1 second' where tenant_id=? and branch_id=? and"
                                    + " event_id=? and status<>'DELIVERED'",
                                success,
                                who.tenantId(),
                                who.branchId(),
                                event);
        if (count == 1) {
            audit(who, event, success ? "DELIVERED" : "DELIVERY_FAILED");
        }
    }

    public void replay(InventoryIdentity who, UUID event) {
        scope(who);
        if (!Set.of("OWNER", "MANAGER").contains(who.role())) {
            throw new InventoryException(403, "Only managers may replay quarantined events");
        }
        int count =
                repository
                        .jdbc()
                        .update(
                                "update inventory_receipt_outbox set"
                                    + " status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP"
                                    + " where tenant_id=? and branch_id=? and event_id=? and"
                                    + " status='DEAD'",
                                who.tenantId(),
                                who.branchId(),
                                event);
        if (count != 1) {
            if (!Boolean.TRUE.equals(repository.jdbc().queryForObject(
                    "select exists(select 1 from inventory_receipt_outbox where tenant_id=? and branch_id=? and event_id=?)",
                    Boolean.class, who.tenantId(), who.branchId(), event))) {
                throw new InventoryException(403, "Receipt event inaccessible");
            }
            throw new InventoryException(409, "Only quarantined events can be replayed");
        }
        audit(who, event, "REPLAY");
    }

    private void audit(InventoryIdentity who, UUID event, String action) {
        repository
                .jdbc()
                .update(
                        "insert into"
                            + " inventory_outbox_audit(tenant_id,branch_id,event_id,action,actor_id)"
                            + " values (?,?,?,?,?)",
                        who.tenantId(),
                        who.branchId(),
                        event,
                        action,
                        who.userId());
    }
}
