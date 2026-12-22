package com.bf.inventory.repository;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.PurchaseModels.Line;
import com.bf.inventory.api.PurchaseModels.Receipt;
import com.bf.inventory.api.PurchaseModels.Settings;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.math.BigDecimal;
import java.util.UUID;

@Repository
public class PurchaseRepository {
    private final JdbcTemplate jdbc;

    public PurchaseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public Receipt get(UUID tenant, UUID branch, UUID id, boolean lock) {
        var rows =
                jdbc.query(
                        "select * from purchase_receipts where tenant_id=? and branch_id=? and"
                                + " receipt_id=?"
                                + (lock ? " for update" : ""),
                        (r, n) ->
                                new Receipt(
                                        id,
                                        r.getObject("tenant_id", UUID.class),
                                        branch,
                                        r.getObject("supplier_id", UUID.class),
                                        "MANUAL",
                                        r.getString("status"),
                                        r.getString("payment_mode"),
                                        r.getString("fund"),
                                        r.getBigDecimal("total_amount"),
                                        r.getLong("version"),
                                        r.getObject("confirm_key", UUID.class),
                                        r.getObject("created_by", UUID.class),
                                        r.getTimestamp("created_at").toInstant(),
                                        r.getObject("confirmed_by", UUID.class),
                                        r.getTimestamp("confirmed_at") == null
                                                ? null
                                                : r.getTimestamp("confirmed_at").toInstant(),
                                        List.of(),
                                        "NONE",
                                        r.getObject("invoice_attachment_id") == null
                                                ? null
                                                : "/api/v1/inventory/attachments/"
                                                        + r.getObject("invoice_attachment_id"),
                                        null,
                                        null),
                        tenant,
                        branch,
                        id);
        if (rows.isEmpty()) {
            throw new InventoryException(404, "Receipt not found");
        }
        var lines =
                jdbc.query(
                        "select * from purchase_receipt_lines where tenant_id=? and receipt_id=?"
                                + " order by position",
                        (r, n) ->
                                new Line(
                                        r.getObject("line_id", UUID.class),
                                        r.getObject("ingredient_id", UUID.class),
                                        r.getString("raw_name"),
                                        r.getString("purchase_unit"),
                                        r.getBigDecimal("quantity"),
                                        r.getBigDecimal("unit_price"),
                                        r.getString("zero_price_reason"),
                                        r.getBigDecimal("conversion_factor"),
                                        r.getBigDecimal("base_quantity"),
                                        r.getBigDecimal("line_total"),
                                        r.getBigDecimal("baseline_price"),
                                        r.getBigDecimal("base_unit_price"),
                                        r.getBigDecimal("price_change_percent"),
                                        r.getString("lot_code"),
                                        r.getDate("expiry_date") == null
                                                ? null
                                                : r.getDate("expiry_date").toLocalDate()),
                        tenant,
                        id);
        var receipt = rows.getFirst();
        var statuses =
                jdbc.query(
                        "select status from inventory_receipt_outbox where tenant_id=? and"
                                + " receipt_id=?",
                        (r, n) -> r.getString(1),
                        tenant,
                        id);
        String financial =
                receipt.status().equals("DRAFT")
                        ? "NONE"
                        : receipt.totalAmount().signum() == 0
                                ? "NOT_REQUIRED"
                                : receipt.paymentMode().equals("DEBT")
                                        ? "DEBT_RECORDED"
                                        : statuses.isEmpty() ? "PENDING" : statuses.getFirst();
        var replacements =
                jdbc.query(
                        "select replacement_receipt_id from receipt_adjustments where tenant_id=?"
                                + " and original_receipt_id=?",
                        (r, n) -> r.getObject(1, UUID.class),
                        tenant,
                        id);
        var originals =
                jdbc.query(
                        "select original_receipt_id from receipt_adjustments where tenant_id=? and"
                                + " replacement_receipt_id=?",
                        (r, n) -> r.getObject(1, UUID.class),
                        tenant,
                        id);
        if (!replacements.isEmpty()) {
            financial = "ADJUSTED";
        }
        return new Receipt(
                receipt.receiptId(),
                receipt.tenantId(),
                branch,
                receipt.supplierId(),
                "MANUAL",
                receipt.status(),
                receipt.paymentMode(),
                receipt.fund(),
                receipt.totalAmount(),
                receipt.version(),
                receipt.confirmKey(),
                receipt.createdBy(),
                receipt.createdAt(),
                receipt.confirmedBy(),
                receipt.confirmedAt(),
                lines,
                financial,
                receipt.invoiceImageUrl(),
                replacements.isEmpty() ? null : replacements.getFirst(),
                originals.isEmpty() ? null : originals.getFirst());
    }

    public Settings settings(UUID tenant) {
        var rows =
                jdbc.query(
                        "select warning_percent,approval_percent from inventory_receipt_settings"
                                + " where tenant_id=?",
                        (r, n) -> new Settings(r.getBigDecimal(1), r.getBigDecimal(2)),
                        tenant);
        return rows.isEmpty()
                ? new Settings(new BigDecimal("20"), new BigDecimal("50"))
                : rows.getFirst();
    }
}
