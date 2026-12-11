package com.bf.order.service;

import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrTransferOutcome;
import com.bf.order.dto.response.VietQrReceiptResponse;
import com.bf.order.dto.response.VietQrSessionResponse;
import java.util.List;
import java.util.UUID;

public interface VietQrPaymentService {
    VietQrSessionResponse create(UUID orderId, String key);

    VietQrSessionResponse get(UUID orderId, String reference);

    VietQrSessionResponse cancel(UUID orderId, String reference);

    List<VietQrReceiptResponse> receipts(UUID orderId, String reference);

    List<VietQrReceiptResponse> reconcile(UUID orderId, String reference, String reason);

    VietQrTransferOutcome receive(VietQrTransfer transfer);
}
