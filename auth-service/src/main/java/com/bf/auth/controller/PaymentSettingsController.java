package com.bf.auth.controller;

import com.bf.auth.dto.request.UpdatePaymentSettingsRequest;
import com.bf.auth.dto.response.PaymentSettingsResponse;
import com.bf.auth.service.PaymentSettingsService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/branches/{branchId}/payment-settings")
@PreAuthorize("hasRole('OWNER')")
@RequiredArgsConstructor
@Tag(name = "US-38: Branch Payment Settings")
public class PaymentSettingsController {

    private final PaymentSettingsService paymentSettingsService;

    @GetMapping
    @Operation(summary = "Read the payment settings of a branch")
    public ResponseEntity<ApiResponse<PaymentSettingsResponse>> get(@PathVariable UUID branchId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(paymentSettingsService.get(branchId)));
    }

    @PutMapping
    @Operation(
            summary = "Update the payment settings of a branch",
            description = "Omit webhookSecret to retain it for the same bank BIN and account number. "
                    + "Send null for all three receiving account fields to remove the account. "
                    + "VietQR can only be enabled after a successful test transaction."
    )
    public ResponseEntity<ApiResponse<PaymentSettingsResponse>> update(
            @PathVariable UUID branchId,
            @Valid
            @RequestBody
            UpdatePaymentSettingsRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(paymentSettingsService.update(branchId, request)));
    }
}
