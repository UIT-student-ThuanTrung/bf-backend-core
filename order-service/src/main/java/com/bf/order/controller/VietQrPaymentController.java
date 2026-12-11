package com.bf.order.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.order.dto.request.VietQrReconcileRequest;
import com.bf.order.dto.response.VietQrReceiptResponse;
import com.bf.order.dto.response.VietQrSessionResponse;
import com.bf.order.service.VietQrPaymentService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders/{orderId}/vietqr")
@PreAuthorize("hasAnyRole('CASHIER','OWNER','MANAGER')")
@RequiredArgsConstructor
public class VietQrPaymentController {
    private final VietQrPaymentService service;

    @PostMapping
    public ResponseEntity<ApiResponse<VietQrSessionResponse>> create(
            @PathVariable UUID orderId, @RequestHeader("Idempotency-Key") String key) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.create(orderId, key)));
    }

    @GetMapping("/{reference}")
    public ResponseEntity<ApiResponse<VietQrSessionResponse>> get(@PathVariable UUID orderId, @PathVariable String reference) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.get(orderId, reference)));
    }

    @DeleteMapping("/{reference}")
    public ResponseEntity<ApiResponse<VietQrSessionResponse>> cancel(
            @PathVariable UUID orderId, @PathVariable String reference) {
        return ResponseEntity.ok(ApiResponse.success(service.cancel(orderId, reference)));
    }

    @GetMapping("/{reference}/receipts")
    public ResponseEntity<ApiResponse<List<VietQrReceiptResponse>>> receipts(
            @PathVariable UUID orderId, @PathVariable String reference) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.receipts(orderId, reference)));
    }

    @PostMapping("/{reference}/reconcile")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    public ResponseEntity<ApiResponse<List<VietQrReceiptResponse>>> reconcile(
            @PathVariable UUID orderId, @PathVariable String reference,
            @Valid @RequestBody VietQrReconcileRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.reconcile(orderId, reference, request.reason())));
    }
}
