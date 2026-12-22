package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.PurchaseModels.Confirm;
import com.bf.inventory.production.PurchaseLots;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.PurchaseRepository;
import com.bf.inventory.security.InventoryIdentity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional
public class ReceiptAdjustmentService {
    public record Input(
            @NotNull UUID replacementReceiptId,
            @NotNull UUID confirmKey,
            @NotBlank @Size(max = 500) String reason,
            @NotNull UUID approvalId,
            UUID priceApprovalId,
            boolean acknowledgeWarnings) {}

    public record Adjustment(
            UUID adjustmentId,
            UUID originalReceiptId,
            UUID replacementReceiptId,
            UUID confirmKey,
            String reason) {}

    private final InventoryRepository inventory;
    private final PurchaseRepository repository;
    private final PurchaseService purchases;

    public ReceiptAdjustmentService(
            InventoryRepository inventory,
            PurchaseRepository repository,
            PurchaseService purchases) {
        this.inventory = inventory;
        this.repository = repository;
        this.purchases = purchases;
    }

    private void scope(InventoryIdentity who) {
        if (who == null
                || who.branchId() == null
                || !Set.of("OWNER", "MANAGER").contains(who.role())) {
            throw new InventoryException(403, "Manager and verified branch required");
        }
        inventory.scope(who);
    }

    public String fingerprint(
            InventoryIdentity who, UUID original, UUID replacement, String reason) {
        scope(who);
        var a = repository.get(who.tenantId(), who.branchId(), original, false);
        var b = repository.get(who.tenantId(), who.branchId(), replacement, false);
        return PurchaseService.fingerprint(
                List.of(
                        who.tenantId(),
                        who.branchId(),
                        a.receiptId(),
                        a.version(),
                        b.receiptId(),
                        b.version(),
                        b.lines(),
                        reason));
    }

    public Adjustment existing(InventoryIdentity who, UUID original, Input input) {
        scope(who);
        var rows =
                repository
                        .jdbc()
                        .query(
                                "select * from receipt_adjustments where tenant_id=? and"
                                        + " branch_id=? and original_receipt_id=?",
                                (r, n) ->
                                        new Adjustment(
                                                r.getObject("adjustment_id", UUID.class),
                                                original,
                                                r.getObject("replacement_receipt_id", UUID.class),
                                                r.getObject("confirm_key", UUID.class),
                                                r.getString("reason")),
                                who.tenantId(),
                                who.branchId(),
                                original);
        if (rows.isEmpty()) {
            return null;
        }
        var a = rows.getFirst();
        if (!a.replacementReceiptId().equals(input.replacementReceiptId())
                || !a.confirmKey().equals(input.confirmKey())
                || !a.reason().equals(input.reason())) {
            throw new InventoryException(409, "Receipt already adjusted with different content");
        }
        return a;
    }

    public Adjustment adjust(
            InventoryIdentity who,
            UUID originalId,
            Input input,
            String approvedFingerprint,
            String quoteFingerprint,
            boolean priceApproved) {
        return adjust(
                who,
                originalId,
                input,
                approvedFingerprint,
                quoteFingerprint,
                priceApproved,
                Instant.MAX,
                priceApproved ? Instant.MAX : null);
    }

