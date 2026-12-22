package com.bf.inventory.service;

import com.bf.inventory.production.PurchaseLots;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.PurchaseModels.Confirm;
import com.bf.inventory.api.PurchaseModels.DraftInput;
import com.bf.inventory.api.PurchaseModels.Line;
import com.bf.inventory.api.PurchaseModels.LineInput;
import com.bf.inventory.api.PurchaseModels.Quote;
import com.bf.inventory.api.PurchaseModels.Receipt;
import com.bf.inventory.api.PurchaseModels.ReceiptDrawer;
import com.bf.inventory.api.PurchaseModels.ReceiptSummary;
import com.bf.inventory.api.PurchaseModels.Settings;
import com.bf.inventory.api.PurchaseModels.Supplier;
import com.bf.inventory.api.PurchaseModels.SupplierInput;
import com.bf.inventory.api.PurchaseModels.Transition;
import com.bf.inventory.api.PurchaseModels.Warning;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.PurchaseRepository;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

@Service
@Transactional
public class PurchaseService {
    private final InventoryRepository inventory;
    private final PurchaseRepository purchases;

    public PurchaseService(InventoryRepository inventory, PurchaseRepository purchases) {
        this.inventory = inventory;
        this.purchases = purchases;
    }

    private void scope(InventoryIdentity who) {
        if (who == null) {
            throw new InventoryException(401, "Identity required");
        }
        if (who.branchId() == null
                || !Set.of("OWNER", "MANAGER", "STOREKEEPER").contains(who.role())) {
            throw new InventoryException(403, "Receipt permission and branch required");
        }
        inventory.scope(who);
    }

    private void manager(InventoryIdentity who) {
        scope(who);
        if (!Set.of("OWNER", "MANAGER").contains(who.role())) {
            throw new InventoryException(403, "Manager permission required");
        }
    }

