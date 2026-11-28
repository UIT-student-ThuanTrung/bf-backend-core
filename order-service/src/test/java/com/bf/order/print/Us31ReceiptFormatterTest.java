package com.bf.order.print;

import com.bf.order.domain.Order;
import com.bf.order.persistence.OrderRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

class Us31ReceiptFormatterTest {

    @Test
    @DisplayName("US-31: Hỗ trợ khổ 58mm/80mm, chỉ mở két khi thanh toán tiền mặt bản gốc (không mở két khi tạm tính hoặc in lại)")
    void formats58mmAndEnforcesCashDrawerGuard() {
        OrderRepository repository = Mockito.mock(OrderRepository.class);
        ReceiptPrintService service = new ReceiptPrintService(repository);

        UUID orderId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-22T09:00:00Z");

        Order order = new Order(orderId, tenantId, branchId,
                new Order.OpenShift(UUID.randomUUID(), tenantId, branchId, "OPEN"),
                UUID.randomUUID(), actor, now, Order.Source.POS);
        Order.Quote quote = new Order.Quote(UUID.randomUUID(), new BigDecimal("50000"), new BigDecimal("8"),
                UUID.randomUUID(), "v1", now, List.of());
        order.add(new Order.Item(UUID.randomUUID(), quote, 2, "Không hành", Order.Progress.DRAFT, actor, now));
        order.recordPayment(UUID.randomUUID(), "CASH", order.finalPayable(), "CASH-01", actor, now);

        when(repository.get(orderId)).thenReturn(new OrderRepository.Stored(order, 1, 1L));

        // 1. Original CASH Receipt on 58mm paper -> opens cash drawer + shows changeDue
        var originalCash58 = service.formatReceipt(orderId, "RECEIPT",
                new ReceiptPrintService.PrintReceiptRequest(
                        "MM_58", false, null, null, "Bàn 05", "Thu ngân An", new BigDecimal("150000"), false));
        assertThat(originalCash58.paperWidth()).isEqualTo("MM_58");
        assertThat(originalCash58.openCashDrawer()).isTrue();
        assertThat(originalCash58.printContent()).contains("=".repeat(32)).contains("Bàn 05").contains("Tiền thối lại:");
        assertThat(endsWith(Base64.getDecoder().decode(originalCash58.escPosBase64()), ReceiptPrintService.ESC_DRAWER_KICK)).isTrue();

        // 2. Reprinted CASH Receipt -> MUST NOT open cash drawer
        var reprintCash = service.formatReceipt(orderId, "RECEIPT",
                new ReceiptPrintService.PrintReceiptRequest(
                        "MM_80", true, "Khách xin lại hóa đơn", null, "Bàn 05", "Thu ngân An", null, false));
        assertThat(reprintCash.isReprint()).isTrue();
        assertThat(reprintCash.openCashDrawer()).isFalse();
        assertThat(reprintCash.printContent()).contains("*** BẢN IN LẠI ***");
        assertThat(endsWith(Base64.getDecoder().decode(reprintCash.escPosBase64()), ReceiptPrintService.ESC_DRAWER_KICK)).isFalse();

        // 3. Pre-bill -> MUST NOT open cash drawer
        var preBill = service.formatReceipt(orderId, "PRE_BILL",
                new ReceiptPrintService.PrintReceiptRequest(
                        "MM_80", false, null, null, "Bàn 05", "Thu ngân An", null, false));
        assertThat(preBill.openCashDrawer()).isFalse();
        assertThat(preBill.printContent()).contains("PHIẾU TẠM TÍNH").contains("(CHƯA THANH TOÁN)");
        assertThat(endsWith(Base64.getDecoder().decode(preBill.escPosBase64()), ReceiptPrintService.ESC_DRAWER_KICK)).isFalse();
    }

    private boolean endsWith(byte[] data, byte[] suffix) {
        if (data.length < suffix.length) return false;
        int offset = data.length - suffix.length;
        for (int i = 0; i < suffix.length; i++) {
            if (data[offset + i] != suffix[i]) return false;
        }
        return true;
    }
}
