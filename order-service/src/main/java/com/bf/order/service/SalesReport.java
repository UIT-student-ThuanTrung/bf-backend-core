package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.OrderFailure;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@Service
public class SalesReport {
    private final OrderTransactionExecutor transactions;

    public SalesReport(OrderTransactionExecutor transactions) {
        this.transactions = transactions;
    }

    public record SalesRow(String dimension, String label, String detail, long units, BigDecimal amount) {}

    public record SalesSummary(UUID tenantId, UUID branchId, List<SalesRow> rows) {}

    // Use the same completed receipts as OrderShiftSeal. Aggregate payments before joining items.
    private static final String REPORT = """
            WITH limits AS (
              SELECT ?::uuid tenant_id, ?::uuid branch_id, ?::timestamptz start_at, ?::timestamptz end_at
            ), sales AS (
              SELECT o.tenant_id,o.branch_id,o.order_id,o.shift_id,o.order_type,o.paid_snapshot,
                     max(p.paid_at) AT TIME ZONE 'Asia/Ho_Chi_Minh' settled,sum(p.amount) collected
              FROM orders o JOIN limits l USING(tenant_id,branch_id)
              JOIN order_payments p USING(tenant_id,branch_id,order_id)
              WHERE o.status IN ('PAID','PARTIALLY_REFUNDED','REFUNDED') AND p.status='COMPLETED'
              GROUP BY o.tenant_id,o.branch_id,o.order_id,o.shift_id,o.order_type,o.paid_snapshot,l.start_at,l.end_at
              HAVING max(p.paid_at)>=l.start_at AND max(p.paid_at)<l.end_at
            ), facts AS (
              SELECT d.kind,d.label,'' AS detail,1 AS units,s.collected AS amount FROM sales s
              CROSS JOIN LATERAL (VALUES ('DAY',to_char(settled,'YYYY-MM-DD')),('HOUR',to_char(settled,'HH24')),
                  ('SHIFT',shift_id::text),('TYPE',order_type)) d(kind,label)
              UNION ALL
              SELECT d.kind,d.label,'',1,p.amount FROM sales JOIN order_payments p USING(tenant_id,branch_id,order_id)
              CROSS JOIN LATERAL (VALUES ('STAFF',paid_by::text),('METHOD',payment_method)) d(kind,label)
              WHERE p.status='COMPLETED'
              UNION ALL
              SELECT d.kind,d.label,d.detail,i.quantity,(a->>'gross')::numeric
              FROM sales s JOIN order_items i USING(tenant_id,branch_id,order_id)
              CROSS JOIN LATERAL jsonb_array_elements(s.paid_snapshot->'groups') g
              CROSS JOIN LATERAL jsonb_array_elements(g->'lines') a
              CROSS JOIN LATERAL (VALUES
                ('ITEM',coalesce(i.quote->>'productId',i.variant_id::text),coalesce(i.quote->>'productName','')),
                ('CATEGORY',coalesce(i.quote->>'categoryId','UNKNOWN'),'')) d(kind,label,detail)
              WHERE a->>'orderItemId'=i.order_item_id::text
              UNION ALL
              SELECT 'DISCOUNT',created_by::text,reason,1,applied_amount
              FROM sales JOIN order_discounts USING(tenant_id,branch_id,order_id) WHERE applied_amount>0
              UNION ALL
              SELECT 'DISCOUNT',created_by::text,reason,1,applied_amount
              FROM sales JOIN order_line_discounts USING(tenant_id,branch_id,order_id) WHERE applied_amount>0
              UNION ALL
              SELECT 'REFUND',s.shift_id::text,'',1,r.amount
              FROM sales s JOIN order_refunds r USING(tenant_id,branch_id,order_id)
              UNION ALL
              SELECT 'FEE',s.shift_id::text,'',1,f.amount
              FROM sales s JOIN order_service_fees f USING(tenant_id,branch_id,order_id) WHERE f.amount>0
              UNION ALL
              SELECT 'CANCEL',actor_id::text,CASE WHEN payload->>'reason' IN
                ('CUSTOMER_CHANGED_MIND','INPUT_ERROR','OUT_OF_STOCK','PREPARATION_ERROR','OTHER')
                THEN payload->>'reason' ELSE 'OTHER' END,1,0
              FROM order_outbox JOIN limits USING(tenant_id,branch_id)
              WHERE target='KITCHEN' AND payload->>'action'='ITEM_CANCELLED'
                AND created_at>=start_at AND created_at<end_at
            )
            SELECT kind,label,detail,sum(units),sum(amount) FROM facts GROUP BY kind,label,detail
            ORDER BY kind,sum(units) DESC,label,detail
            """;

    public SalesSummary read(LocalDate from, LocalDate to) {
        var owner = OrderScopeContext.require();
        if (owner.role() != OrderScope.Role.OWNER) {
            throw new OrderFailure(403, "OWNER_REQUIRED");
        }
        if (to.isBefore(from) || to.toEpochDay() - from.toEpochDay() > 365) {
            throw new OrderFailure(400, "INVALID_REPORT_PERIOD");
        }
        var zone = ZoneId.of("Asia/Ho_Chi_Minh");
        var start = Timestamp.from(from.atStartOfDay(zone).toInstant());
        var end = Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant());
        var rows = transactions.read(sql -> sql.query(REPORT, (rs, n) -> new SalesRow(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getBigDecimal(5)),
                owner.tenantId(), owner.branchId(), start, end));
        return new SalesSummary(owner.tenantId(), owner.branchId(), rows);
    }
}