    public static String fingerprint(Object value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String etag(Receipt r) {
        return "\"" + r.receiptId() + ":" + r.version() + "\"";
    }

    private void match(Receipt r, String expected) {
        if (expected == null) {
            throw new InventoryException(428, "If-Match required");
        }
        if (!etag(r).equals(expected)) {
            throw new InventoryException(412, "Receipt changed; reload before editing");
        }
    }

    public void changeDrawer(Transition change) {
        var who =
                new InventoryIdentity(
                        change.tenantId(), change.branchId(), null, "CASHFLOW_DRAWERS");
        inventory.scope(who);
        inventory.lockBranch(who);
        ReceiptDrawers.advance(purchases.jdbc(), change);
    }

    public List<ReceiptDrawer> drawers(InventoryIdentity who) {
        scope(who);
        return ReceiptDrawers.available(purchases.jdbc(), who);
    }

    public Receipt get(InventoryIdentity who, UUID id) {
        scope(who);
        return purchases.get(who.tenantId(), who.branchId(), id, false);
    }

    public Page<ReceiptSummary> list(InventoryIdentity who, String status, int page, int size) {
        scope(who);
        if (page < 0
                || size < 1
                || size > 100
                || status != null && !Set.of("DRAFT", "CONFIRMED").contains(status)) {
            throw new InventoryException(400, "Invalid filter or pagination");
        }
        String filter =
                " where tenant_id=? and branch_id=? and (cast(? as text) is null or status=?)";
        long count =
                purchases
                        .jdbc()
                        .queryForObject(
                                "select count(*) from purchase_receipts" + filter,
                                Long.class,
                                who.tenantId(),
                                who.branchId(),
                                status,
                                status);
        var rows =
                purchases
                        .jdbc()
                        .query(
                                "select r.*,case when exists(select 1 from receipt_adjustments a"
                                    + " where a.tenant_id=r.tenant_id and"
                                    + " a.original_receipt_id=r.receipt_id) then 'ADJUSTED' when"
                                    + " r.status='DRAFT' then 'NONE' when r.total_amount=0 then"
                                    + " 'NOT_REQUIRED' when r.payment_mode='DEBT' then"
                                    + " 'DEBT_RECORDED' else coalesce((select o.status from"
                                    + " inventory_receipt_outbox o where o.tenant_id=r.tenant_id"
                                    + " and o.receipt_id=r.receipt_id),'PENDING') end as"
                                    + " financial_status from purchase_receipts r"
                                        + filter
                                        + " order by created_at desc,receipt_id desc limit ? offset"
                                        + " ?",
                                (r, n) ->
                                        new ReceiptSummary(
                                                r.getObject("receipt_id", UUID.class),
                                                r.getObject("tenant_id", UUID.class),
                                                r.getObject("branch_id", UUID.class),
                                                r.getObject("supplier_id", UUID.class),
                                                "MANUAL",
                                                r.getString("status"),
                                                r.getString("payment_mode"),
                                                r.getBigDecimal("total_amount"),
                                                r.getLong("version"),
                                                r.getTimestamp("created_at").toInstant(),
                                                r.getString("financial_status")),
                                who.tenantId(),
                                who.branchId(),
                                status,
                                status,
                                size,
                                (long) page * size);
        return new Page<>(rows, page, size, count, (count + size - 1) / size);
    }

    public Supplier supplier(InventoryIdentity who, SupplierInput input) {
        manager(who);
        UUID id = UUID.randomUUID();
        purchases
                .jdbc()
                .update(
                        "insert into inventory_suppliers(supplier_id,tenant_id,name,phone,tax_code)"
                            + " values (?,?,?,?,?)",
                        id,
                        who.tenantId(),
                        input.name().trim(),
                        input.phone(),
                        input.taxCode());
        return new Supplier(id, input.name().trim(), input.phone(), input.taxCode(), true);
    }

    public Page<Supplier> suppliers(InventoryIdentity who, int page, int size) {
        scope(who);
        if (page < 0 || size < 1 || size > 100) {
            throw new InventoryException(400, "Invalid supplier pagination");
        }
        long count =
                purchases
                        .jdbc()
                        .queryForObject(
                                "select count(*) from inventory_suppliers where tenant_id=? and"
                                    + " is_active",
                                Long.class,
                                who.tenantId());
        var rows =
                purchases
                        .jdbc()
                        .query(
                                "select * from inventory_suppliers where tenant_id=? and is_active"
                                    + " order by name,supplier_id limit ? offset ?",
                                (r, n) ->
                                        new Supplier(
                                                r.getObject("supplier_id", UUID.class),
                                                r.getString("name"),
                                                r.getString("phone"),
                                                r.getString("tax_code"),
                                                r.getBoolean("is_active")),
                                who.tenantId(),
                                size,
                                (long) page * size);
        return new Page<>(rows, page, size, count, (count + size - 1) / size);
    }

    public record Settlement(UUID requestId, BigDecimal amount, String fund, UUID shiftId) {}

    public record SupplierPayment(
            UUID paymentId, UUID requestId, UUID supplierId, UUID actorId, BigDecimal amount,
            String fund, UUID shiftId, String status, Instant createdAt) {}

    private void paymentScope(InventoryIdentity who) {
        scope(who);
        if (who.userId() == null || !Set.of("OWNER", "STOREKEEPER").contains(who.role())) {
            throw new InventoryException(403, "Supplier payment permission required");
        }
    }

    public List<SupplierPayment> payments(InventoryIdentity who, UUID supplierId) {
        paymentScope(who);
        return findPayments(who, supplierId, null);
    }

    private List<SupplierPayment> findPayments(InventoryIdentity who, UUID supplier, UUID request) {
        return purchases.jdbc().query(
                """
                SELECT p.*,o.amount,o.fund,o.shift_id,o.status,o.created_at
                FROM inventory_supplier_payments p JOIN inventory_receipt_outbox o
                  USING (tenant_id,branch_id,payment_id)
                WHERE p.tenant_id=? AND p.branch_id=?
                """ + (request == null ? " AND p.supplier_id=? ORDER BY o.created_at DESC LIMIT 50"
                        : " AND p.request_id=?"),
                (r, n) -> new SupplierPayment(
                        r.getObject("payment_id", UUID.class), r.getObject("request_id", UUID.class),
                        r.getObject("supplier_id", UUID.class), r.getObject("actor_id", UUID.class),
                        r.getBigDecimal("amount"), r.getString("fund"), r.getObject("shift_id", UUID.class),
                        r.getString("status"), r.getTimestamp("created_at").toInstant()),
                who.tenantId(), who.branchId(), request == null ? supplier : request);
    }

    public SupplierPayment settle(InventoryIdentity who, UUID supplier, Settlement input) {
        paymentScope(who);
        if (input == null || input.requestId() == null || input.amount() == null
                || input.amount().signum() <= 0 || input.amount().stripTrailingZeros().scale() > 0
                || input.amount().compareTo(BigDecimal.TEN.pow(14)) >= 0
                || input.fund() == null || !Set.of("BANK", "CASH").contains(input.fund())) {
            throw new InventoryException(400, "Invalid payment");
        }
        inventory.lockBranch(who);
        var prior = findPayments(who, null, input.requestId());
        if (!prior.isEmpty()) {
            var old = prior.getFirst();
            if (!old.supplierId().equals(supplier) || !old.actorId().equals(who.userId())
                    || !old.fund().equals(input.fund()) || old.amount().compareTo(input.amount()) != 0
                    || !Objects.equals(old.shiftId(), input.shiftId())) {
                throw new InventoryException(409, "Payment differs from original request");
            }
            return old;
        }
        if (debt(who, supplier).payableBalance().compareTo(input.amount()) < 0) {
            throw new InventoryException(409, "Số tiền vượt dư nợ hiện tại. Hãy tải lại công nợ.");
        }
        var sql = purchases.jdbc();
        ReceiptDrawers.requireSelection(sql, who, input.shiftId(), "CASH".equals(input.fund()));
        UUID payment = UUID.randomUUID();
        sql.update(
                """
                INSERT INTO inventory_supplier_payments
                (payment_id,tenant_id,branch_id,supplier_id,actor_id,request_id) VALUES (?,?,?,?,?,?)
                """, payment, who.tenantId(), who.branchId(), supplier, who.userId(), input.requestId());
        allocate(who, supplier, payment, input.amount());
        sql.update(
                """
                INSERT INTO inventory_receipt_outbox
                (event_id,tenant_id,branch_id,payment_id,fund,amount,shift_id) VALUES (?,?,?,?,?,?,?)
                """, UUID.randomUUID(), who.tenantId(), who.branchId(), payment,
                input.fund(), input.amount(), input.shiftId());
        return findPayments(who, null, input.requestId()).getFirst();
    }

    private record Due(UUID receipt, BigDecimal amount) {}

    private void allocate(InventoryIdentity who, UUID supplier, UUID payment, BigDecimal amount) {
        var sql = purchases.jdbc();
        var rows = sql.query(
                """
                SELECT receipt_id,amount-settled_amount FROM inventory_supplier_debts d
                WHERE tenant_id=? AND branch_id=? AND supplier_id=? AND amount>settled_amount
                AND NOT EXISTS (SELECT 1 FROM inventory_debt_adjustments a
                    WHERE a.tenant_id=d.tenant_id AND a.branch_id=d.branch_id AND a.receipt_id=d.receipt_id)
                ORDER BY created_at,receipt_id FOR UPDATE
                """, (r, n) -> new Due(r.getObject(1, UUID.class), r.getBigDecimal(2)),
                who.tenantId(), who.branchId(), supplier);
        BigDecimal remaining = amount;
        for (var row : rows) {
            BigDecimal applied = remaining.min(row.amount());
            int changed = sql.update(
                    """
                    UPDATE inventory_supplier_debts SET settled_amount=settled_amount+?
                    WHERE tenant_id=? AND branch_id=? AND supplier_id=? AND receipt_id=?
                    """, applied, who.tenantId(), who.branchId(), supplier, row.receipt());
            if (changed != 1) {
                throw new InventoryException(409, "Debt changed");
            }
            sql.update(
                    """
                    INSERT INTO inventory_payment_allocations
                    (tenant_id,branch_id,payment_id,receipt_id,amount) VALUES (?,?,?,?,?)
                    """, who.tenantId(), who.branchId(), payment, row.receipt(), applied);
            remaining = remaining.subtract(applied);
            if (remaining.signum() == 0) {
                return;
            }
        }
        throw new InventoryException(409, "Debt reconciliation required");
    }

    public record SupplierDebt(UUID supplierId, UUID branchId, BigDecimal payableBalance) {}

    public SupplierDebt debt(InventoryIdentity who, UUID supplierId) {
        scope(who);
        long exists =
                purchases
                        .jdbc()
                        .queryForObject(
                                "select count(*) from inventory_suppliers where tenant_id=? and"
                                    + " supplier_id=?",
                                Long.class,
                                who.tenantId(),
                                supplierId);
        if (exists != 1) {
            throw new InventoryException(404, "Supplier not found");
        }
        BigDecimal balance =
                purchases
                        .jdbc()
                        .queryForObject(
                                "select coalesce((select sum(amount-settled_amount) from"
                                    + " inventory_supplier_debts where tenant_id=? and branch_id=?"
                                    + " and supplier_id=?),0)+coalesce((select sum(amount) from"
                                    + " inventory_debt_adjustments where tenant_id=? and"
                                    + " branch_id=? and supplier_id=?),0)",
                                BigDecimal.class,
                                who.tenantId(),
                                who.branchId(),
                                supplierId,
                                who.tenantId(),
                                who.branchId(),
                                supplierId);
        return new SupplierDebt(supplierId, who.branchId(), balance);
    }

    public Settings settings(InventoryIdentity who) {
        scope(who);
        return purchases.settings(who.tenantId());
    }

    public Settings settings(InventoryIdentity who, Settings input) {
        manager(who);
        if (input.approvalPercent().compareTo(input.warningPercent()) <= 0) {
            throw new InventoryException(400, "Approval threshold must exceed warning threshold");
        }
        purchases
                .jdbc()
                .update(
                        "insert into"
                            + " inventory_receipt_settings(tenant_id,warning_percent,approval_percent)"
                            + " values (?,?,?) on conflict(tenant_id) do update set"
                            + " warning_percent=excluded.warning_percent,"
                            + "approval_percent=excluded.approval_percent,version=inventory_receipt_settings.version+1",
                        who.tenantId(),
                        input.warningPercent(),
                        input.approvalPercent());
        return input;
    }

    private void validate(InventoryIdentity who, DraftInput input) {
        if (input.invoiceImageUrl() != null) {
            attachment(who, input.invoiceImageUrl());
        }
        if (input.supplierId() != null) {
            long found =
                    purchases
                            .jdbc()
                            .queryForObject(
                                    "select count(*) from inventory_suppliers where tenant_id=? and"
                                        + " supplier_id=? and is_active",
                                    Long.class,
                                    who.tenantId(),
                                    input.supplierId());
            if (found != 1) {
                throw new InventoryException(400, "Supplier not found in current tenant");
            }
        }
        if (input.paymentMode().equals("DEBT") && input.supplierId() == null) {
            throw new InventoryException(400, "Debt requires a supplier");
        }
        for (var line : input.lines()) {
            var ingredient = inventory.get(who.tenantId(), line.ingredientId(), false);
            if ("SEMI_FINISHED".equals(ingredient.kind())) {
                throw new InventoryException(
                        409,
                        "Receive semi-finished goods through production lots, not untracked"
                            + " purchase receipts");
            }
            if (!ingredient.isActive()) {
                throw new InventoryException(409, "Inactive ingredient cannot be selected");
            }
            if (line.unitPrice().signum() == 0
                    && (line.zeroPriceReason() == null || line.zeroPriceReason().isBlank())) {
                throw new InventoryException(400, "Zero-price line requires a reason");
            }
        }
    }

    private UUID attachment(InventoryIdentity who, String url) {
        if (url == null) {
            return null;
        }
        String prefix = "/api/v1/inventory/attachments/";
        if (!url.startsWith(prefix)) {
            throw new InventoryException(400, "Use an uploaded tenant attachment URL");
        }
        UUID id;
        try {
            id = UUID.fromString(url.substring(prefix.length()));
        } catch (IllegalArgumentException e) {
            throw new InventoryException(400, "Invalid attachment URL");
        }
        long count =
                purchases
                        .jdbc()
                        .queryForObject(
                                "select count(*) from receipt_attachments where tenant_id=? and"
                                    + " branch_id=? and attachment_id=?",
                                Long.class,
                                who.tenantId(),
                                who.branchId(),
                                id);
        if (count != 1) {
            throw new InventoryException(404, "Attachment not found");
        }
        return id;
    }

    public Receipt create(InventoryIdentity who, UUID key, DraftInput input) {
        scope(who);
        String hash =
                fingerprint(
                        Arrays.asList(
                                input.supplierId(),
                                input.paymentMode(),
                                input.fund(),
                                input.invoiceImageUrl(),
                                input.lines().stream()
                                        .map(
                                                l ->
                                                        Arrays.asList(
                                                                l.ingredientId(),
                                                                l.rawName().trim(),
                                                                l.purchaseUnit().trim(),
                                                                l.quantity()
                                                                        .stripTrailingZeros()
                                                                        .toPlainString(),
                                                                l.unitPrice()
                                                                        .stripTrailingZeros()
                                                                        .toPlainString(),
                                                                l.lotCode() == null && l.expiryDate() == null
                                                                        ? l.zeroPriceReason()
                                                                        : fingerprint(Arrays.asList(
                                                                                l.zeroPriceReason(),
                                                                                l.lotCode(), l.expiryDate()))))
                                        .toList()));
        purchases
                .jdbc()
                .queryForObject(
                        "select pg_advisory_xact_lock(hashtextextended(?,0))",
                        Object.class,
                        who.tenantId() + ":" + who.branchId() + ":" + key);
        var prior =
                purchases
                        .jdbc()
                        .query(
                                "select receipt_id,create_fingerprint from purchase_receipts where"
                                    + " tenant_id=? and branch_id=? and create_key=?",
                                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getString(2)),
                                who.tenantId(),
                                who.branchId(),
                                key);
        if (!prior.isEmpty()) {
            if (!prior.getFirst().getValue().equals(hash)) {
                throw new InventoryException(409, "Create key reused with different content");
            }
            return purchases.get(who.tenantId(), who.branchId(), prior.getFirst().getKey(), false);
        }
        validate(who, input);
        UUID id = UUID.randomUUID();
        purchases
                .jdbc()
                .update(
                        "insert into"
                            + " purchase_receipts(receipt_id,tenant_id,branch_id,supplier_id,payment_mode,fund,"
                            + "create_key,create_fingerprint,created_by)"
                            + " values (?,?,?,?,?,?,?,?,?)",
                        id,
                        who.tenantId(),
                        who.branchId(),
                        input.supplierId(),
                        input.paymentMode(),
                        input.fund(),
                        key,
                        hash,
                        who.userId());
        purchases
                .jdbc()
                .update(
                        "update purchase_receipts set invoice_attachment_id=? where tenant_id=? and"
                            + " receipt_id=?",
                        attachment(who, input.invoiceImageUrl()),
                        who.tenantId(),
                        id);
        writeLines(who, id, input.lines());
        return purchases.get(who.tenantId(), who.branchId(), id, false);
    }

