package com.bf.order.print;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.domain.Order;
import com.bf.order.persistence.OrderRepository;
import com.bf.order.security.OrderDownstreamHeaders;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.ZoneId;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class ReceiptPrintService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ReceiptPrintService.class);

    public static final byte[] ESC_INIT = new byte[]{0x1B, 0x40}; // ESC @
    public static final byte[] ESC_CUT = new byte[]{0x1D, 0x56, 0x41, 0x00}; // GS V A 0
    public static final byte[] ESC_DRAWER_KICK = new byte[]{0x1B, 0x70, 0x00, 0x19, (byte) 0xFA};

    private final OrderRepository repository;
    private final Environment environment;
    private final OrderDownstreamHeaders downstreamHeaders;
    private final JsonMapper json;
    private final HttpClient httpClient;

    @Value("${order.store.name:NHÀ HÀNG FN&B}")
    private String storeName = "NHÀ HÀNG FN&B";

    @Value("${order.store.address:}")
    private String storeAddress = "";

    @Value("${order.store.phone:}")
    private String storePhone = "";

    public ReceiptPrintService(OrderRepository repository) {
        this(repository, null, null, null);
    }

    @Autowired
    public ReceiptPrintService(
            OrderRepository repository,
            @Autowired(required = false) Environment environment,
            @Autowired(required = false) OrderDownstreamHeaders downstreamHeaders,
            @Autowired(required = false) JsonMapper json) {
        this.repository = repository;
        this.environment = environment;
        this.downstreamHeaders = downstreamHeaders;
        this.json = json;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PrintReceiptRequest(
            String paperWidth,
            Boolean reprint,
            String reprintReason,
            UUID printerId,
            String tableName,
            String cashierName,
            BigDecimal cashReceived,
            Boolean dispatchToPrintHub,
            String storeName,
            String storeAddress,
            String storePhone
    ) {
        public PrintReceiptRequest(
                String paperWidth,
                Boolean reprint,
                String reprintReason,
                UUID printerId,
                String tableName,
                String cashierName,
                BigDecimal cashReceived,
                Boolean dispatchToPrintHub) {
            this(paperWidth, reprint, reprintReason, printerId, tableName, cashierName, cashReceived, dispatchToPrintHub, null, null, null);
        }
    }

    public record PrintReceiptResponse(
            UUID orderId,
            String printType,
            boolean isReprint,
            Instant printedAt,
            String printContent,
            String escPosBase64,
            String paperWidth,
            boolean openCashDrawer,
            String htmlContent,
            UUID printJobId
    ) {
        public PrintReceiptResponse(
                UUID orderId,
                String printType,
                boolean isReprint,
                Instant printedAt,
                String printContent,
                String escPosBase64) {
            this(orderId, printType, isReprint, printedAt, printContent, escPosBase64, "MM_80", false, "", null);
        }
    }

    public PrintReceiptResponse formatReceipt(UUID orderId, String printType, boolean isReprint) {
        return formatReceipt(orderId, printType, new PrintReceiptRequest(
                "MM_80", isReprint, null, null, null, null, null, false));
    }

    public PrintReceiptResponse formatReceipt(UUID orderId, String printType, PrintReceiptRequest request) {
        var stored = repository.get(orderId);
        Order order = stored.order();
        Instant now = Instant.now();

        String normalizedType = "PRE_BILL".equalsIgnoreCase(printType) ? "PRE_BILL" : "RECEIPT";
        boolean isPreBill = "PRE_BILL".equals(normalizedType);
        boolean isReprint = request != null && Boolean.TRUE.equals(request.reprint());
        String paperWidth = (request != null && "MM_58".equalsIgnoreCase(request.paperWidth())) ? "MM_58" : "MM_80";
        int cols = "MM_58".equals(paperWidth) ? 32 : 48;
        int widthMm = "MM_58".equals(paperWidth) ? 58 : 80;

        String sep = "=".repeat(cols);
        String dash = "-".repeat(cols);
        NumberFormat nf = NumberFormat.getInstance(Locale.forLanguageTag("vi-VN"));

        String effectiveStoreName = (request != null && request.storeName() != null && !request.storeName().isBlank())
                ? request.storeName()
                : ((storeName != null && !storeName.isBlank()) ? storeName : "NHÀ HÀNG FN&B");
        String effectiveStoreAddress = (request != null && request.storeAddress() != null && !request.storeAddress().isBlank())
                ? request.storeAddress()
                : storeAddress;
        String effectiveStorePhone = (request != null && request.storePhone() != null && !request.storePhone().isBlank())
                ? request.storePhone()
                : storePhone;
        String orderCode = "ORD-" + order.orderId().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        String tableDisplay = (request != null && request.tableName() != null && !request.tableName().isBlank())
                ? request.tableName()
                : (order.tableId() != null ? "Chưa rõ tên" : null);

        var actor = OrderScopeContext.current();
        String cashier = request != null && actor != null && (isPreBill || (!order.payments().isEmpty()
                && order.payments().stream().allMatch(p -> actor.userId().equals(p.paidBy()))))
                ? clean(request.cashierName()) : "";
        effectiveStoreName = clean(effectiveStoreName);
        effectiveStoreAddress = clean(effectiveStoreAddress);
        effectiveStorePhone = clean(effectiveStorePhone);
        tableDisplay = tableDisplay == null ? null : clean(tableDisplay);
        StringBuilder sb = new StringBuilder();
        sb.append(sep).append("\n");
        sb.append(center(effectiveStoreName, cols)).append("\n");
        if (effectiveStoreAddress != null && !effectiveStoreAddress.isBlank()) {
            sb.append(center(effectiveStoreAddress, cols)).append("\n");
        }
        if (effectiveStorePhone != null && !effectiveStorePhone.isBlank()) {
            sb.append(center("ĐT: " + effectiveStorePhone, cols)).append("\n");
        }
        if (isPreBill) {
            sb.append(center("PHIẾU TẠM TÍNH", cols)).append("\n");
            sb.append(center("(CHƯA THANH TOÁN)", cols)).append("\n");
        } else {
            sb.append(center("HÓA ĐƠN THANH TOÁN", cols)).append("\n");
        }
        if (isReprint) {
            sb.append(center("*** BẢN IN LẠI ***", cols)).append("\n");
        }
        sb.append(sep).append("\n");
        sb.append("Mã đơn: ").append(orderCode).append("\n");
        if (order.queueNo() != null && !order.queueNo().isBlank()) {
            sb.append("Số thứ tự: ").append(order.queueNo()).append("\n");
        }
        if (tableDisplay != null) {
            sb.append("Bàn: ").append(tableDisplay).append("\n");
        }
        if (!cashier.isBlank()) {
            sb.append("Thu ngân: ").append(cashier).append("\n");
        }
        sb.append("Loại đơn: ").append(order.tableId() == null ? "Mang đi" : "Tại bàn").append("\n");
        sb.append("Thời gian: ").append(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy")
                .withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(now)).append("\n");
        sb.append(dash).append("\n");

        List<Map<String, Object>> hubItems = new ArrayList<>();
        for (var item : order.items()) {
            if (item.status() == Order.Progress.CANCELLED) {
                continue;
            }
            BigDecimal unitPrice = item.quote().unitPriceSnapshot();
            BigDecimal lineTotal = item.quote().gross(item.quantity());
            String name = clean(item.quote().productName());
            if (name.isBlank()) {
                name = "Món chưa lưu tên";
            }
            String size = clean(item.quote().variantName());
            if (!size.isBlank()) {
                name += " (" + size + ")";
            }
            appendWrapped(sb, name, cols);
            List<String> extras = new ArrayList<>();
            for (var option : item.quote().options()) {
                String label = clean(option.optionName());
                BigDecimal price = option.priceDeltaSnapshot();
                String extra = (label.isBlank() ? "Tùy chọn" : label)
                        + (price.signum() > 0 ? " +" : " ") + nf.format(price);
                extras.add(extra);
            }
            if (!extras.isEmpty()) {
                appendWrapped(sb, "  Giá gốc: " + nf.format(unitPrice), cols);
                for (String extra : extras) {
                    appendWrapped(sb, "  " + extra, cols);
                }
            }
            BigDecimal unitWithOptions = item.quote().gross(1);
            String qtyLine = "  " + item.quantity() + " x " + nf.format(unitWithOptions);
            sb.append(leftRight(qtyLine, nf.format(lineTotal), cols)).append("\n");
            if (item.note() != null && !item.note().isBlank()) {
                appendWrapped(sb, "  * Ghi chú: " + item.note(), cols);
            }

            Map<String, Object> hubItem = new HashMap<>();
            hubItem.put("productName", name);
            hubItem.put("quantity", item.quantity());
            hubItem.put("note", item.note());
            hubItem.put("unitPrice", unitWithOptions);
            if (!extras.isEmpty()) {
                hubItem.put("optionsSummary", "Giá gốc " + nf.format(unitPrice) + ", " + String.join(", ", extras));
            }
            hubItem.put("lineTotal", lineTotal);
            hubItems.add(hubItem);
        }

        var totals = order.totals();
        sb.append(dash).append("\n");
        sb.append(leftRight("Tiền trước thuế:", nf.format(totals.net()), cols)).append("\n");
        BigDecimal discountAmount = appliedDiscountTotal(order);
        if (discountAmount.compareTo(BigDecimal.ZERO) > 0) {
            sb.append(leftRight("Giảm giá:", "-" + nf.format(discountAmount), cols)).append("\n");
        }
        BigDecimal serviceFeeAmount = order.serviceFee() != null ? order.serviceFee().amount() : BigDecimal.ZERO;
        if (serviceFeeAmount.compareTo(BigDecimal.ZERO) > 0) {
            sb.append(leftRight("Phí dịch vụ:", nf.format(serviceFeeAmount), cols)).append("\n");
        }
        sb.append(leftRight("Thuế VAT:", nf.format(totals.vat()), cols)).append("\n");
        sb.append(sep).append("\n");
        sb.append(leftRight("TỔNG THANH TOÁN:", nf.format(order.finalPayable()), cols)).append("\n");
        sb.append(sep).append("\n");

        boolean hasCashPayment = false;
        List<Map<String, Object>> hubPayments = new ArrayList<>();
        if (!order.payments().isEmpty()) {
            sb.append("Hình thức thanh toán:\n");
            for (var p : order.payments()) {
                if ("CASH".equalsIgnoreCase(p.paymentMethod())) {
                    hasCashPayment = true;
                }
                String method = switch (p.paymentMethod()) {
                    case "CASH" -> "Tiền mặt";
                    case "CARD" -> "Thẻ POS";
                    case "VIETQR" -> "VietQR";
                    case "OTHER" -> "Ví điện tử";
                    default -> "Khác";
                };
                sb.append(leftRight(" - " + method + ":", nf.format(p.amount()), cols)).append("\n");
                hubPayments.add(Map.of("paymentMethod", method, "amount", p.amount()));
            }
            sb.append(leftRight("Đã thanh toán:", nf.format(order.paidTotal()), cols)).append("\n");
            if (request != null && request.cashReceived() != null && request.cashReceived().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(leftRight("Khách đưa:", nf.format(request.cashReceived()), cols)).append("\n");
                BigDecimal changeDue = request.cashReceived().subtract(order.finalPayable()).max(BigDecimal.ZERO);
                sb.append(leftRight("Tiền thối lại:", nf.format(changeDue), cols)).append("\n");
            }
            if (order.balanceDue().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(leftRight("Còn lại phải trả:", nf.format(order.balanceDue()), cols)).append("\n");
            }
        }

        sb.append(sep).append("\n");
        sb.append(center("Cảm ơn quý khách và hẹn gặp lại!", cols)).append("\n\n\n");

        // US-31: Mở két tiền CHỈ KHI là hóa đơn thanh toán (RECEIPT), có thanh toán tiền mặt (CASH), và KHÔNG PHẢI BẢN IN LẠI!
        boolean openCashDrawer = !isPreBill && hasCashPayment && !isReprint;

        ByteArrayOutputStream escOut = new ByteArrayOutputStream();
        escOut.writeBytes(ESC_INIT);
        escOut.writeBytes(sb.toString().getBytes(StandardCharsets.UTF_8));
        escOut.writeBytes(ESC_CUT);
        if (openCashDrawer) {
            escOut.writeBytes(ESC_DRAWER_KICK);
        }

        String plainText = sb.toString();
        String escPosBase64 = Base64.getEncoder().encodeToString(escOut.toByteArray());
        String htmlContent = buildHtml(plainText, widthMm, isPreBill ? "Phiếu tạm tính" : "Hóa đơn thanh toán");

        UUID printJobId = null;
        if (request != null && Boolean.TRUE.equals(request.dispatchToPrintHub())) {
            printJobId = dispatchToPrintHub(order, normalizedType, orderCode, tableDisplay, request,
                    hubItems, hubPayments, hasCashPayment, isReprint, now,
                    effectiveStoreName, effectiveStoreAddress, effectiveStorePhone, cashier);
        }

        return new PrintReceiptResponse(
                order.orderId(),
                normalizedType,
                isReprint,
                now,
                plainText,
                escPosBase64,
                paperWidth,
                openCashDrawer,
                htmlContent,
                printJobId
        );
    }

    private UUID dispatchToPrintHub(
            Order order, String documentType, String orderCode, String tableDisplay,
            PrintReceiptRequest request, List<Map<String, Object>> items, List<Map<String, Object>> payments,
            boolean hasCashPayment, boolean isReprint, Instant now,
            String shop, String address, String phone, String cashier) {

        if (environment == null || downstreamHeaders == null || json == null) {
            return null;
        }
        String url = environment.getProperty("order.dependencies.print.create-job-url", "");
        String secret = environment.getProperty("order.dependencies.print.secret", "");
        if (url.isBlank() || secret.isBlank()) {
            return null;
        }

        try {
            var scope = OrderScopeContext.require();
            BigDecimal discount = appliedDiscountTotal(order);
            BigDecimal serviceFee = order.serviceFee() != null ? order.serviceFee().amount() : BigDecimal.ZERO;
            BigDecimal changeDue = request.cashReceived() != null
                    ? request.cashReceived().subtract(order.finalPayable()).max(BigDecimal.ZERO)
                    : null;

            Map<String, Object> renderModel = new HashMap<>();
            renderModel.put("documentType", documentType);
            renderModel.put("orderId", order.orderId());
            renderModel.put("orderCode", orderCode);
            renderModel.put("orderType", order.orderType().name());
            renderModel.put("tableName", tableDisplay);
            renderModel.put("queueNo", order.queueNo());
            renderModel.put("storeName", shop);
            renderModel.put("storeAddress", address);
            renderModel.put("storePhone", phone);
            renderModel.put("cashierName", cashier);
            renderModel.put("printedAt", now);
            renderModel.put("items", items);
            renderModel.put("netAmount", order.totals().net());
            renderModel.put("discountAmount", discount);
            renderModel.put("serviceFeeAmount", serviceFee);
            renderModel.put("vatAmount", order.totals().vat());
            renderModel.put("totalPayable", order.finalPayable());
            renderModel.put("paidTotal", order.paidTotal());
            renderModel.put("balanceDue", order.balanceDue());
            renderModel.put("cashReceived", request.cashReceived());
            renderModel.put("changeDue", changeDue);
            renderModel.put("payments", payments);

            Map<String, Object> body = new HashMap<>();
            body.put("documentType", documentType);
            body.put("orderId", order.orderId());
            body.put("printerId", request.printerId());
            body.put("hasCashPayment", hasCashPayment);
            body.put("forceReprintFlag", isReprint);
            body.put("reprintReason", request.reprintReason());
            body.put("requestedBy", scope.userId());
            body.put("actorName", request.cashierName() != null ? request.cashierName() : scope.role().name());
            body.put("renderModel", renderModel);

            var reqBuilder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json");
            downstreamHeaders.forTarget(secret)
                    .forEach((name, values) -> values.forEach(v -> reqBuilder.header(name, v)));

            var response = httpClient.send(
                    reqBuilder.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                var tree = json.readTree(response.body());
                String jobIdStr = tree.path("data").path("id").asText("");
                if (!jobIdStr.isBlank()) {
                    return UUID.fromString(jobIdStr);
                }
            }
        } catch (Exception ex) {
            log.warn("[RECEIPT PRINT HUB] Failed to forward {} for order {} to Print Hub (returning direct payload): {}",
                    documentType, order.orderId(), ex.getMessage());
        }
        return null;
    }

    private static BigDecimal appliedDiscountTotal(Order order) {
        var orderDiscount = order.orderDiscount();
        BigDecimal orderAmount = orderDiscount == null ? BigDecimal.ZERO : orderDiscount.appliedAmount();
        // Per-line applied amounts exclude any portion allocated from the order discount.
        return order.lineDiscounts().stream()
                .map(Order.LineDiscount::appliedAmount)
                .reduce(orderAmount, BigDecimal::add);
    }

    private static String clean(String value) {
        return value == null ? "" : value.replaceAll("\\p{Cc}", " ").strip();
    }

    private String center(String text, int cols) {
        if (text == null) {
            return "";
        }
        if (text.length() >= cols) {
            return text;
        }
        return " ".repeat((cols - text.length()) / 2) + text;
    }

    private String leftRight(String left, String right, int cols) {
        String l = left != null ? left : "";
        String r = right != null ? right : "";
        int pad = cols - l.length() - r.length();
        if (pad >= 1) {
            return l + " ".repeat(pad) + r;
        }
        int maxLeft = Math.max(1, cols - r.length() - 1);
        return (l.length() > maxLeft ? l.substring(0, maxLeft) : l) + " " + r;
    }

    private void appendWrapped(StringBuilder sb, String text, int cols) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + cols, text.length());
            sb.append(text, start, end).append("\n");
            start = end;
        }
    }

    private String buildHtml(String plain, int widthMm, String title) {
        String escaped = plain.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>" + title + "</title>"
                + "<style>@page { size: " + widthMm + "mm auto; margin: 2mm; } "
                + "body { font-family: monospace; font-size: 12px; width: " + widthMm + "mm; margin: 0; } "
                + "pre { margin: 0; white-space: pre-wrap; word-break: break-word; }</style></head>"
                + "<body><pre>" + escaped + "</pre></body></html>";
    }

    @PreDestroy
    @Override
    public void close() {
        httpClient.close();
    }
}
