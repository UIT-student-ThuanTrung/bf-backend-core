package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.PurchaseModels.Phase;
import com.bf.inventory.api.PurchaseModels.ReceiptDrawer;
import com.bf.inventory.api.PurchaseModels.Transition;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Confirmation already owns the branch lock. No remote calls in the stock transaction. */
final class ReceiptDrawers {
    private ReceiptDrawers() {}

    static void advance(JdbcTemplate sql, Transition change) {
        var tenant = change.tenantId();
        var branch = change.branchId();
        var shift = change.shiftId();
        var old =
                sql
                        .query(
                                """
                                SELECT label,phase FROM inventory_receipt_drawers WHERE tenant_id=? AND branch_id=? AND shift_id=?
                                """,
                                (rs, n) ->
                                        new Transition(
                                                tenant,
                                                branch,
                                                shift,
                                                rs.getString(1),
                                                Phase.valueOf(rs.getString(2))),
                                tenant,
                                branch,
                                shift)
                        .stream()
                        .findFirst();
        if (old.isPresent() && old.get().equals(change)) {
            return;
        }
        if (old.isPresent() && !old.get().label().equals(change.label())) {
            throw new InventoryException(409, "Drawer identity conflict");
        }
        Phase prior = old.map(Transition::phase).orElse(null);
        Phase next = change.phase();
        boolean valid = switch (next) {
            case PREPARING -> prior == null;
            case OPEN -> prior == Phase.PREPARING;
            case FROZEN -> prior == Phase.OPEN;
            case LOCKED -> prior == Phase.FROZEN;
        };
        if (!valid) {
            throw new InventoryException(409, "Stale drawer transition");
        }
        if ((next == Phase.PREPARING || next == Phase.FROZEN)
                && Boolean.TRUE.equals(
                        sql.queryForObject(
                                """
                                SELECT EXISTS(SELECT 1 FROM inventory_receipt_outbox
                                 WHERE tenant_id=? AND branch_id=? AND fund='CASH' AND status<>'DELIVERED'
                                   AND (shift_id IS NULL OR shift_id=?))
                                """,
                                Boolean.class,
                                tenant,
                                branch,
                                shift))) {
            throw new InventoryException(409, "Outstanding cash receipt delivery");
        }
        if (prior == null) {
            sql.update(
                    """
                    INSERT INTO inventory_receipt_drawers(tenant_id,branch_id,shift_id,label,phase)
                    VALUES(?,?,?,?,?)
                    """,
                    tenant,
                    branch,
                    shift,
                    change.label(),
                    next.name());
        } else {
            sql.update(
                    """
                    UPDATE inventory_receipt_drawers SET phase=? WHERE tenant_id=? AND branch_id=? AND shift_id=?
                    """,
                    next.name(),
                    tenant,
                    branch,
                    shift);
        }
    }

    static List<ReceiptDrawer> available(JdbcTemplate sql, InventoryIdentity who) {
        return sql.query(
                """
                SELECT shift_id,label FROM inventory_receipt_drawers
                WHERE tenant_id=? AND branch_id=? AND phase='OPEN' ORDER BY label,shift_id
                """,
                (rs, n) -> new ReceiptDrawer(rs.getObject(1, UUID.class), rs.getString(2)),
                who.tenantId(),
                who.branchId());
    }

    static void requireSelection(
            JdbcTemplate sql, InventoryIdentity who, UUID choice, boolean cash) {
        if (!cash) {
            if (choice != null) {
                throw new InventoryException(400, "Only positive CASH expenses use a drawer");
            }
            return;
        }
        if (choice != null) {
            if (available(sql, who).stream().noneMatch(d -> choice.equals(d.shiftId()))) {
                throw new InventoryException(409, "Selected drawer is unavailable");
            }
        } else if (Boolean.TRUE.equals(
                sql.queryForObject(
                        """
                        SELECT EXISTS(SELECT 1 FROM inventory_receipt_drawers
                        WHERE tenant_id=? AND branch_id=? AND phase <> 'LOCKED')
                        """,
                        Boolean.class,
                        who.tenantId(),
                        who.branchId()))) {
            throw new InventoryException(409, "Select an OPEN cash drawer before confirming");
        }
    }

    static void verifyReplay(JdbcTemplate sql, InventoryIdentity who, UUID receipt, UUID choice) {
        var stored =
                sql.query(
                        """
                        SELECT shift_id FROM inventory_receipt_outbox
                        WHERE tenant_id=? AND branch_id=? AND receipt_id=?
                        """,
                        (rs, n) -> rs.getObject(1, UUID.class),
                        who.tenantId(),
                        who.branchId(),
                        receipt);
        if (!Objects.equals(choice, stored.isEmpty() ? null : stored.getFirst())) {
            throw new InventoryException(409, "Receipt drawer differs from original confirmation");
        }
    }
}
