package com.bf.order.print;

import com.bf.order.domain.Order;
import com.bf.order.persistence.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ReceiptPrintService {

    private final OrderRepository repository;

    public record PrintReceiptResponse(
            UUID orderId,
            String printType,
            boolean isReprint,
            Instant printedAt,
            String printContent,
            String escPosBase64
    ) {}

    public PrintReceiptResponse formatReceipt(UUID orderId, String printType, boolean isReprint) {
        var stored = repository.get(orderId);
        Order order = stored.order();
        Instant now = Instant.now();

        NumberFormat nf = NumberFormat.getInstance(Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("========================================\n");
        sb.append("             NHÀ HÀNG FN&B              \n");
        if ("PRE_BILL".equalsIgnoreCase(printType)) {
            sb.append("            PHIẾU TẠM TÍNH              \n");
        } else {
            sb.append("          HÓA ĐƠN THANH TOÁN            \n");
        }
        if (isReprint) {
            sb.append("        *** BẢN IN LẠI ***              \n");
        }
        sb.append("========================================\n");
        sb.append("Mã đơn: ").append(order.orderId().toString().substring(0, 8)).append("\n");
        if (order.queueNo() != null && !order.queueNo().isBlank()) {
            sb.append("Số thứ tự (Queue): ").append(order.queueNo()).append("\n");
        }
        if (order.tableId() != null) {
            sb.append("Bàn: ").append(order.tableId().toString().substring(0, 8)).append("\n");
        }
        sb.append("Loại đơn: ").append(order.orderType()).append("\n");
        sb.append("Thời gian: ").append(DateTimeFormatter.ISO_INSTANT.format(now)).append("\n");
        sb.append("----------------------------------------\n");
        sb.append(String.format("%-4s %-18s %8s %9s\n", "SL", "Tên món", "Đơn giá", "T.Tiền"));
        sb.append("----------------------------------------\n");

        for (var item : order.items()) {
            if (item.status() == Order.Progress.CANCELLED) continue;
            BigDecimal unitPrice = item.quote().unitPriceSnapshot();
            BigDecimal lineTotal = unitPrice.multiply(BigDecimal.valueOf(item.quantity()));
            String name = "Món-" + item.orderItemId().toString().substring(0, 8);
            sb.append(String.format("%-4d %-18s %8s %9s\n",
                    item.quantity(),
                    name,
                    nf.format(unitPrice),
                    nf.format(lineTotal)));
            if (item.note() != null && !item.note().isBlank()) {
                sb.append("  * Ghi chú: ").append(item.note()).append("\n");
            }
        }

        var totals = order.totals();
        sb.append("----------------------------------------\n");
        sb.append(String.format("%-25s %14s\n", "Tiền hàng (Net):", nf.format(totals.net())));
        if (order.orderDiscount() != null) {
            sb.append(String.format("%-25s -%13s\n", "Giảm giá (Discount):", nf.format(order.orderDiscount().appliedAmount())));
        }
        if (order.serviceFee() != null) {
            sb.append(String.format("%-25s %14s\n", "Phí dịch vụ:", nf.format(order.serviceFee().amount())));
        }
        sb.append(String.format("%-25s %14s\n", "Thuế VAT:", nf.format(totals.vat())));
        sb.append("========================================\n");
        sb.append(String.format("%-25s %14s\n", "TỔNG TIỀN THANH TOÁN:", nf.format(order.finalPayable())));
        sb.append("========================================\n");

        boolean hasCashPayment = false;
        if (!order.payments().isEmpty()) {
            sb.append("Hình thức thanh toán:\n");
            for (var p : order.payments()) {
                if ("CASH".equalsIgnoreCase(p.paymentMethod())) hasCashPayment = true;
                sb.append(String.format(" - %-15s: %18s\n", p.paymentMethod(), nf.format(p.amount())));
            }
            sb.append(String.format("%-25s %14s\n", "Đã thanh toán:", nf.format(order.paidTotal())));
            if (order.balanceDue().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(String.format("%-25s %14s\n", "Còn lại phải trả:", nf.format(order.balanceDue())));
            }
        }

        sb.append("========================================\n");
        sb.append("    Cảm ơn quý khách và hẹn gặp lại!    \n\n\n");

        // Standard ESC/POS sequence
        byte[] escInit = new byte[]{0x1B, 0x40}; // ESC @
        byte[] contentBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] escCut = new byte[]{0x1D, 0x56, 0x41, 0x00}; // GS V A 0
        byte[] escDrawer = hasCashPayment ? new byte[]{0x1B, 0x70, 0x00, 0x19, (byte) 0xFA} : new byte[0]; // Drawer kick

        byte[] fullEscPos = new byte[escInit.length + contentBytes.length + escCut.length + escDrawer.length];
        System.arraycopy(escInit, 0, fullEscPos, 0, escInit.length);
        System.arraycopy(contentBytes, 0, fullEscPos, escInit.length, contentBytes.length);
        System.arraycopy(escCut, 0, fullEscPos, escInit.length + contentBytes.length, escCut.length);
        if (hasCashPayment) {
            System.arraycopy(escDrawer, 0, fullEscPos, escInit.length + contentBytes.length + escCut.length, escDrawer.length);
        }

        return new PrintReceiptResponse(
                order.orderId(),
                printType.toUpperCase(Locale.ROOT),
                isReprint,
                now,
                sb.toString(),
                Base64.getEncoder().encodeToString(fullEscPos)
        );
    }
}