    private void writeLines(InventoryIdentity who, UUID id, List<LineInput> lines) {
        for (int i = 0; i < lines.size(); i++) {
            var l = lines.get(i);
            if ((l.lotCode() == null) != (l.expiryDate() == null)
                    || (l.lotCode() != null && (l.lotCode().isBlank() || l.lotCode().length() > 80))) {
                throw new InventoryException(400, "Nhập cả mã lô và hạn sử dụng.");
            }
            purchases
                    .jdbc()
                    .update(
                            "insert into"
                                + " purchase_receipt_lines(line_id,tenant_id,branch_id,receipt_id,position,"
                                + "ingredient_id,raw_name,purchase_unit,quantity,unit_price,zero_price_reason,lot_code,expiry_date)"
                                + " values (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                            UUID.randomUUID(),
                            who.tenantId(),
                            who.branchId(),
                            id,
                            i,
                            l.ingredientId(),
                            l.rawName().trim(),
                            l.purchaseUnit().trim(),
                            l.quantity(),
                            l.unitPrice(),
                            l.zeroPriceReason(), l.lotCode() == null ? null : l.lotCode().strip(), l.expiryDate());
        }
    }

    public Receipt replace(InventoryIdentity who, UUID id, String expected, DraftInput input) {
        scope(who);
        var receipt = purchases.get(who.tenantId(), who.branchId(), id, true);
        match(receipt, expected);
        if (!receipt.status().equals("DRAFT")) {
            throw new InventoryException(409, "Confirmed receipt cannot be edited");
        }
        validate(who, input);
        purchases
                .jdbc()
                .update(
                        "delete from purchase_receipt_lines where tenant_id=? and receipt_id=?",
                        who.tenantId(),
                        id);
        purchases
                .jdbc()
                .update(
                        "update purchase_receipts set"
                            + " supplier_id=?,payment_mode=?,fund=?,version=version+1 where"
                            + " tenant_id=? and receipt_id=?",
                        input.supplierId(),
                        input.paymentMode(),
                        input.fund(),
                        who.tenantId(),
                        id);
        purchases
                .jdbc()
                .update(
                        "update purchase_receipts set invoice_attachment_id=? where tenant_id=? and"
                            + " receipt_id=?",
                        attachment(who, input.invoiceImageUrl()),
                        who.tenantId(),
                        id);
        writeLines(who, id, input.lines());
        return purchases.get(who.tenantId(), who.branchId(), id, false);
    }