    public Adjustment adjust(
            InventoryIdentity who,
            UUID originalId,
            Input input,
            String approvedFingerprint,
            String quoteFingerprint,
            boolean priceApproved,
            Instant adjustmentExpiresAt,
            Instant priceExpiresAt) {
        scope(who);
        inventory.lockBranch(who);
        var prior = existing(who, originalId, input);
        if (prior != null) {
            return prior;
        }
        if (originalId.equals(input.replacementReceiptId())) {
            throw new InventoryException(400, "Replacement must be a different draft");
        }
        var ids = new ArrayList<>(List.of(originalId, input.replacementReceiptId()));
        ids.sort(UUID::compareTo);
        ids.forEach(id -> repository.get(who.tenantId(), who.branchId(), id, true));
        prior = existing(who, originalId, input);
        if (prior != null) {
            return prior;
        }
        var original = repository.get(who.tenantId(), who.branchId(), originalId, false);
        var replacement =
                repository.get(who.tenantId(), who.branchId(), input.replacementReceiptId(), false);
        if (!original.status().equals("CONFIRMED") || !replacement.status().equals("DRAFT")) {
            throw new InventoryException(
                    409, "Adjustment requires confirmed original and draft replacement");
        }
        long restricted =
                repository
                        .jdbc()
                        .queryForObject(
                                "select count(*) from receipt_accounting_restrictions where"
                                        + " tenant_id=? and receipt_id=? and (period_locked or"
                                        + " official_invoice_id is not null)",
                                Long.class,
                                who.tenantId(),
                                originalId);
        if (restricted > 0) {
            throw new InventoryException(
                    409, "Locked period or official invoice requires separate adjustment process");
        }
        if (!fingerprint(who, originalId, replacement.receiptId(), input.reason())
                .equals(approvedFingerprint)) {
            throw new InventoryException(409, "Adjustment content changed; new approval required");
        }
        if (original.paymentMode().equals("PAID") && original.totalAmount().signum() > 0) {
            throw new InventoryException(
                    409, "Paid receipt requires financial reconciliation before adjustment");
        }
        if (original.supplierId() != null
                && !original.supplierId().equals(replacement.supplierId())) {
            throw new InventoryException(
                    409, "Supplier change requires separate financial reconciliation");
        }
        if (original.paymentMode().equals("DEBT")) {
            BigDecimal settled =
                    repository
                            .jdbc()
                            .queryForObject(
                                    "select coalesce(sum(settled_amount),0) from"
                                            + " inventory_supplier_debts where tenant_id=? and"
                                            + " receipt_id=?",
                                    BigDecimal.class,
                                    who.tenantId(),
                                    originalId);
            if (settled.signum() > 0) {
                throw new InventoryException(
                        409, "Settled supplier debt requires financial reconciliation");
            }
        }
        var ingredientIds = new TreeSet<UUID>(Comparator.comparing(UUID::toString));
        original.lines().forEach(l -> ingredientIds.add(l.ingredientId()));
        replacement.lines().forEach(l -> ingredientIds.add(l.ingredientId()));
        ingredientIds.forEach(id -> inventory.get(who.tenantId(), id, true));
        inventory.rejectHistoricalStocktakeChange(who, ingredientIds, original.confirmedAt());
        if (adjustmentExpiresAt == null || !adjustmentExpiresAt.isAfter(Instant.now())) {
            throw new InventoryException(
                    403, "Adjustment approval expired while waiting for stock locks");
        }
        // The currently implemented writers are receipts. Future outgoing writers must
        // add effective-order replay before their receipts can be corrected.
        for (UUID id : ingredientIds) {
            long unsupported =
                    repository
                            .jdbc()
                            .queryForObject(
                                    "select count(*) from stock_movements where tenant_id=? and"
                                            + " ingredient_id=? and reason not in"
                                            + " ('RECEIPT','RECEIPT_VOID')",
                                    Long.class,
                                    who.tenantId(),
                                    id);
            if (unsupported > 0) {
                throw new InventoryException(
                        409, "Outgoing history requires full valuation replay support");
            }
            long otherBranches =
                    repository
                            .jdbc()
                            .queryForObject(
                                    "select count(*) from inventory_valuation_events where"
                                            + " tenant_id=? and ingredient_id=? and active and"
                                            + " branch_id<>?",
                                    Long.class,
                                    who.tenantId(),
                                    id,
                                    who.branchId());
            if (otherBranches > 0) {
                throw new InventoryException(
                        409, "Cross-branch valuation requires a separate reconciliation process");
            }
        }
        var confirmed =
                purchases.confirm(
                        who,
                        replacement.receiptId(),
                        PurchaseService.etag(replacement),
                        new Confirm(
                                input.confirmKey(),
                                input.acknowledgeWarnings(),
                                input.priceApprovalId()),
                        quoteFingerprint,
                        priceApproved,
                        priceExpiresAt);
        UUID adjustment = UUID.randomUUID();
        repository
                .jdbc()
                .update(
                        "insert into"
                            + " receipt_adjustments(adjustment_id,tenant_id,branch_id,original_receipt_id,"
                            + "replacement_receipt_id,confirm_key,fingerprint,reason,approval_id,created_by)"
                            + " values (?,?,?,?,?,?,?,?,?,?)",
                        adjustment,
                        who.tenantId(),
                        who.branchId(),
                        originalId,
                        confirmed.receiptId(),
                        input.confirmKey(),
                        approvedFingerprint,
                        input.reason(),
                        input.approvalId(),
                        who.userId());
        for (var line : original.lines()) {
            if (line.expiryDate() != null) {
                PurchaseLots.voidLot(repository.jdbc(), who, line.lineId());
            }
            UUID reversal = UUID.randomUUID();
            repository
                    .jdbc()
                    .update(
                            "insert into"
                                + " receipt_reversal_lines(line_id,tenant_id,branch_id,adjustment_id,original_line_id)"
                                + " values (?,?,?,?,?)",
                            reversal,
                            who.tenantId(),
                            who.branchId(),
                            adjustment,
                            line.lineId());
            BigDecimal balance =
                    repository
                            .jdbc()
                            .queryForObject(
                                    "update stock_balances set quantity=quantity-? where"
                                            + " tenant_id=? and branch_id=? and ingredient_id=?"
                                            + " returning quantity",
                                    BigDecimal.class,
                                    line.baseQuantity(),
                                    who.tenantId(),
                                    who.branchId(),
                                    line.ingredientId());
            PurchaseLots.checkBalance(repository.jdbc(), who, line.ingredientId(), balance);
            BigDecimal oldCost =
                    repository
                            .jdbc()
                            .queryForObject(
                                    "select cost_at_moment from stock_movements where tenant_id=?"
                                            + " and ref_id=?",
                                    BigDecimal.class,
                                    who.tenantId(),
                                    line.lineId());
            repository
                    .jdbc()
                    .update(
                            "insert into"
                                + " stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,"
                                + "reason,ref_type,ref_id,cost_at_moment,created_by)"
                                + " values"
                                + " (?,?,?,?,?,'RECEIPT_VOID','RECEIPT_REVERSAL_LINE',?,?,?)",
                            who.tenantId(),
                            who.branchId(),
                            line.ingredientId(),
                            line.baseQuantity().negate(),
                            balance,
                            reversal,
                            oldCost,
                            who.userId());
        }
        if (original.paymentMode().equals("DEBT") && original.totalAmount().signum() > 0) {
            repository
                    .jdbc()
                    .update(
                            "insert into"
                                + " inventory_debt_adjustments(tenant_id,branch_id,adjustment_id,receipt_id,supplier_id,amount)"
                                + " values (?,?,?,?,?,?)",
                            who.tenantId(),
                            who.branchId(),
                            adjustment,
                            originalId,
                            original.supplierId(),
                            original.totalAmount().negate());
        }
        Long effective =
                repository
                        .jdbc()
                        .queryForObject(
                                "select min(coalesce(effective_order,event_id)) from"
                                        + " inventory_valuation_events where tenant_id=? and"
                                        + " receipt_id=?",
                                Long.class,
                                who.tenantId(),
                                originalId);
        repository
                .jdbc()
                .update(
                        "update inventory_valuation_events set active=false where tenant_id=? and"
                                + " receipt_id=?",
                        who.tenantId(),
                        originalId);
        repository
                .jdbc()
                .update(
                        "update inventory_valuation_events set effective_order=? where tenant_id=?"
                                + " and receipt_id=?",
                        effective,
                        who.tenantId(),
                        confirmed.receiptId());
        for (UUID ingredient : ingredientIds) {
            revalue(who, ingredient, adjustment);
        }
        return new Adjustment(
                adjustment, originalId, confirmed.receiptId(), input.confirmKey(), input.reason());
    }

