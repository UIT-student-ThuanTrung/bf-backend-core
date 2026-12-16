package com.bf.order.print;

import com.bf.order.domain.ManualDiscountCalculator;
import com.bf.order.domain.Order;
import com.bf.order.persistence.OrderRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

class ReceiptPrintServiceTest {

    @Test
    @DisplayName("US-31: Format pre-bill and receipt with cash drawer kick")
    void testFormatReceiptAndPreBill() {
        OrderRepository repository = Mockito.mock(OrderRepository.class);
        ReceiptPrintService service = new ReceiptPrintService(repository);

        UUID orderId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-20T10:00:00Z");

        Order order = new Order(orderId, tenantId, branchId,
                new Order.OpenShift(UUID.randomUUID(), tenantId, branchId, "OPEN"),
                UUID.randomUUID(), actor, now, Order.Source.POS);

        Order.Quote quote = new Order.Quote(UUID.randomUUID(), new BigDecimal("50000"), new BigDecimal("8"),
                UUID.randomUUID(), "v1", now, List.of());
        Order.Item item = new Order.Item(UUID.randomUUID(), quote, 2, "Ít ngọt", Order.Progress.DRAFT, actor, now);
        order.add(item);

        OrderRepository.Stored stored = new OrderRepository.Stored(order, 1, 1L);
        when(repository.get(orderId)).thenReturn(stored);

        var lineDiscounts = List.of(new ManualDiscountCalculator.LineAdjustment(
                item.orderItemId(),
                new ManualDiscountCalculator.AdjustmentInput(
                        ManualDiscountCalculator.AdjustmentType.AMOUNT,
                        new BigDecimal("5000"),
                        "LINE_DISCOUNT")));
        order.applyDiscounts(null, lineDiscounts, actor, now);

        var lineOnly = service.formatReceipt(orderId, "PRE_BILL", false);
        assertThat(lineOnly.printContent()).contains("Giảm giá:", "-5,000");
        assertThat(lineOnly.htmlContent()).contains("Giảm giá:", "-5,000");

        order.applyDiscounts(
                new ManualDiscountCalculator.AdjustmentInput(
                        ManualDiscountCalculator.AdjustmentType.PERCENT, new BigDecimal("10"), "PROMO10"),
                lineDiscounts, actor, now);
        order.recordPayment(UUID.randomUUID(), "CASH", order.finalPayable(), "CASH-01", actor, now);

        // 1. Pre-bill test
        var preBill = service.formatReceipt(orderId, "PRE_BILL", false);
        assertThat(preBill.printType()).isEqualTo("PRE_BILL");
        assertThat(preBill.printContent()).contains("PHIẾU TẠM TÍNH");
        assertThat(preBill.printContent()).contains("Món-");
        assertThat(preBill.isReprint()).isFalse();
        assertThat(preBill.escPosBase64()).isNotBlank();

        // 2. Receipt test with reprint
        var receipt = service.formatReceipt(orderId, "RECEIPT", true);
        assertThat(receipt.printType()).isEqualTo("RECEIPT");
        assertThat(receipt.printContent()).contains("HÓA ĐƠN THANH TOÁN");
        assertThat(receipt.printContent()).contains("*** BẢN IN LẠI ***");
        assertThat(receipt.printContent()).contains("CASH");
        assertThat(receipt.printContent()).contains("Giảm giá:", "-14,500");
        assertThat(receipt.isReprint()).isTrue();
        assertThat(receipt.escPosBase64()).isNotBlank();
    }
}