    public Receipt copy(InventoryIdentity who, UUID id, UUID key) {
        var old = get(who, id);
        return create(
                who,
                key,
                new DraftInput(
                        old.supplierId(),
                        old.paymentMode(),
                        old.fund(),
                        old.lines().stream()
                                .map(
                                        l ->
                                                new LineInput(
                                                        l.ingredientId(),
                                                        l.rawName(),
                                                        l.purchaseUnit(),
                                                        l.quantity(),
                                                        l.unitPrice(),
                                                        l.zeroPriceReason()))
                                .toList()));
    }

    private record Resolved(Line line, BigDecimal factor, BigDecimal quantity, BigDecimal amount) {}

    private record Group(
            UUID ingredient,
            BigDecimal quantity,
            BigDecimal amount,
            BigDecimal positiveQuantity,
            BigDecimal positiveAmount) {}

    private List<Resolved> resolve(InventoryIdentity who, Receipt receipt, boolean locks) {
        if (receipt.lines().isEmpty()) {
            throw new InventoryException(400, "At least one line required to confirm");
        }
        var ingredients = new TreeMap<UUID, Ingredient>();
        receipt.lines().stream()
                .map(Line::ingredientId)
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(id -> ingredients.put(id, inventory.get(who.tenantId(), id, locks)));
        var result = new ArrayList<Resolved>();
        for (var l : receipt.lines()) {
            var ingredient = ingredients.get(l.ingredientId());
            if (!ingredient.isActive()) {
                throw new InventoryException(409, "Inactive ingredient cannot be received");
            }
            BigDecimal factor =
                    l.purchaseUnit().equalsIgnoreCase(ingredient.baseUnit())
                            ? BigDecimal.ONE
                            : ingredient.units().stream()
                                    .filter(u -> u.unitName().equalsIgnoreCase(l.purchaseUnit()))
                                    .findFirst()
                                    .orElseThrow(
                                            () ->
                                                    new InventoryException(
                                                            400, "Unknown purchase unit"))
                                    .factorToBase();
            if (factor.precision() - factor.scale() > 8) {
                throw new InventoryException(400, "Conversion factor exceeds receipt precision");
            }
            BigDecimal quantity = l.quantity().multiply(factor);
            try {
                quantity = quantity.setScale(3, RoundingMode.UNNECESSARY);
            } catch (ArithmeticException e) {
                throw new InventoryException(
                        400, "Base quantity requires more than three decimal places");
            }
            if (quantity.precision() > 12) {
                throw new InventoryException(400, "Base quantity overflow");
            }
            BigDecimal amount = l.quantity().multiply(l.unitPrice());
            result.add(new Resolved(l, factor, quantity, amount));
        }
        return result;
    }

