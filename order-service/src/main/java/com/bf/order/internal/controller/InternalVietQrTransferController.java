package com.bf.order.internal.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrTransferOutcome;
import com.bf.common.security.VietQrCredentials;
import com.bf.order.domain.OrderFailure;
import com.bf.order.service.VietQrPaymentService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequestMapping("/internal/v1/orders/vietqr")
public class InternalVietQrTransferController {
    private final VietQrPaymentService payments;

    private final String callbackSecret;

    public InternalVietQrTransferController(VietQrPaymentService payments,
            @Value("${VIETQR_CALLBACK_FORWARD_SECRET:}") String callbackSecret) {
        this.payments = payments;
        this.callbackSecret = callbackSecret;
    }

    @PostMapping("/receive")
    public ResponseEntity<ApiResponse<VietQrTransferOutcome>> receive(
            @RequestHeader(value = VietQrCredentials.CALLBACK_INTERNAL, defaultValue = "") String secret,
            @Valid @RequestBody VietQrTransfer transfer) {
        if (!VietQrCredentials.matches(callbackSecret, secret)) {
            throw new OrderFailure(401, "VIETQR_CALLBACK_UNAUTHORIZED");
        }
        return ResponseEntity.ok(ApiResponse.success(payments.receive(transfer)));
    }
}
