package com.bf.kitchen.print.formatter;

import com.bf.kitchen.print.enums.PrintDocumentType;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Mô hình dữ liệu gốc để render lại chứng từ khi đổi máy in dự phòng khác khổ giấy (58mm <-> 80mm, ESC/POS <-> TSPL).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PrintRenderModel {

    private PrintDocumentType documentType;
    private UUID orderId;
    private UUID ticketId;
    private String orderCode;
    private String ticketNumber;
    private String orderType;
    private String tableName;
    private String queueNo;
    private String prepAreaName;
    private String storeName;
    private String storeAddress;
    private String storePhone;
    private String cashierName;
    private String printerName;
    private String connectionSummary;

    private boolean reprint;
    private int copyNumber;
    private boolean openCashDrawer;
    private Instant printedAt;

    @Builder.Default
    private List<PrintLineItem> items = new ArrayList<>();

    // Financial totals (dùng cho PRE_BILL & RECEIPT)
    private BigDecimal netAmount;
    private BigDecimal discountAmount;
    private BigDecimal serviceFeeAmount;
    private BigDecimal vatAmount;
    private BigDecimal totalPayable;
    private BigDecimal paidTotal;
    private BigDecimal balanceDue;
    private BigDecimal cashReceived;
    private BigDecimal changeDue;

    @Builder.Default
    private List<PrintPaymentLine> payments = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PrintLineItem {
        private String productName;
        private String variantName;
        private int quantity;
        private String optionsSummary;
        private String note;
        private BigDecimal unitPrice;
        private BigDecimal lineTotal;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PrintPaymentLine {
        private String paymentMethod;
        private BigDecimal amount;
    }
}