    private List<Group> groups(List<Resolved> lines) {
        var grouped = new TreeMap<UUID, List<Resolved>>();
        for (var l : lines) {
            grouped.computeIfAbsent(l.line().ingredientId(), id -> new ArrayList<>()).add(l);
        }
        return grouped.entrySet().stream()
                .map(
                        e -> {
                            BigDecimal q = BigDecimal.ZERO,
                                    a = BigDecimal.ZERO,
                                    pq = BigDecimal.ZERO,
                                    pa = BigDecimal.ZERO;
                            for (var l : e.getValue()) {
                                q = q.add(l.quantity());
                                a = a.add(l.amount());
                                if (l.amount().signum() > 0) {
                                    pq = pq.add(l.quantity());
                                    pa = pa.add(l.amount());
                                }
                            }
                            return new Group(e.getKey(), q, a, pq, pa);
                        })
                .toList();
    }

    private Quote quote(InventoryIdentity who, Receipt receipt, List<Resolved> resolved) {
        var settings = purchases.settings(who.tenantId());
        var warnings = new ArrayList<Warning>();
        var baseline = new TreeMap<UUID, BigDecimal>();
        for (var group : groups(resolved)) {
            var prior =
                    purchases
                            .jdbc()
                            .query(
                                    "select base_unit_price from inventory_last_purchase_prices"
                                        + " where tenant_id=? and ingredient_id=?",
                                    (r, n) -> r.getBigDecimal(1),
                                    who.tenantId(),
                                    group.ingredient());
            if (prior.isEmpty() || group.positiveQuantity().signum() == 0) {
                continue;
            }
            BigDecimal old = prior.getFirst(),
                    price =
                            group.positiveAmount()
                                    .divide(group.positiveQuantity(), 8, RoundingMode.HALF_UP);
            baseline.put(group.ingredient(), old);
            BigDecimal delta =
                    group.positiveAmount()
                            .subtract(old.multiply(group.positiveQuantity()))
                            .abs()
                            .multiply(new BigDecimal("100"));
            BigDecimal denominator = old.multiply(group.positiveQuantity());
            BigDecimal pct = delta.divide(denominator, 8, RoundingMode.HALF_UP);
            if (delta.compareTo(denominator.multiply(settings.warningPercent())) > 0) {
                warnings.add(
                        new Warning(
                                group.ingredient(),
                                old,
                                price,
                                pct,
                                delta.compareTo(denominator.multiply(settings.approvalPercent()))
                                        > 0));
            }
        }
        String hash =
                fingerprint(
                        List.of(
                                who.tenantId(),
                                who.branchId(),
                                receipt.receiptId(),
                                receipt.version(),
                                settings,
                                resolved,
                                baseline));
        return new Quote(receipt.receiptId(), receipt.version(), hash, settings, warnings);
    }

