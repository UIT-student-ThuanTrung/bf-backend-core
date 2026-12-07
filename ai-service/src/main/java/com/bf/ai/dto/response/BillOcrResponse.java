package com.bf.ai.dto.response;

import java.math.BigDecimal;
import java.util.List;

public record BillOcrResponse(
        String model,
        String supplierName,
        String supplierPhone,
        String supplierTaxCode,
        String invoiceNumber,
        String invoiceDate,
        String currency,
        BigDecimal subtotal,
        BigDecimal discount,
        BigDecimal vatAmount,
        BigDecimal totalAmount,
        String paymentHint,
        String notes,
        List<BillOcrLineResponse> lines,
        BigDecimal computedLinesTotal,
        BigDecimal expectedInvoiceTotal,
        boolean mathValid,
        List<BillOcrIssueResponse> issues
) {
}