    private void revalue(InventoryIdentity who, UUID ingredient, UUID adjustment) {
        record Event(UUID ref, UUID receipt, BigDecimal quantity, BigDecimal amount) {}

        var events =
                repository
                        .jdbc()
                        .query(
                                "select * from inventory_valuation_events where tenant_id=? and"
                                        + " ingredient_id=? and active order by"
                                        + " coalesce(effective_order,event_id),event_id",
                                (r, n) ->
                                        new Event(
                                                r.getObject("ref_id", UUID.class),
                                                r.getObject("receipt_id", UUID.class),
                                                r.getBigDecimal("quantity"),
                                                r.getBigDecimal("amount")),
                                who.tenantId(),
                                ingredient);
        BigDecimal quantity = BigDecimal.ZERO, amount = BigDecimal.ZERO, cost = BigDecimal.ZERO;
        for (var event : events) {
            quantity = quantity.add(event.quantity());
            amount = amount.add(event.amount());
            if (quantity.signum() <= 0) {
                throw new InventoryException(409, "Invalid valuation quantity during replay");
            }
            cost = amount.divide(quantity, 2, RoundingMode.HALF_UP);
            String refs =
                    event.receipt() == null
                            ? "m.ref_id=?"
                            : "m.ref_id in (select line_id from purchase_receipt_lines where"
                                    + " tenant_id=? and receipt_id=? and ingredient_id=?)";
            var args = new ArrayList<Object>(List.of(who.tenantId(), ingredient));
            if (event.receipt() == null) {
                args.add(event.ref());
            } else {
                args.addAll(List.of(who.tenantId(), event.receipt(), ingredient));
            }
            var movements =
                    repository
                            .jdbc()
                            .query(
                                    "select m.movement_id,m.qty_change,coalesce((select"
                                        + " a.effective_cost from inventory_valuation_adjustments a"
                                        + " where a.tenant_id=m.tenant_id and"
                                        + " a.movement_id=m.movement_id order by a.created_at"
                                        + " desc,a.adjustment_id desc limit 1),m.cost_at_moment) as"
                                        + " projected_cost from stock_movements m where"
                                        + " m.tenant_id=? and m.ingredient_id=? and "
                                            + refs,
                                    (r, n) ->
                                            new Object[] {
                                                r.getLong(1), r.getBigDecimal(2), r.getBigDecimal(3)
                                            },
                                    args.toArray());
            for (var movement : movements) {
                BigDecimal previous = (BigDecimal) movement[2];
                if (previous.compareTo(cost) != 0) {
                    repository
                            .jdbc()
                            .update(
                                    "insert into"
                                        + " inventory_valuation_adjustments(tenant_id,ingredient_id,"
                                        + "adjustment_id,movement_id,previous_cost,effective_cost,value_delta)"
                                        + " values (?,?,?,?,?,?,?)",
                                    who.tenantId(),
                                    ingredient,
                                    adjustment,
                                    movement[0],
                                    previous,
                                    cost,
                                    ((BigDecimal) movement[1]).multiply(cost.subtract(previous)));
                }
            }
        }
        repository
                .jdbc()
                .update(
                        "update ingredients set cost_quantity=?,avg_cost=?,version=version+1 where"
                                + " tenant_id=? and ingredient_id=?",
                        quantity,
                        cost,
                        who.tenantId(),
                        ingredient);
        var last =
                repository
                        .jdbc()
                        .query(
                                "select"
                                    + " e.receipt_id,sum(l.quantity*l.unit_price)/sum(l.base_quantity)"
                                    + " from inventory_valuation_events e join"
                                    + " purchase_receipt_lines l on l.tenant_id=e.tenant_id and"
                                    + " l.receipt_id=e.receipt_id and"
                                    + " l.ingredient_id=e.ingredient_id where e.tenant_id=? and"
                                    + " e.ingredient_id=? and e.active and l.unit_price>0 group by"
                                    + " e.receipt_id,e.effective_order,e.event_id order by"
                                    + " coalesce(e.effective_order,e.event_id) desc,e.event_id desc"
                                    + " limit 1",
                                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getBigDecimal(2)),
                                who.tenantId(),
                                ingredient);
        repository
                .jdbc()
                .update(
                        "delete from inventory_last_purchase_prices where tenant_id=? and"
                                + " ingredient_id=?",
                        who.tenantId(),
                        ingredient);
        if (!last.isEmpty()) {
            repository
                    .jdbc()
                    .update(
                            "insert into"
                                + " inventory_last_purchase_prices(tenant_id,ingredient_id,receipt_id,base_unit_price)"
                                + " values (?,?,?,?)",
                            who.tenantId(),
                            ingredient,
                            last.getFirst().getKey(),
                            last.getFirst().getValue());
        }
    }
}