    public Quote quote(InventoryIdentity who, UUID id) {
        scope(who);
        var receipt = purchases.get(who.tenantId(), who.branchId(), id, false);
        return quote(who, receipt, resolve(who, receipt, false));
    }

    public Receipt confirm(
            InventoryIdentity who,
            UUID id,
            String expected,
            Confirm request,
            String preparedFingerprint,
            boolean approved) {
        return confirm(
                who,
                id,
                expected,
                request,
                preparedFingerprint,
                approved,
                approved ? Instant.MAX : null);
    }

    public Receipt confirm(
            InventoryIdentity who,
            UUID id,
            String expected,
            Confirm request,
            String preparedFingerprint,
            boolean approved,
            Instant approvalExpiresAt) {
        scope(who);
        inventory.lockBranch(who);
        var receipt = purchases.get(who.tenantId(), who.branchId(), id, true);
        if (receipt.status().equals("CONFIRMED")) {
            if (!request.confirmKey().equals(receipt.confirmKey())) {
                throw new InventoryException(409, "Receipt already confirmed with another key");
            }
            ReceiptDrawers.verifyReplay(purchases.jdbc(), who, id, request.shiftId());
            return receipt;
        }
        match(receipt, expected);
        var resolved = resolve(who, receipt, true);
        var quote = quote(who, receipt, resolved);
        if (!quote.fingerprint().equals(preparedFingerprint)) {
            throw new InventoryException(
                    409, "Price baseline or receipt changed; request a new quote/approval");
        }
        if (!quote.warnings().isEmpty() && !request.acknowledgeWarnings()) {
            throw new InventoryException(409, "Price warnings require acknowledgement");
        }
        if (quote.warnings().stream().anyMatch(Warning::approvalRequired) && !approved) {
            throw new InventoryException(403, "Manager PIN approval required");
        }
        if (quote.warnings().stream().anyMatch(Warning::approvalRequired)
                && (approvalExpiresAt == null || !approvalExpiresAt.isAfter(Instant.now()))) {
            throw new InventoryException(
                    403, "Manager approval expired while waiting for stock locks");
        }
        BigDecimal total =
                resolved.stream()
                        .map(l -> l.amount().setScale(0, RoundingMode.HALF_UP))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.precision() > 14) {
            throw new InventoryException(400, "Receipt amount overflow");
        }
        if (receipt.paymentMode().equals("PAID") && total.signum() > 0 && receipt.fund() == null) {
            throw new InventoryException(400, "Paid receipt requires CASH or BANK fund");
        }
        ReceiptDrawers.requireSelection(
                purchases.jdbc(),
                who,
                request.shiftId(),
                total.signum() > 0
                        && "PAID".equals(receipt.paymentMode())
                        && "CASH".equals(receipt.fund()));
        for (var group : groups(resolved)) {
            var ingredient = inventory.get(who.tenantId(), group.ingredient(), false);
            BigDecimal oldQuantity =
                    purchases
                            .jdbc()
                            .queryForObject(
                                    "select cost_quantity from ingredients where tenant_id=? and"
                                        + " ingredient_id=?",
                                    BigDecimal.class,
                                    who.tenantId(),
                                    group.ingredient());
            ReceiptValuation.baseline(
                    purchases.jdbc(),
                    who.tenantId(),
                    group.ingredient(),
                    oldQuantity,
                    ingredient.avgCost());
            ReceiptValuation.record(
                    purchases.jdbc(),
                    who.tenantId(),
                    group.ingredient(),
                    id,
                    id,
                    group.quantity(),
                    group.amount());
            BigDecimal cost =
                    purchases
                            .jdbc()
                            .queryForObject(
                                    "select round(sum(amount)/sum(quantity),2) from"
                                        + " inventory_valuation_events where tenant_id=? and"
                                        + " ingredient_id=? and active",
                                    BigDecimal.class,
                                    who.tenantId(),
                                    group.ingredient());
            purchases
                    .jdbc()
                    .update(
                            "update ingredients set"
                                + " cost_quantity=cost_quantity+?,avg_cost=?,version=version+1"
                                + " where tenant_id=? and ingredient_id=?",
                            group.quantity(),
                            cost,
                            who.tenantId(),
                            group.ingredient());
            if (group.positiveQuantity().signum() > 0) {
                purchases
                        .jdbc()
                        .update(
                                "insert into"
                                    + " inventory_last_purchase_prices(tenant_id,ingredient_id,receipt_id,base_unit_price)"
                                    + " values (?,?,?,?) on conflict(tenant_id,ingredient_id) do"
                                    + " update set"
                                    + " receipt_id=excluded.receipt_id,base_unit_price=excluded.base_unit_price",
                                who.tenantId(),
                                group.ingredient(),
                                id,
                                group.positiveAmount()
                                        .divide(group.positiveQuantity(), 8, RoundingMode.HALF_UP));
            }
            purchases
                    .jdbc()
                    .update(
                            "insert into stock_balances(tenant_id,branch_id,ingredient_id,quantity)"
                                + " values (?,?,?,0) on conflict do nothing",
                            who.tenantId(),
                            who.branchId(),
                            group.ingredient());
            for (var l :
                    resolved.stream()
                            .filter(r -> r.line().ingredientId().equals(group.ingredient()))
                            .toList()) {
                BigDecimal balance =
                        purchases
                                .jdbc()
                                .queryForObject(
                                        "update stock_balances set quantity=quantity+? where"
                                            + " tenant_id=? and branch_id=? and ingredient_id=?"
                                            + " returning quantity",
                                        BigDecimal.class,
                                        l.quantity(),
                                        who.tenantId(),
                                        who.branchId(),
                                        group.ingredient());
                purchases
                        .jdbc()
                        .update(
                                "insert into"
                                    + " stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,reason,"
                                    + "ref_type,ref_id,cost_at_moment,created_by)"
                                    + " values (?,?,?,?,?,'RECEIPT','PURCHASE_RECEIPT_LINE',?,?,?)",
                                who.tenantId(),
                                who.branchId(),
                                group.ingredient(),
                                l.quantity(),
                                balance,
                                l.line().lineId(),
                                cost,
                                who.userId());
                if (l.line().expiryDate() != null) {
                    purchases.jdbc().update("""
                            insert into purchase_lots(tenant_id,branch_id,ingredient_id,lot_id,lot_code,
                                expires_at,received,remaining)
                            values(?,?,?,?,?,(?::date+1)::timestamp at time zone 'Asia/Ho_Chi_Minh',?,?)
                            """, who.tenantId(), who.branchId(), group.ingredient(), l.line().lineId(),
                            l.line().lotCode(), l.line().expiryDate(), l.quantity(), l.quantity());
                    PurchaseLots.checkBalance(purchases.jdbc(), who, group.ingredient(), balance);
                }
                var warning =
                        quote.warnings().stream()
                                .filter(w -> w.ingredientId().equals(group.ingredient()))
                                .findFirst();
                purchases
                        .jdbc()
                        .update(
                                "update purchase_receipt_lines set"
                                    + " conversion_factor=?,base_quantity=?,line_total=?,base_unit_price=?,"
                                    + "baseline_price=?,price_change_percent=?"
                                    + " where tenant_id=? and line_id=?",
                                l.factor(),
                                l.quantity(),
                                l.amount().setScale(0, RoundingMode.HALF_UP),
                                l.line().unitPrice().divide(l.factor(), 8, RoundingMode.HALF_UP),
                                warning.map(Warning::baselinePrice).orElse(null),
                                warning.map(Warning::changePercent).orElse(null),
                                who.tenantId(),
                                l.line().lineId());
            }
        }
        if (total.signum() > 0) {
            if (receipt.paymentMode().equals("DEBT")) {
                purchases
                        .jdbc()
                        .update(
                                "insert into"
                                    + " inventory_supplier_debts(tenant_id,branch_id,receipt_id,supplier_id,amount)"
                                    + " values (?,?,?,?,?)",
                                who.tenantId(),
                                who.branchId(),
                                id,
                                receipt.supplierId(),
                                total);
            } else {
                purchases
                        .jdbc()
                        .update(
                                "insert into"
                                    + " inventory_receipt_outbox(event_id,tenant_id,branch_id,receipt_id,fund,amount,shift_id)"
                                    + " values (?,?,?,?,?,?,?)",
                                UUID.randomUUID(),
                                who.tenantId(),
                                who.branchId(),
                                id,
                                receipt.fund(),
                                total,
                                request.shiftId());
            }
        }
        purchases
                .jdbc()
                .update(
                        "update purchase_receipts set"
                            + " status='CONFIRMED',confirm_key=?,total_amount=?,confirmed_by=?,"
                            + "confirmed_at=CURRENT_TIMESTAMP,confirmed_seq=nextval('purchase_confirmation_seq'),"
                            + "warning_acknowledged=?,approval_id=?,warning_percent=?,approval_percent=?,"
                            + "version=version+1"
                            + " where tenant_id=? and receipt_id=?",
                        request.confirmKey(),
                        total,
                        who.userId(),
                        request.acknowledgeWarnings(),
                        request.approvalId(),
                        quote.settings().warningPercent(),
                        quote.settings().approvalPercent(),
                        who.tenantId(),
                        id);
        return purchases.get(who.tenantId(), who.branchId(), id, false);
    }
}
