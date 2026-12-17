package com.bf.order.service;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.domain.OrderFailure;
import com.bf.order.domain.SentItemChange;
import com.bf.order.integration.ItemPinClient;
import com.bf.order.integration.OrderDependencies;
import com.bf.order.persistence.ItemApprovals;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.persistence.OrderTransactionExecutor;
import com.bf.order.security.OrderScope;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** Only server-verified facts and quotes enter the approval binding. */
@Service
public class SentItemApprovalService {
    private final OrderRepository orders;
    private final OrderDependencies dependencies;
    private final OrderTransactionExecutor transactions;
    private final ItemPinClient pins;

    public SentItemApprovalService(
            OrderRepository orders,
            OrderDependencies dependencies,
            OrderTransactionExecutor transactions,
            ItemPinClient pins) {
        this.orders = orders;
        this.dependencies = dependencies;
        this.transactions = transactions;
        this.pins = pins;
    }

    public record Change(
            UUID itemId,
            SentItemChange.Operation operation,
            SentItemChange.Reason reason,
            String note,
            int quantity,
            List<SentItemChange.Actual> actuals) {
        public Change {
            if (itemId == null || operation == null || reason == null || quantity < 1
                    || actuals == null || (note != null && note.codePointCount(0, note.length()) > 200)) {
                throw new OrderFailure(400, "INVALID_SENT_CHANGE");
            }
            actuals = List.copyOf(actuals);
        }
    }

    public record Assessment(ItemApprovals.Binding binding, SentItemChange.Decision decision,
            List<SentItemChange.Fact> facts) {}

    public Assessment assess(
            OrderRepository.Stored stored,
            Change change,
            Order.Quote replacement) {
        var actor = OrderScopeContext.require();
        var order = stored.order();
        if (!actor.tenantId().equals(order.tenantId())
                || !actor.branchId().equals(order.branchId())
                || (actor.role() != OrderScope.Role.CASHIER && actor.role() != OrderScope.Role.MANAGER)) {
            throw new OrderFailure(403, "ITEM_CHANGE_FORBIDDEN");
        }
        if (order.status() != Order.Status.PENDING || order.hasCompletedPayment()) {
            throw OrderFailure.conflict("ITEM_CHANGE_LOCKED");
        }
        var item =
                order.items().stream()
                        .filter(row -> row.orderItemId().equals(change.itemId()))
                        .findFirst()
                        .orElseThrow(() -> new OrderFailure(404, "RESOURCE_NOT_FOUND"));
        if (item.status() == Order.Progress.DRAFT || item.status() == Order.Progress.CANCELLED
                || item.status() == Order.Progress.SERVED) {
            throw OrderFailure.conflict("ITEM_NOT_EDITABLE");
        }
        var parts =
                order.batches().stream()
                        .flatMap(batch -> batch.parts().stream())
                        .filter(part -> part.orderItemId().equals(change.itemId()))
                        .map(Order.Part::partId)
                        .collect(Collectors.toSet());
        var facts = dependencies.preparation(change.itemId());
        var decision =
                SentItemChange.assess(parts, facts, change.operation(), change.reason(), change.actuals());
        if ((decision.operation() == SentItemChange.Operation.REPLACE) != (replacement != null)
                || (replacement == null && item.quantity() != change.quantity())
                || (replacement != null && !item.quote().variantId().equals(replacement.variantId()))) {
            throw OrderFailure.conflict("ITEM_QUOTE_REQUIRED");
        }
        if (decision.operation() != SentItemChange.Operation.NOTE
                && (order.orderDiscount() != null || !order.lineDiscounts().isEmpty() || order.serviceFee() != null)) {
            throw OrderFailure.conflict("ITEM_ADJUSTMENT_ALLOCATION_REQUIRED");
        }
        var shift = dependencies.verifyShift(order.shiftId());
        shift.require(actor.tenantId(), actor.branchId());
        if (!order.shiftId().equals(shift.shiftId()) || !"ACTIVE".equals(shift.deviceStatus())
                || shift.deviceId() == null || !shift.deviceId().equals(dependencies.currentPos())) {
            throw new OrderFailure(403, "ORIGINAL_POS_REQUIRED");
        }
        var ordered = facts.stream().sorted(Comparator.comparing(SentItemChange.Fact::partId)).toList();
        var hash = digest(orders.encode(new Evidence(change, ordered, quoteBasis(replacement), order.shiftId())));
        return new Assessment(
                new ItemApprovals.Binding(
                        order.orderId(), stored.version(), item.orderItemId(), shift.deviceId(), change.reason(), hash),
                decision, ordered);
    }

    private record Evidence(Change change, List<SentItemChange.Fact> facts, Object quote, UUID shift) {}

    // Verification time changes on each fresh quote. Bind revision, identity, options and amounts.
    private Object quoteBasis(Order.Quote quote) {
        if (quote == null) {
            return null;
        }
        return new Object[] {
            quote.variantId(), quote.unitPriceSnapshot(), quote.vatRate(), quote.prepAreaId(),
            quote.revision(), quote.options(), quote.productId(), quote.categoryId()
        };
    }

    public ItemApprovals.Permit approve(Assessment assessment, UUID approver, String pin) {
        if (!assessment.decision().independentPin()) {
            throw OrderFailure.conflict("ITEM_APPROVAL_NOT_REQUIRED");
        }
        var id = UUID.randomUUID();
        var binding = assessment.binding();
        pins.verify(id, binding.deviceId(), approver, pin);
        return transactions.write(
                sql -> {
                    checkVersion(sql, binding);
                    return ItemApprovals.issue(sql, id, approver, binding);
                });
    }

    public UUID consume(JdbcOperations sql, Assessment assessment, UUID permit) {
        checkVersion(sql, assessment.binding());
        if (assessment.decision().independentPin()) {
            return ItemApprovals.consume(sql, permit, assessment.binding());
        }
        if (permit != null) {
            throw OrderFailure.conflict("PREPARATION_CHANGED");
        }
        return null;
    }

    private void checkVersion(JdbcOperations sql, ItemApprovals.Binding binding) {
        var actor = OrderScopeContext.require();
        var found =
                sql.query(
                        """
                        SELECT order_id FROM orders WHERE tenant_id=? AND branch_id=? AND order_id=?
                        AND version=? AND bill_count IS NULL AND status='PENDING' FOR UPDATE
                        """,
                        (rs, n) -> rs.getObject(1, UUID.class),
                        actor.tenantId(),
                        actor.branchId(),
                        binding.orderId(),
                        binding.version());
        if (found.size() != 1) {
            throw OrderFailure.conflict("ITEM_CHANGE_LOCKED");
        }
    }

    private static String digest(String value) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
